package com.smarttijara.instagram;

import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
        Future<Media> task;
        try {
            task = downloads.submit(() -> {
                InetAddress[] addresses = resolver.resolve(uri.getHost());
                if (addresses == null || addresses.length == 0) throw failure(FailureReason.MEDIA_DNS_FAILED, true);
                if (Arrays.stream(addresses).anyMatch(address -> !publicAddress(address)))
                    throw failure(FailureReason.MEDIA_ADDRESS_REJECTED, false);
                Downloaded downloaded = transport.fetch(request, addresses.clone(), properties.getMediaMaxBytes(), timeoutSeconds * 1000);
                return validate(downloaded);
            });
        } catch (RejectedExecutionException unavailable) {
            throw failure(FailureReason.MEDIA_BUSY, true);
        }
        try {
            return task.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            request.abort();
            task.cancel(true);
            throw failure(FailureReason.MEDIA_TIMEOUT, true);
        } catch (InterruptedException interrupted) {
            request.abort();
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw failure(FailureReason.MEDIA_DOWNLOAD_FAILED, true);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof MediaFailure mediaFailure) throw mediaFailure;
            if (failed.getCause() instanceof UnknownHostException) throw failure(FailureReason.MEDIA_DNS_FAILED, true);
            throw failure(FailureReason.MEDIA_DOWNLOAD_FAILED, true);
        }
    }

    private static URI validatedUri(String value, boolean inbound) {
        try {
            if (value == null || value.isBlank() || value.length() > 8192) throw new IllegalArgumentException();
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                    || uri.getFragment() != null || (uri.getPort() != -1 && uri.getPort() != 443))
                throw new IllegalArgumentException();
            host = host.toLowerCase(Locale.ROOT);
            boolean allowed = inbound ? host.equals("lookaside.fbsbx.com")
                    || host.endsWith(".fbcdn.net") || host.endsWith(".cdninstagram.com")
                    : host.equals("res.cloudinary.com");
            if (!allowed) throw new IllegalArgumentException();
            return uri;
        } catch (IllegalArgumentException invalid) {
            throw failure(FailureReason.MEDIA_URL_REJECTED, false);
        }
    }

    static boolean publicAddress(InetAddress address) {
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int first = bytes[0] & 255;
        int second = bytes[1] & 255;
        if (bytes.length == 4) {
            int third = bytes[2] & 255;
            return first != 0 && first != 10 && first != 127 && first < 224
                    && !(first == 100 && second >= 64 && second <= 127)
                    && !(first == 169 && second == 254) && !(first == 172 && second >= 16 && second <= 31)
                    && !(first == 192 && (second == 168 || (second == 0 && (third == 0 || third == 2))
                        || (second == 88 && third == 99)))
                    && !(first == 198 && (second == 18 || second == 19 || (second == 51 && third == 100)))
                    && !(first == 203 && second == 0 && third == 113);
        }
        if (bytes.length != 16 || (first & 224) != 32) return false;
        return !(first == 32 && second == 1 && ((bytes[2] & 255) <= 1
                    || ((bytes[2] & 255) == 13 && (bytes[3] & 255) == 184)))
                && !(first == 32 && second == 2)
                && !(first == 63 && second == 255 && (bytes[2] & 240) == 0);
    }

    static DnsResolver pinnedResolver(String hostname, InetAddress[] addresses) {
        InetAddress[] pinned = addresses.clone();
        return requested -> {
            if (!hostname.equalsIgnoreCase(requested)) throw new UnknownHostException("MEDIA_HOST_MISMATCH");
            return pinned.clone();
        };
    }

    private static Downloaded fetch(HttpGet request, InetAddress[] addresses, int maxBytes, int timeoutMillis) throws IOException {
        var sockets = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("https", SSLConnectionSocketFactory.getSocketFactory()).build();
        var connections = new PoolingHttpClientConnectionManager(sockets, pinnedResolver(request.getURI().getHost(), addresses));
        var config = RequestConfig.custom().setConnectTimeout(timeoutMillis).setSocketTimeout(timeoutMillis)
                .setConnectionRequestTimeout(timeoutMillis).build();
        try (var client = HttpClients.custom().setConnectionManager(connections).disableRedirectHandling()
                    .disableAutomaticRetries().disableContentCompression().setDefaultRequestConfig(config).build();
                CloseableHttpResponse response = client.execute(request)) {
            return readResponse(response, maxBytes);
        }
    }

    static Downloaded readResponse(CloseableHttpResponse response, int maxBytes) throws IOException {
        int status = response.getStatusLine().getStatusCode();
        if (status >= 300 && status < 400) throw failure(FailureReason.MEDIA_REDIRECT_REJECTED, false);
        if (status == 401 || status == 403 || status == 404 || status == 410)
            throw failure(FailureReason.MEDIA_EXPIRED, false);
        if (status != 200) throw failure(FailureReason.MEDIA_HTTP_REJECTED, status == 429 || status >= 500);
        HttpEntity entity = response.getEntity();
        if (entity == null) throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
        if (entity.getContentLength() > maxBytes) throw failure(FailureReason.MEDIA_TOO_LARGE, false);
        String type = entity.getContentType() == null ? "" : entity.getContentType().getValue();
        try (var input = entity.getContent(); var output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw failure(FailureReason.MEDIA_TIMEOUT, true);
                if (output.size() > maxBytes - count) throw failure(FailureReason.MEDIA_TOO_LARGE, false);
                output.write(buffer, 0, count);
            }
            return new Downloaded(output.toByteArray(), type);
        }
    }

    private Media validate(Downloaded downloaded) {
        byte[] bytes = downloaded.bytes();
        if (bytes == null || bytes.length == 0) throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
        if (bytes.length > properties.getMediaMaxBytes()) throw failure(FailureReason.MEDIA_TOO_LARGE, false);
        String mime = downloaded.contentType() == null ? ""
                : downloaded.contentType().split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        String extension;
        if ("image/png".equals(mime) && bytes.length >= PNG_SIGNATURE.length
                && Arrays.equals(Arrays.copyOf(bytes, PNG_SIGNATURE.length), PNG_SIGNATURE)) extension = "png";
        else if ("image/jpeg".equals(mime) && bytes.length >= 3 && (bytes[0] & 255) == 255
                && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255) extension = "jpg";
        else throw failure(FailureReason.MEDIA_MIME_REJECTED, false);
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > properties.getMediaMaxPixels())
                    throw failure(FailureReason.MEDIA_DIMENSIONS_REJECTED, false);
                var warned = new java.util.concurrent.atomic.AtomicBoolean();
                reader.addIIOReadWarningListener((source, warning) -> warned.set(true));
                if (reader.read(0) == null || warned.get()) throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException malformed) {
            throw failure(FailureReason.MEDIA_INVALID_IMAGE, false);
        }
        return new Media(bytes, mime, extension);
    }

    private static MediaFailure failure(FailureReason reason, boolean retryable) { return new MediaFailure(reason, retryable); }

    @PreDestroy
    public void close() { downloads.shutdownNow(); }
}
