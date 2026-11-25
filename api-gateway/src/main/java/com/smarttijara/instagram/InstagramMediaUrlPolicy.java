package com.smarttijara.instagram;

import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.conn.DnsResolver;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class InstagramMediaUrlPolicy {
    private static final byte[] PNG_SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private static final Set<Integer> EXPIRED_HTTP_STATUSES = Set.of(401, 403, 404, 410);

    private final InstagramProperties properties;
    private final DnsResolver resolver;
    private final Transport transport;
    private final ThreadPoolExecutor downloads = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), Thread.ofPlatform().daemon(true).name("instagram-media-", 0).factory());

    @Autowired
    public InstagramMediaUrlPolicy(InstagramProperties properties) {
        this(properties, InetAddress::getAllByName, InstagramMediaUrlPolicy::fetch);
    }

    InstagramMediaUrlPolicy(InstagramProperties properties, DnsResolver resolver, Transport transport) {
        this.properties = properties;
        this.resolver = resolver;
        this.transport = transport;
    }

    public record Media(byte[] bytes, String mimeType, String extension) {}

    public enum FailureReason {
        MEDIA_DISABLED, MEDIA_URL_REJECTED, MEDIA_ADDRESS_REJECTED, MEDIA_DNS_FAILED, MEDIA_BUSY,
        MEDIA_TIMEOUT, MEDIA_DOWNLOAD_FAILED, MEDIA_EXPIRED, MEDIA_HTTP_REJECTED, MEDIA_REDIRECT_REJECTED,
        MEDIA_TOO_LARGE, MEDIA_MIME_REJECTED, MEDIA_INVALID_IMAGE, MEDIA_DIMENSIONS_REJECTED
    }

    public static final class MediaFailure extends RuntimeException {
        private final FailureReason reason;
        private final boolean retryable;

        public MediaFailure(FailureReason reason, boolean retryable) {
            super(reason.name());
            this.reason = reason;
            this.retryable = retryable;
        }

        public String reason() { return reason.name(); }
        public boolean retryable() { return retryable; }
    }

    record Downloaded(byte[] bytes, String contentType) {}

    private record UriSpec(String url, boolean inbound) {}

    private record DownloadPlan(URI uri, HttpGet request, int timeoutSeconds, String kind) {}

    private record RawMedia(byte[] bytes, String contentType) {}

    private record DetectedImage(String mime, String extension) {}

    private record ImageDimensions(int width, int height) {}

    private record ResponseStatus(int code) {
        boolean isRedirect() {
            return code >= 300 && code < 400;
        }

        boolean isRetryableError() {
            return code == 429 || code >= 500;
        }
    }

    @FunctionalInterface
    interface Transport {
        Downloaded fetch(HttpGet request, InetAddress[] addresses, int maxBytes, int timeoutMillis) throws IOException;
    }

    public Media download(String url, boolean inbound) {
        return download(url, inbound, "image");
    }

    public Media downloadOutbound(String url, String kind) {
        return download(url, false, kind == null || kind.isBlank() ? "image" : kind);
    }

    public Media download(String url, boolean inbound, String kind) {
        if (!properties.isMediaEnabled()) throw terminalFailure(FailureReason.MEDIA_DISABLED);
        URI uri = validatedUri(new UriSpec(url, inbound));
        int timeoutSeconds = Math.max(1, Math.min(properties.getMediaTimeoutSeconds(), 60));
        DownloadPlan plan = new DownloadPlan(uri, new HttpGet(uri), timeoutSeconds, kind);
        Future<Media> task = submitDownloadTask(plan);
        return awaitDownloadTask(plan, task);
    }

    private Future<Media> submitDownloadTask(DownloadPlan plan) {
        try {
            return downloads.submit(() -> executePinnedDownload(plan));
        } catch (RejectedExecutionException unavailable) {
            throw retryableFailure(FailureReason.MEDIA_BUSY);
        }
    }

    private Media executePinnedDownload(DownloadPlan plan) throws IOException {
        InetAddress[] addresses = resolvePublicAddresses(plan.uri());
        int maxBytes = "video".equals(plan.kind()) ? 25_000_000 : properties.getMediaMaxBytes();
        Downloaded downloaded = transport.fetch(plan.request(), addresses.clone(), maxBytes, plan.timeoutSeconds() * 1000);
        return validate(downloaded, plan);
    }

    private InetAddress[] resolvePublicAddresses(URI uri) throws UnknownHostException {
        InetAddress[] addresses = resolver.resolve(uri.getHost());
        if (addresses == null || addresses.length == 0) {
            throw retryableFailure(FailureReason.MEDIA_DNS_FAILED);
        }
        if (Arrays.stream(addresses).anyMatch(address -> !publicAddress(address))) {
            throw terminalFailure(FailureReason.MEDIA_ADDRESS_REJECTED);
        }
        return addresses;
    }

    private static Media awaitDownloadTask(DownloadPlan plan, Future<Media> task) {
        try {
            return task.get(plan.timeoutSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            cancelRequest(plan, task);
            throw retryableFailure(FailureReason.MEDIA_TIMEOUT);
        } catch (InterruptedException interrupted) {
            cancelRequest(plan, task);
            Thread.currentThread().interrupt();
            throw retryableFailure(FailureReason.MEDIA_DOWNLOAD_FAILED);
        } catch (ExecutionException failed) {
            throw mapDownloadExecutionFailure(failed);
        }
    }

    private static MediaFailure mapDownloadExecutionFailure(ExecutionException failed) {
        if (failed.getCause() instanceof MediaFailure mediaFailure) return mediaFailure;
        if (failed.getCause() instanceof UnknownHostException) return retryableFailure(FailureReason.MEDIA_DNS_FAILED);
        return retryableFailure(FailureReason.MEDIA_DOWNLOAD_FAILED);
    }

    private static void cancelRequest(DownloadPlan plan, Future<Media> task) {
        plan.request().abort();
        task.cancel(true);
    }

    private static URI validatedUri(UriSpec spec) {
        String value = spec.url();
        if (value == null || value.isBlank()) throw terminalFailure(FailureReason.MEDIA_URL_REJECTED);
        if (value.length() > 8192) throw terminalFailure(FailureReason.MEDIA_URL_REJECTED);
        return parseAndCheckAllowedUri(spec);
    }

    private static URI parseAndCheckAllowedUri(UriSpec spec) {
        try {
            URI uri = URI.create(spec.url());
            if (!isValidHttpsEndpoint(uri) || !isAllowedMediaHost(uri, spec)) {
                throw terminalFailure(FailureReason.MEDIA_URL_REJECTED);
            }
            return uri;
        } catch (IllegalArgumentException invalid) {
            throw terminalFailure(FailureReason.MEDIA_URL_REJECTED);
        }
    }

    private static boolean isValidHttpsEndpoint(URI uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) return false;
        if (uri.getUserInfo() != null || uri.getFragment() != null) return false;
        return uri.getPort() == -1 || uri.getPort() == 443;
    }

    private static boolean isAllowedMediaHost(URI uri, UriSpec spec) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!spec.inbound()) return host.equals("res.cloudinary.com");
        if (host.equals("lookaside.fbsbx.com")) return true;
        return host.endsWith(".fbcdn.net") || host.endsWith(".cdninstagram.com");
    }

    static boolean publicAddress(InetAddress address) {
        return InetAddressPolicy.isPublicAddress(address);
    }

    static DnsResolver pinnedResolver(String hostname, InetAddress[] addresses) {
        InetAddress[] pinned = addresses.clone();
        return requested -> {
            if (!hostname.equalsIgnoreCase(requested)) throw new UnknownHostException("MEDIA_HOST_MISMATCH");
            return pinned.clone();
        };
    }

    private static Downloaded fetch(HttpGet request, InetAddress[] addresses, int maxBytes, int timeoutMillis)
            throws IOException {
        var sockets = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("https", SSLConnectionSocketFactory.getSocketFactory()).build();
        var connections = new PoolingHttpClientConnectionManager(
                sockets, pinnedResolver(request.getURI().getHost(), addresses));
        var config = RequestConfig.custom().setConnectTimeout(timeoutMillis).setSocketTimeout(timeoutMillis)
                .setConnectionRequestTimeout(timeoutMillis).build();
        try (var client = HttpClients.custom().setConnectionManager(connections).disableRedirectHandling()
                    .disableAutomaticRetries().disableContentCompression().setDefaultRequestConfig(config).build();
                CloseableHttpResponse response = client.execute(request)) {
            return readResponse(response, maxBytes);
        }
    }

    static Downloaded readResponse(CloseableHttpResponse response, int maxBytes) throws IOException {
        assertSuccessHttpStatus(response);
        HttpEntity entity = response.getEntity();
        if (entity == null) throw terminalFailure(FailureReason.MEDIA_INVALID_IMAGE);
        if (entity.getContentLength() > maxBytes) throw terminalFailure(FailureReason.MEDIA_TOO_LARGE);
        String type = entity.getContentType() == null ? "" : entity.getContentType().getValue();
        try (var input = entity.getContent()) {
            return new Downloaded(readBoundedBytes(input, maxBytes), type);
        }
    }

    private static void assertSuccessHttpStatus(CloseableHttpResponse response) {
        ResponseStatus status = new ResponseStatus(response.getStatusLine().getStatusCode());
        if (status.isRedirect()) throw terminalFailure(FailureReason.MEDIA_REDIRECT_REJECTED);
        if (EXPIRED_HTTP_STATUSES.contains(status.code())) throw terminalFailure(FailureReason.MEDIA_EXPIRED);
        if (status.code() != 200) {
            throw status.isRetryableError()
                    ? retryableFailure(FailureReason.MEDIA_HTTP_REJECTED)
                    : terminalFailure(FailureReason.MEDIA_HTTP_REJECTED);
        }
    }

    private static byte[] readBoundedBytes(InputStream input, int maxBytes) throws IOException {
        try (var output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw retryableFailure(FailureReason.MEDIA_TIMEOUT);
                if (output.size() > maxBytes - count) throw terminalFailure(FailureReason.MEDIA_TOO_LARGE);
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private Media validate(Downloaded downloaded, DownloadPlan plan) {
        RawMedia raw = requireNonEmptyMedia(downloaded);
        if ("video".equals(plan.kind())) {
            return validateVideoMedia(raw);
        }
        return validateImageMedia(raw);
    }

    private static RawMedia requireNonEmptyMedia(Downloaded downloaded) {
        byte[] bytes = downloaded.bytes();
        if (bytes == null || bytes.length == 0) {
            throw terminalFailure(FailureReason.MEDIA_INVALID_IMAGE);
        }
        return new RawMedia(bytes, downloaded.contentType());
    }

    private static Media validateVideoMedia(RawMedia raw) {
        if (raw.bytes().length > 25_000_000) {
            throw terminalFailure(FailureReason.MEDIA_TOO_LARGE);
        }
        if (!isMp4(raw)) {
            throw terminalFailure(FailureReason.MEDIA_MIME_REJECTED);
        }
        return new Media(raw.bytes(), "video/mp4", "mp4");
    }

    private Media validateImageMedia(RawMedia raw) {
        if (raw.bytes().length > properties.getMediaMaxBytes()) {
            throw terminalFailure(FailureReason.MEDIA_TOO_LARGE);
        }
        DetectedImage detected = detectImageType(raw);
        verifyImageDecodable(raw);
        return new Media(raw.bytes(), detected.mime(), detected.extension());
    }

    private static boolean isMp4(RawMedia raw) {
        byte[] bytes = raw.bytes();
        return bytes.length >= 12 && bytes[4] == 'f' && bytes[5] == 't' && bytes[6] == 'y' && bytes[7] == 'p';
    }

    private static DetectedImage detectImageType(RawMedia raw) {
        String contentType = raw.contentType();
        String mime = contentType == null ? "" : contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if ("image/png".equals(mime) && isPngSignature(raw)) return new DetectedImage(mime, "png");
        if ("image/jpeg".equals(mime) && isJpegSignature(raw)) return new DetectedImage(mime, "jpg");
        throw terminalFailure(FailureReason.MEDIA_MIME_REJECTED);
    }

    private static boolean isPngSignature(RawMedia raw) {
        byte[] bytes = raw.bytes();
        if (bytes.length < PNG_SIGNATURE.length) return false;
        return Arrays.equals(Arrays.copyOf(bytes, PNG_SIGNATURE.length), PNG_SIGNATURE);
    }

    private static boolean isJpegSignature(RawMedia raw) {
        byte[] bytes = raw.bytes();
        if (bytes.length < 3) return false;
        return (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255;
    }

    private void verifyImageDecodable(RawMedia raw) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(raw.bytes()))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw terminalFailure(FailureReason.MEDIA_INVALID_IMAGE);
            ImageReader reader = readers.next();
            try {
                readAndVerifyDimensions(reader, input);
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException malformed) {
            throw terminalFailure(FailureReason.MEDIA_INVALID_IMAGE);
        }
    }

    private void readAndVerifyDimensions(ImageReader reader, MemoryCacheImageInputStream input) throws IOException {
        reader.setInput(input, true, true);
        ImageDimensions dims = new ImageDimensions(reader.getWidth(0), reader.getHeight(0));
        if (!withinAllowedDimensions(dims)) {
            throw terminalFailure(FailureReason.MEDIA_DIMENSIONS_REJECTED);
        }
        var warned = new AtomicBoolean();
        reader.addIIOReadWarningListener((source, warning) -> warned.set(true));
        if (reader.read(0) == null || warned.get()) {
            throw terminalFailure(FailureReason.MEDIA_INVALID_IMAGE);
        }
    }

    private boolean withinAllowedDimensions(ImageDimensions dims) {
        if (dims.width() < 1 || dims.height() < 1) return false;
        return (long) dims.width() * dims.height() <= properties.getMediaMaxPixels();
    }

    private static MediaFailure retryableFailure(FailureReason reason) {
        return new MediaFailure(reason, true);
    }

    private static MediaFailure terminalFailure(FailureReason reason) {
        return new MediaFailure(reason, false);
    }

    @PreDestroy
    public void close() {
        downloads.shutdownNow();
    }
}
