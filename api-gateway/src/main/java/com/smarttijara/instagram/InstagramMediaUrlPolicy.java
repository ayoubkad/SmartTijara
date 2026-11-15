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

    @FunctionalInterface
    interface Transport {
        Downloaded fetch(HttpGet request, InetAddress[] addresses, int maxBytes, int timeoutMillis) throws IOException;
    }

    public Media download(String url, boolean inbound) {
        if (!properties.isMediaEnabled()) throw failure(FailureReason.MEDIA_DISABLED, false);
        URI uri = validatedUri(url, inbound);
        HttpGet request = new HttpGet(uri);
        int timeoutSeconds = Math.max(1, Math.min(properties.getMediaTimeoutSeconds(), 60));
        Future<Media> task = submitDownloadTask(uri, request, timeoutSeconds);
        return awaitDownloadTask(request, task, timeoutSeconds);
    }

    private Future<Media> submitDownloadTask(URI uri, HttpGet request, int timeoutSeconds) {
        try {
            return downloads.submit(() -> executePinnedDownload(uri, request, timeoutSeconds));
        } catch (RejectedExecutionException unavailable) {
            throw failure(FailureReason.MEDIA_BUSY, true);
        }
    }

    private Media executePinnedDownload(URI uri, HttpGet request, int timeoutSeconds) throws IOException {
        InetAddress[] addresses = resolvePublicAddresses(uri.getHost());
        Downloaded downloaded = transport.fetch(
                request, addresses.clone(), properties.getMediaMaxBytes(), timeoutSeconds * 1000);
        return validate(downloaded);
    }

    private InetAddress[] resolvePublicAddresses(String host) throws UnknownHostException {
        InetAddress[] addresses = resolver.resolve(host);
        if (addresses == null || addresses.length == 0) {
            throw failure(FailureReason.MEDIA_DNS_FAILED, true);
        }
        if (Arrays.stream(addresses).anyMatch(address -> !publicAddress(address))) {
            throw failure(FailureReason.MEDIA_ADDRESS_REJECTED, false);
        }
        return addresses;
    }

    private static Media awaitDownloadTask(HttpGet request, Future<Media> task, int timeoutSeconds) {
        try {
            return task.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            cancelRequest(request, task);
            throw failure(FailureReason.MEDIA_TIMEOUT, true);
        } catch (InterruptedException interrupted) {
            cancelRequest(request, task);
            Thread.currentThread().interrupt();
            throw failure(FailureReason.MEDIA_DOWNLOAD_FAILED, true);
        } catch (ExecutionException failed) {
            throw mapDownloadExecutionFailure(failed);
        }
    }

    private static MediaFailure mapDownloadExecutionFailure(ExecutionException failed) {
        if (failed.getCause() instanceof MediaFailure mediaFailure) return mediaFailure;
        if (failed.getCause() instanceof UnknownHostException) return failure(FailureReason.MEDIA_DNS_FAILED, true);
        return failure(FailureReason.MEDIA_DOWNLOAD_FAILED, true);
    }

    private static void cancelRequest(HttpGet request, Future<Media> task) {
        request.abort();
        task.cancel(true);
    }

    private static URI validatedUri(String value, boolean inbound) {
        if (value == null || value.isBlank()) throw failure(FailureReason.MEDIA_URL_REJECTED, false);
        if (value.length() > 8192) throw failure(FailureReason.MEDIA_URL_REJECTED, false);
        return parseAndCheckAllowedUri(value, inbound);
    }

    private static URI parseAndCheckAllowedUri(String value, boolean inbound) {
        try {
            URI uri = URI.create(value);
            if (!isValidHttpsEndpoint(uri) || !isAllowedMediaHost(uri.getHost(), inbound)) {
                throw failure(FailureReason.MEDIA_URL_REJECTED, false);
            }
            return uri;
        } catch (IllegalArgumentException invalid) {
            throw failure(FailureReason.MEDIA_URL_REJECTED, false);
        }
    }

    private static boolean isValidHttpsEndpoint(URI uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) return false;
        if (uri.getUserInfo() != null || uri.getFragment() != null) return false;
        return uri.getPort() == -1 || uri.getPort() == 443;
    }

    private static boolean isAllowedMediaHost(String rawHost, boolean inbound) {
        String host = rawHost.toLowerCase(Locale.ROOT);
        if (!inbound) return host.equals("res.cloudinary.com");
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
        assertSuccessHttpStatus(response.getStatusLine().getStatusCode());
        HttpEntity entity = response.getEntity();
        if (entity == null) throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
        if (entity.getContentLength() > maxBytes) throw failure(FailureReason.MEDIA_TOO_LARGE, false);
        String type = entity.getContentType() == null ? "" : entity.getContentType().getValue();
        try (var input = entity.getContent()) {
            return new Downloaded(readBoundedBytes(input, maxBytes), type);
        }
    }

    private static void assertSuccessHttpStatus(int status) {
        if (isRedirectStatus(status)) throw failure(FailureReason.MEDIA_REDIRECT_REJECTED, false);
        if (EXPIRED_HTTP_STATUSES.contains(status)) throw failure(FailureReason.MEDIA_EXPIRED, false);
        if (status != 200) throw failure(FailureReason.MEDIA_HTTP_REJECTED, status == 429 || status >= 500);
    }

    private static boolean isRedirectStatus(int status) {
        return status >= 300 && status < 400;
    }

    private static byte[] readBoundedBytes(InputStream input, int maxBytes) throws IOException {
        try (var output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw failure(FailureReason.MEDIA_TIMEOUT, true);
                if (output.size() > maxBytes - count) throw failure(FailureReason.MEDIA_TOO_LARGE, false);
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private Media validate(Downloaded downloaded) {
        byte[] bytes = downloaded.bytes();
        if (bytes == null || bytes.length == 0) throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
        if (bytes.length > properties.getMediaMaxBytes()) throw failure(FailureReason.MEDIA_TOO_LARGE, false);
        String mime = normalizeMime(downloaded.contentType());
        String extension = detectImageExtension(bytes, mime);
        verifyImageDecodable(bytes);
        return new Media(bytes, mime, extension);
    }

    private static String normalizeMime(String contentType) {
        if (contentType == null) return "";
        return contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    }

    private static String detectImageExtension(byte[] bytes, String mime) {
        if ("image/png".equals(mime) && isPngSignature(bytes)) return "png";
        if ("image/jpeg".equals(mime) && isJpegSignature(bytes)) return "jpg";
        throw failure(FailureReason.MEDIA_MIME_REJECTED, false);
    }

    private static boolean isPngSignature(byte[] bytes) {
        if (bytes.length < PNG_SIGNATURE.length) return false;
        return Arrays.equals(Arrays.copyOf(bytes, PNG_SIGNATURE.length), PNG_SIGNATURE);
    }

    private static boolean isJpegSignature(byte[] bytes) {
        if (bytes.length < 3) return false;
        return (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255;
    }

    private void verifyImageDecodable(byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
            ImageReader reader = readers.next();
            try {
                readAndVerifyDimensions(reader, input);
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException malformed) {
            throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
        }
    }

    private void readAndVerifyDimensions(ImageReader reader, MemoryCacheImageInputStream input) throws IOException {
        reader.setInput(input, true, true);
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        if (!withinAllowedDimensions(width, height)) {
            throw failure(FailureReason.MEDIA_DIMENSIONS_REJECTED, false);
        }
        var warned = new AtomicBoolean();
        reader.addIIOReadWarningListener((source, warning) -> warned.set(true));
        if (reader.read(0) == null || warned.get()) {
            throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
        }
    }

    private boolean withinAllowedDimensions(int width, int height) {
        if (width < 1 || height < 1) return false;
        return (long) width * height <= properties.getMediaMaxPixels();
    }

    private static MediaFailure failure(FailureReason reason, boolean retryable) {
        return new MediaFailure(reason, retryable);
    }

    @PreDestroy
    public void close() {
        downloads.shutdownNow();
    }
}
