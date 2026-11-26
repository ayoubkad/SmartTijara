package com.smarttijara.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cloudinary.Api;
import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.cloudinary.api.ApiResponse;
import com.cloudinary.api.RateLimit;
import com.cloudinary.utils.ObjectUtils;
import com.smarttijara.storage.CloudinaryMedia.InspectedAsset;
import com.smarttijara.storage.CloudinaryMedia.ResourceInspectionSpec;
import com.smarttijara.storage.CloudinaryMedia.SignedImageVerificationCommand;
import com.smarttijara.storage.CloudinaryMedia.SignedUpload;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockMultipartFile;

class CloudinaryStorageServiceImplTest {

    @Test
    void validPngUploadsWithImageResourceTypeAllowedFormatsAndSellerFolder() throws Exception {
        Cloudinary cloudinary = mock(Cloudinary.class);
        Uploader uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        when(uploader.upload(any(byte[].class), any())).thenReturn(
                Map.of("secure_url", "https://res.cloudinary.com/demo/image/upload/v1/smarttijara/products/test.png"));

        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        MockMultipartFile file = new MockMultipartFile("image", "item.png", "image/png", baos.toByteArray());

        CloudinaryStorageServiceImpl service = new CloudinaryStorageServiceImpl(cloudinary);
        UUID sellerId = UUID.randomUUID();
        String url = service.uploadImage(sellerId, file);

        assertThat(url).startsWith("https://res.cloudinary.com/");
        verify(uploader).upload(any(byte[].class), argThat(options ->
                "image".equals(options.get("resource_type"))
                        && List.of("jpg", "png", "webp").equals(options.get("allowed_formats"))
                        && ("smarttijara/products/" + sellerId).equals(options.get("folder"))));
    }

    @Test
    void rejectsSvgHtmlAndArbitraryBytesDisguisedAsPng() {
        Cloudinary cloudinary = mock(Cloudinary.class);
        CloudinaryStorageServiceImpl service = new CloudinaryStorageServiceImpl(cloudinary);

        for (byte[] payload : List.of(
                "<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8),
                "<html><body>not an image</body></html>".getBytes(StandardCharsets.UTF_8),
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01})) {
            MockMultipartFile malicious = new MockMultipartFile("image", "evil.png", "image/png", payload);
            assertThatThrownBy(() -> service.uploadImage(UUID.randomUUID(), malicious))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void deleteImageByUrlDestroysOnlyOwnedProductAssets() throws Exception {
        Cloudinary cloudinary = mock(Cloudinary.class);
        Uploader uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        CloudinaryStorageServiceImpl service = new CloudinaryStorageServiceImpl(cloudinary);

        UUID sellerA = UUID.randomUUID();
        UUID sellerB = UUID.randomUUID();
        String sellerAUrl = "https://res.cloudinary.com/demo/image/upload/v1700000000/smarttijara/products/"
                + sellerA + "/shoe_01.jpg";

        service.deleteImageByUrl(sellerB, sellerAUrl);
        verify(uploader, never()).destroy(any(), any());

        service.deleteImageByUrl(sellerA, sellerAUrl);
        verify(uploader).destroy(eq("smarttijara/products/" + sellerA + "/shoe_01"),
                eq(Map.of("resource_type", "image", "invalidate", true)));
    }

    @Test
    void rejectsVideoLongerThanTwentyFiveSecondsAndOversizedEagerDerivative() {
        UUID sellerId = UUID.randomUUID();
        String publicId = "smarttijara/products/" + sellerId + "/clipabcdef";
        ResourceInspectionSpec spec = new ResourceInspectionSpec("demo", sellerId, publicId, "video");
        assertThatThrownBy(() -> CloudinaryStorageServiceImpl.inspectResource(spec, Map.of(
                "format", "mp4", "bytes", 2_000_000, "duration", 25.4, "width", 640, "height", 360,
                "secure_url", "https://res.cloudinary.com/demo/video/upload/" + publicId + ".mp4")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("MEDIA_DURATION_INVALID");
        assertThatThrownBy(() -> CloudinaryStorageServiceImpl.inspectResource(spec, Map.of(
                "format", "mov", "bytes", 2_000_000, "duration", 18.5, "width", 640, "height", 360,
                "secure_url", "https://res.cloudinary.com/demo/video/upload/" + publicId + ".mov",
                "eager", List.of(Map.of("bytes", 17_000_000)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("MEDIA_TOO_LARGE");
    }

    @Test
    void signsUploadInsideTheSellerFolder() {
        Cloudinary cloudinary = new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "demo", "api_key", "1234567890", "api_secret", "synthetic-secret"));
        UUID sellerId = UUID.randomUUID();
        CloudinaryStorageServiceImpl service = new CloudinaryStorageServiceImpl(cloudinary);

        SignedUpload video = service.signProductMediaUpload(sellerId, "video");
        assertValidSignedUpload(cloudinary, sellerId, video, "mp4,mov,webm");
        assertThat(video.maxDurationSeconds()).isEqualTo(25.0);
        assertThat(video.eager()).contains("vc_h264");

        SignedUpload image = service.signProductMediaUpload(sellerId, "image");
        assertValidSignedUpload(cloudinary, sellerId, image, "jpg,png,webp");
    }

    private static void assertValidSignedUpload(
            Cloudinary cloudinary, UUID sellerId, SignedUpload signed, String expectedFormats) {
        assertThat(signed.publicId()).startsWith("smarttijara/products/" + sellerId + "/");
        String assetId = signed.publicId().substring(signed.folder().length() + 1);
        assertThat(assetId).doesNotContain("/");
        String expectedSig = cloudinary.apiSignRequest(Map.of(
                "allowed_formats", expectedFormats,
                "eager", signed.eager(),
                "eager_async", "true",
                "folder", signed.folder(),
                "public_id", assetId,
                "timestamp", signed.timestamp()), "synthetic-secret");
        assertThat(signed.signature()).isEqualTo(expectedSig);
    }

    @Test
    void parsesStringMetadataAndRejectsAnOversizedReadyDerivative() {
        UUID sellerId = UUID.randomUUID();
        String publicId = "smarttijara/products/" + sellerId + "/clipabcdef";
        ResourceInspectionSpec spec = new ResourceInspectionSpec("demo", sellerId, publicId, "video");
        InspectedAsset accepted = CloudinaryStorageServiceImpl.inspectResource(spec, Map.of(
                "format", "mp4", "bytes", "2400", "duration", "18.5", "width", "640", "height", "360",
                "secure_url", "https://res.cloudinary.com/demo/video/upload/" + publicId + ".mp4"));
        assertParsedVideoMetadata(accepted, publicId);
        assertThatThrownBy(() -> CloudinaryStorageServiceImpl.inspectResource(spec, Map.of(
                "format", "mp4", "bytes", 2_000, "duration", 8, "secure_url", "https://res.cloudinary.com/demo/v.mp4",
                "eager", List.of(Map.of("bytes", "17000000", "status", "complete")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("MEDIA_TOO_LARGE");
    }

    private static void assertParsedVideoMetadata(InspectedAsset accepted, String publicId) {
        assertThat(accepted.durationSeconds()).isEqualTo(18.5);
        assertThat(accepted.bytes()).isEqualTo(2400L);
        assertThat(accepted.deliveryUrl()).isEqualTo(
                "https://res.cloudinary.com/demo/video/upload/f_mp4,vc_h264,ac_aac,c_limit,w_1280,h_1280,br_2m/"
                        + publicId + ".mp4");
    }

    @Test
    void verifiesVideoWithSingleExplicitCallAndZeroAdminApiCalls() throws Exception {
        Harness harness = harness();
        when(harness.uploader.explicit(eq(harness.publicId), any())).thenReturn(videoResource("4"));

        InspectedAsset asset = harness.service.verifyUploadedAsset(
                harness.sellerId, harness.publicId, "video");

        assertThat(asset.durationSeconds()).isEqualTo(4.0);
        verify(harness.api, never()).resource(any(), any());
        verify(harness.uploader).explicit(eq(harness.publicId), argThat(CloudinaryStorageServiceImplTest::explicitVideoMetadata));
    }

    @Test
    void logsResourceKeysWhenDurationStaysMissing() throws Exception {
        Harness harness = harness();
        when(harness.uploader.explicit(eq(harness.publicId), any())).thenReturn(videoResource(0));
        Logger logger = (Logger) LoggerFactory.getLogger(CloudinaryStorageServiceImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatThrownBy(() -> harness.service.verifyUploadedAsset(harness.sellerId, harness.publicId, "video"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("MEDIA_DURATION_INVALID");
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).anyMatch(event -> {
            String message = event.getFormattedMessage();
            return message.contains("product_media_duration_missing")
                    && message.contains(harness.publicId)
                    && message.contains("duration");
        });
        verify(harness.api, never()).resource(any(), any());
        verify(harness.uploader).explicit(eq(harness.publicId), argThat(CloudinaryStorageServiceImplTest::explicitVideoMetadata));
    }

    @Test
    void verifiesSignedImageLocallyWithoutAnyCloudinaryHttpCalls() throws Exception {
        Cloudinary raw = new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "demo", "api_key", "1234567890", "api_secret", "synthetic-secret"));
        Cloudinary cloudinary = spy(raw);
        Api api = mock(Api.class);
        Uploader uploader = mock(Uploader.class);
        doReturn(api).when(cloudinary).api();
        doReturn(uploader).when(cloudinary).uploader();
        UUID sellerId = UUID.randomUUID();
        String publicId = "smarttijara/products/" + sellerId + "/photo_01";
        long version = 1732000123L;
        String validSignature = raw.apiSignRequest(
                Map.of("public_id", publicId, "version", String.valueOf(version)), "synthetic-secret");

        CloudinaryStorageServiceImpl service = new CloudinaryStorageServiceImpl(cloudinary);
        InspectedAsset asset = service.verifySignedImageUpload(new SignedImageVerificationCommand(
                sellerId, publicId, version, validSignature, "webp", 98_432L, 1080, 720));

        assertSignedImageAssetFields(asset, publicId, version);
        verify(api, never()).resource(any(), any());
        verify(uploader, never()).explicit(any(), any());
        assertSignedImageRejections(service, new SignedImageVerificationCommand(
                sellerId, publicId, version, validSignature, "webp", 98_432L, 1080, 720));
    }

    private static void assertSignedImageAssetFields(InspectedAsset asset, String publicId, long version) {
        assertThat(asset).extracting(
                InspectedAsset::publicId,
                InspectedAsset::resourceType,
                InspectedAsset::format,
                InspectedAsset::bytes,
                InspectedAsset::width,
                InspectedAsset::height,
                InspectedAsset::mimeType)
                .containsExactly(publicId, "image", "webp", 98_432L, 1080, 720, "image/jpeg");
        assertThat(asset.sourceUrl()).isEqualTo(
                "https://res.cloudinary.com/demo/image/upload/v" + version + "/" + publicId + ".webp");
        assertThat(asset.deliveryUrl()).isEqualTo(
                "https://res.cloudinary.com/demo/image/upload/f_jpg,q_auto:good,w_1080,c_limit/" + publicId + ".jpg");
    }

    private static void assertSignedImageRejections(
            CloudinaryStorageServiceImpl service, SignedImageVerificationCommand valid) {
        assertSignedRejection(service, new SignedImageVerificationCommand(
                valid.sellerId(), valid.publicId(), valid.version(), "forged-signature",
                valid.format(), valid.bytes(), valid.width(), valid.height()), "MEDIA_FORBIDDEN");
        assertSignedRejection(service, new SignedImageVerificationCommand(
                UUID.randomUUID(), valid.publicId(), valid.version(), valid.signature(),
                valid.format(), valid.bytes(), valid.width(), valid.height()), "MEDIA_FORBIDDEN");
        assertSignedRejection(service, new SignedImageVerificationCommand(
                valid.sellerId(), valid.publicId(), valid.version(), valid.signature(),
                "svg", valid.bytes(), valid.width(), valid.height()), "MEDIA_FORMAT_INVALID");
        assertSignedRejection(service, new SignedImageVerificationCommand(
                valid.sellerId(), valid.publicId(), valid.version(), valid.signature(),
                "jpg", CloudinaryMedia.MAX_IMAGE_BYTES + 1, valid.width(), valid.height()), "MEDIA_TOO_LARGE");
        assertSignedRejection(service, new SignedImageVerificationCommand(
                valid.sellerId(), valid.publicId(), valid.version(), valid.signature(),
                "jpg", 0L, valid.width(), valid.height()), "MEDIA_TOO_LARGE");
    }

    private static void assertSignedRejection(
            CloudinaryStorageServiceImpl service, SignedImageVerificationCommand cmd, String expectedMessage) {
        assertThatThrownBy(() -> service.verifySignedImageUpload(cmd))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(expectedMessage);
    }

    private static Harness harness() throws Exception {
        Cloudinary cloudinary = spy(new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "demo", "api_key", "1234567890", "api_secret", "synthetic-secret")));
        Api api = mock(Api.class);
        Uploader uploader = mock(Uploader.class);
        doReturn(api).when(cloudinary).api();
        doReturn(uploader).when(cloudinary).uploader();
        UUID sellerId = UUID.randomUUID();
        String publicId = "smarttijara/products/" + sellerId + "/clipabcdef";
        AdminResource admin = new AdminResource();
        admin.putAll(videoResource(null));
        admin.remove("duration");
        when(api.resource(eq(publicId), any())).thenReturn(admin);
        return new Harness(new CloudinaryStorageServiceImpl(cloudinary), api, uploader, sellerId, publicId, admin);
    }

    private static Map<String, Object> videoResource(Object duration) {
        Map<String, Object> resource = new HashMap<>();
        resource.put("format", "mp4");
        resource.put("bytes", 2_000_000);
        resource.put("width", 640);
        resource.put("height", 360);
        resource.put("secure_url", "https://res.cloudinary.com/demo/video.mp4");
        if (duration != null) {
            resource.put("duration", duration);
        }
        return resource;
    }

    private static boolean requestsVideoMetadata(Map<?, ?> options) {
        return "video".equals(options.get("resource_type"))
                && Boolean.TRUE.equals(options.get("image_metadata"))
                && Boolean.TRUE.equals(options.get("media_metadata"));
    }

    private static boolean explicitVideoMetadata(Map<?, ?> options) {
        return "upload".equals(options.get("type")) && requestsVideoMetadata(options);
    }

    private record Harness(
            CloudinaryStorageServiceImpl service,
            Api api,
            Uploader uploader,
            UUID sellerId,
            String publicId,
            AdminResource admin) {}

    @SuppressWarnings("rawtypes")
    private static final class AdminResource extends HashMap implements ApiResponse {
        @Override
        public Map<String, RateLimit> rateLimits() {
            return Map.of();
        }

        @Override
        public RateLimit apiRateLimit() {
            return null;
        }
    }
}
