package com.smarttijara.webhook;

import com.smarttijara.security.UrlSecurityValidator;
import com.smarttijara.storage.CloudinaryMedia;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Rejects Cloudinary videos whose advertised size exceeds the WhatsApp client limit. */
public final class CloudinaryDeliveryGuard {
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private CloudinaryDeliveryGuard() {}

    public static boolean permitted(String url, String mediaType) {
        if (url == null || !UrlSecurityValidator.isSafePublicHttpsUrl(url)) {
            return false;
        }
        if (!"video".equals(mediaType) || !url.contains("://res.cloudinary.com/")) {
            return true;
        }
        Long length = contentLength(url);
        return length == null || length <= CloudinaryMedia.MAX_WHATSAPP_VIDEO_BYTES;
    }

    static Long contentLength(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .timeout(Duration.ofSeconds(3)).build();
            HttpResponse<Void> response = CLIENT.send(request, HttpResponse.BodyHandlers.discarding());
            var length = response.headers().firstValueAsLong("Content-Length");
            return length.isPresent() ? length.getAsLong() : null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception failure) {
            return null;
        }
    }
}
