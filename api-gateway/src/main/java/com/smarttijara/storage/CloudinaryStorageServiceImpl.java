package com.smarttijara.storage;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.smarttijara.storage.CloudinaryMedia.InspectedAsset;
import com.smarttijara.storage.CloudinaryMedia.ResourceInspectionSpec;
import com.smarttijara.storage.CloudinaryMedia.SignedImageVerificationCommand;
import com.smarttijara.storage.CloudinaryMedia.SignedUpload;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Service
@RequiredArgsConstructor
public class CloudinaryStorageServiceImpl implements ImageStorageService {

    private static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
    private static final long MAX_IMAGE_PIXELS = 40_000_000L;
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    private static final Set<String> IMAGE_FORMATS = Set.of("jpg", "jpeg", "png", "webp");
    private static final Set<String> VIDEO_FORMATS = Set.of("mp4", "mov", "webm");
    private static final Set<String> SUPPORTED_RESOURCE_TYPES =
            java.util.Collections.unmodifiableSet(new java.util.HashSet<>(List.of("image", "video")));
    private static final String IMAGE_EAGER = "f_jpg,q_auto:good,w_1080,c_limit";
    private static final String VIDEO_EAGER = "f_mp4,vc_h264,ac_aac,c_limit,w_1280,h_1280,br_2m";
    private static final Map<String, MediaUploadProfile> UPLOAD_PROFILES = Map.of(
            "image", new MediaUploadProfile(
                    "image", List.of("jpg", "png", "webp"), IMAGE_EAGER,
                    CloudinaryMedia.MAX_IMAGE_BYTES, null),
            "video", new MediaUploadProfile(
                    "video", List.of("mp4", "mov", "webm"), VIDEO_EAGER,
                    CloudinaryMedia.MAX_VIDEO_BYTES, CloudinaryMedia.MAX_VIDEO_SECONDS));

    private final Cloudinary cloudinary;

    private record ImageBuffer(byte[] bytes) {}

    private record MediaUploadProfile(
            String resourceType,
            List<String> formats,
            String eager,
            long maxBytes,
            Double maxSeconds) {}

    private record UploadSignSpec(
            String folder,
            String assetId,
            List<String> formats,
            String eager,
            long timestamp) {}

    private record ResourceView(ResourceInspectionSpec spec, boolean video, Map<?, ?> resource) {}

    private record ValidatedMetrics(String format, long bytes, Double duration) {}

    private record PositiveDimensions(Integer width, Integer height) {}

    private record Dimensions(int width, int height) {
        boolean withinLimits() {
            return width >= 1 && height >= 1 && (long) width * height <= MAX_IMAGE_PIXELS;
        }
    }

    @Override
    public String uploadImage(MultipartFile file) {
        return uploadImage(null, file);
    }

    @Override
    public String uploadImage(UUID sellerId, MultipartFile file) {
        byte[] bytes = validateProductImage(file);
        String folder = sellerId != null ? "smarttijara/products/" + sellerId : "smarttijara/products/unscoped";
        try {
            Map<?, ?> uploadResult = cloudinary.uploader().upload(bytes, ObjectUtils.asMap(
                    "resource_type", "image",
                    "allowed_formats", List.of("jpg", "png", "webp"),
                    "folder", folder));
            return uploadResult.get("secure_url").toString();
        } catch (IOException e) {
            log.error("Failed to upload image to Cloudinary", e);
            throw new RuntimeException("Failed to upload image", e);
        }
    }

    @Override
    public void deleteImageByUrl(UUID sellerId, String imageUrl) {
        if (sellerId == null || !StringUtils.hasText(imageUrl)) {
            return;
        }
        String publicId = extractOwnedPublicId(sellerId, imageUrl);
        if (publicId == null) {
            return;
        }
        try {
            cloudinary.uploader().destroy(publicId, Map.of("resource_type", "image", "invalidate", true));
        } catch (Exception e) {
            log.warn("Failed to delete product image from Cloudinary sellerId={} publicId={}", sellerId, publicId);
        }
    }

    @Override
    public SignedUpload signProductMediaUpload(UUID sellerId, String mediaType) {
        MediaUploadProfile profile = sellerId == null || mediaType == null ? null : UPLOAD_PROFILES.get(mediaType);
        if (profile == null) {
            throw new IllegalArgumentException("MEDIA_TYPE_INVALID");
        }
        UploadSignSpec spec = createUploadSignSpec(sellerId, profile);
        return buildSignedUpload(spec, profile);
    }

    private static UploadSignSpec createUploadSignSpec(UUID sellerId, MediaUploadProfile profile) {
        return new UploadSignSpec(
                "smarttijara/products/" + sellerId,
                UUID.randomUUID().toString().replace("-", ""),
                profile.formats(),
                profile.eager(),
                System.currentTimeMillis() / 1000L);
    }

    private SignedUpload buildSignedUpload(UploadSignSpec spec, MediaUploadProfile profile) {
        return new SignedUpload(
                cloudinary.config.cloudName,
                cloudinary.config.apiKey,
                spec.timestamp(),
                signUploadParams(spec),
                spec.folder(),
                spec.folder() + "/" + spec.assetId(),
                profile.resourceType(),
                spec.formats(),
                spec.eager(),
                profile.maxBytes(),
                profile.maxSeconds());
    }

    private String signUploadParams(UploadSignSpec spec) {
        Map<String, Object> toSign = new LinkedHashMap<>();
        toSign.put("allowed_formats", String.join(",", spec.formats()));
        toSign.put("eager", spec.eager());
        toSign.put("eager_async", "true");
        toSign.put("folder", spec.folder());
        toSign.put("public_id", spec.assetId());
        toSign.put("timestamp", spec.timestamp());
        return cloudinary.apiSignRequest(toSign, cloudinary.config.apiSecret);
    }

    @Override
    public InspectedAsset verifyUploadedAsset(UUID sellerId, String publicId, String resourceType) {
        if (!ownedPublicId(sellerId, publicId) || !SUPPORTED_RESOURCE_TYPES.contains(resourceType)) {
            throw new IllegalArgumentException("MEDIA_FORBIDDEN");
        }
        try {
            var spec = new ResourceInspectionSpec(cloudinary.config.cloudName, sellerId, publicId, resourceType);
            return inspectResource(spec, loadResource(spec));
        } catch (IllegalArgumentException rejected) {
            throw rejected;
        } catch (Exception failure) {
            log.warn("product_media_verify_failed resourceType={} reason={}", resourceType, failure.getClass().getSimpleName());
            throw new IllegalArgumentException("MEDIA_UNVERIFIED");
        }
    }

    @Override
    public InspectedAsset verifySignedImageUpload(SignedImageVerificationCommand cmd) {
        requireValidSignedImageFields(cmd);
        verifyCloudinaryResponseSignature(cmd);
        String normalizedFormat = resolveValidatedImageFormat(cmd);
        validateSignedImageSize(cmd);
        PositiveDimensions dims = positiveDimensions(cmd);
        String cloudName = cloudinary.config.cloudName;
        String sourceUrl = "https://res.cloudinary.com/" + cloudName + "/image/upload/v"
                + cmd.version() + "/" + cmd.publicId() + "." + normalizedFormat;
        String delivery = "https://res.cloudinary.com/" + cloudName + "/image/upload/"
                + IMAGE_EAGER + "/" + cmd.publicId() + ".jpg";
        return new InspectedAsset(
                cmd.publicId(),
                "image",
                normalizedFormat,
                sourceUrl,
                delivery,
                delivery,
                cmd.bytes(),
                null,
                dims.width(),
                dims.height(),
                "image/jpeg");
    }

    private static void requireValidSignedImageFields(SignedImageVerificationCommand cmd) {
        if (cmd == null || !ownedPublicId(cmd.sellerId(), cmd.publicId())) {
            throw new IllegalArgumentException("MEDIA_FORBIDDEN");
        }
        if (!hasPositiveVersion(cmd) || !StringUtils.hasText(cmd.signature())) {
            throw new IllegalArgumentException("MEDIA_FORBIDDEN");
        }
    }

    private static boolean hasPositiveVersion(SignedImageVerificationCommand cmd) {
        return cmd.version() != null && cmd.version() > 0;
    }

    private void verifyCloudinaryResponseSignature(SignedImageVerificationCommand cmd) {
        boolean validSignature;
        try {
            validSignature = cloudinary.verifyApiResponseSignature(
                    cmd.publicId(), String.valueOf(cmd.version()), cmd.signature().trim());
        } catch (RuntimeException failure) {
            validSignature = false;
        }
        if (!validSignature) {
            throw new IllegalArgumentException("MEDIA_FORBIDDEN");
        }
    }

    private static String resolveValidatedImageFormat(SignedImageVerificationCommand cmd) {
        String normalized = StringUtils.hasText(cmd.format())
                ? cmd.format().trim().toLowerCase(Locale.ROOT)
                : "jpg";
        if (!IMAGE_FORMATS.contains(normalized)) {
            throw new IllegalArgumentException("MEDIA_FORMAT_INVALID");
        }
        return normalized;
    }

    private static void validateSignedImageSize(SignedImageVerificationCommand cmd) {
        Long bytes = cmd.bytes();
        if (bytes == null) {
            return;
        }
        if (bytes <= 0 || bytes > CloudinaryMedia.MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("MEDIA_TOO_LARGE");
        }
    }

    private static PositiveDimensions positiveDimensions(SignedImageVerificationCommand cmd) {
        Integer width = cmd.width() != null && cmd.width() > 0 ? cmd.width() : null;
        Integer height = cmd.height() != null && cmd.height() > 0 ? cmd.height() : null;
        return new PositiveDimensions(width, height);
    }

    @Override
    public void destroyAsset(String publicId, String resourceType) {
        if (!StringUtils.hasText(publicId) || !SUPPORTED_RESOURCE_TYPES.contains(resourceType)) {
            throw new IllegalArgumentException("MEDIA_DESTROY_INVALID");
        }
        try {
            cloudinary.uploader().destroy(publicId, Map.of("resource_type", resourceType, "invalidate", true));
        } catch (Exception failure) {
            throw new IllegalStateException("MEDIA_DESTROY_FAILED", failure);
        }
    }

    public static boolean ownedPublicId(UUID sellerId, String publicId) {
        if (sellerId == null || publicId == null) {
            return false;
        }
        String prefix = "smarttijara/products/" + sellerId + "/";
        if (!publicId.startsWith(prefix)) {
            return false;
        }
        String asset = publicId.substring(prefix.length());
        return asset.matches("[A-Za-z0-9_-]{8,80}");
    }

    static InspectedAsset inspectResource(ResourceInspectionSpec spec, Map<?, ?> resource) {
        requireInspectableResource(spec, resource);
        ResourceView view = new ResourceView(spec, "video".equals(spec.resourceType()), resource);
        ValidatedMetrics metrics = new ValidatedMetrics(
                validateResourceFormat(view),
                validateResourceSize(view),
                view.video() ? extractValidatedVideoDuration(view) : null);
        return buildInspectedAsset(view, metrics);
    }

    private static void requireInspectableResource(ResourceInspectionSpec spec, Map<?, ?> resource) {
        if (spec == null || resource == null) {
            throw new IllegalArgumentException("MEDIA_FORBIDDEN");
        }
        if (!ownedPublicId(spec.sellerId(), spec.publicId())) {
            throw new IllegalArgumentException("MEDIA_FORBIDDEN");
        }
    }

    private static String validateResourceFormat(ResourceView view) {
        String format = stringValue(view.resource().get("format")).toLowerCase(Locale.ROOT);
        Set<String> allowed = view.video() ? VIDEO_FORMATS : IMAGE_FORMATS;
        if (!allowed.contains(format)) {
            throw new IllegalArgumentException("MEDIA_FORMAT_INVALID");
        }
        return format;
    }

    private static long validateResourceSize(ResourceView view) {
        long bytes = longValue(view.resource().get("bytes"));
        long maxBytes = view.video() ? CloudinaryMedia.MAX_VIDEO_BYTES : CloudinaryMedia.MAX_IMAGE_BYTES;
        if (bytes <= 0 || bytes > maxBytes) {
            throw new IllegalArgumentException("MEDIA_TOO_LARGE");
        }
        return bytes;
    }

    private static Double extractValidatedVideoDuration(ResourceView view) {
        Double duration = firstDuration(view.resource());
        if (!isWithinVideoDurationCap(duration)) {
            throw new IllegalArgumentException("MEDIA_DURATION_INVALID");
        }
        rejectOversizedEager(view.resource().get("eager"));
        return duration;
    }

    private static boolean isWithinVideoDurationCap(Double duration) {
        if (duration == null) {
            return false;
        }
        return duration > 0 && duration <= CloudinaryMedia.MAX_VIDEO_SECONDS;
    }

    private static InspectedAsset buildInspectedAsset(ResourceView view, ValidatedMetrics metrics) {
        ResourceInspectionSpec spec = view.spec();
        String sourceUrl = resolveSourceUrl(view);
        String delivery = buildCanonicalDeliveryUrl(view);
        String thumbnail = view.video()
                ? "https://res.cloudinary.com/" + spec.cloudName() + "/video/upload/so_0,f_jpg,w_640/" + spec.publicId() + ".jpg"
                : delivery;
        return new InspectedAsset(
                spec.publicId(),
                spec.resourceType(),
                metrics.format(),
                sourceUrl,
                delivery,
                thumbnail,
                metrics.bytes(),
                metrics.duration(),
                integerValue(view.resource().get("width")),
                integerValue(view.resource().get("height")),
                view.video() ? "video/mp4" : "image/jpeg");
    }

    private static String resolveSourceUrl(ResourceView view) {
        String sourceUrl = stringValue(view.resource().get("secure_url"));
        if (StringUtils.hasText(sourceUrl)) {
            return sourceUrl;
        }
        ResourceInspectionSpec spec = view.spec();
        String ext = view.video() ? "mp4" : "jpg";
        return "https://res.cloudinary.com/" + spec.cloudName() + "/" + spec.resourceType()
                + "/upload/" + spec.publicId() + "." + ext;
    }

    private static String buildCanonicalDeliveryUrl(ResourceView view) {
        ResourceInspectionSpec spec = view.spec();
        if (view.video()) {
            return "https://res.cloudinary.com/" + spec.cloudName() + "/video/upload/"
                    + VIDEO_EAGER + "/" + spec.publicId() + ".mp4";
        }
        return "https://res.cloudinary.com/" + spec.cloudName() + "/image/upload/"
                + IMAGE_EAGER + "/" + spec.publicId() + ".jpg";
    }

    private Map<String, Object> loadResource(ResourceInspectionSpec spec) throws Exception {
        Map<String, Object> resource = explicitResource(spec);
        if ("video".equals(spec.resourceType()) && positiveDuration(resource.get("duration")) == null) {
            log.warn("product_media_duration_missing publicId={} keys={}", spec.publicId(), resource.keySet());
        }
        return resource;
    }

    private Map<String, Object> explicitResource(ResourceInspectionSpec spec) throws Exception {
        return castResource(cloudinary.uploader().explicit(spec.publicId(), ObjectUtils.asMap(
                "type", "upload",
                "resource_type", spec.resourceType(),
                "image_metadata", true,
                "media_metadata", true)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castResource(Object resource) {
        if (resource instanceof Map<?, ?> values) {
            return (Map<String, Object>) values;
        }
        throw new IllegalArgumentException("MEDIA_UNVERIFIED");
    }

    private static Double firstDuration(Map<?, ?> resource) {
        Double direct = positiveDuration(resource.get("duration"));
        return direct != null ? direct : firstEagerDuration(resource.get("eager"));
    }

    private static Double firstEagerDuration(Object eager) {
        if (!(eager instanceof Iterable<?> variants)) {
            return null;
        }
        for (Object variant : variants) {
            Double duration = variantDuration(variant);
            if (duration != null) {
                return duration;
            }
        }
        return null;
    }

    private static Double variantDuration(Object variant) {
        if (!(variant instanceof Map<?, ?> values)) {
            return null;
        }
        return positiveDuration(values.get("duration"));
    }

    private static Double positiveDuration(Object value) {
        Double duration = doubleValue(value);
        return duration != null && duration > 0.0 ? duration : null;
    }

    private static void rejectOversizedEager(Object eager) {
        if (!(eager instanceof Iterable<?> variants)) {
            return;
        }
        for (Object variant : variants) {
            if (isOversizedReadyVariant(variant)) {
                throw new IllegalArgumentException("MEDIA_TOO_LARGE");
            }
        }
    }

    private static boolean isOversizedReadyVariant(Object variant) {
        if (!(variant instanceof Map<?, ?> values)) {
            return false;
        }
        String status = stringValue(values.get("status")).toLowerCase(Locale.ROOT);
        if ("pending".equals(status) || "processing".equals(status)) {
            return false;
        }
        return longValue(values.get("bytes")) > CloudinaryMedia.MAX_WHATSAPP_VIDEO_BYTES;
    }

    private static String stringValue(Object value) {
        return value == null ? "" : value.toString();
    }

    private static long longValue(Object value) {
        Double parsed = doubleValue(value);
        return parsed == null ? 0L : parsed.longValue();
    }

    private static Double doubleValue(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Integer integerValue(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    static byte[] validateProductImage(MultipartFile file) {
        ImageBuffer buffer = readBoundedImageFile(file);
        if (isPng(buffer) || isJpeg(buffer)) {
            validateRasterDimensionsWithImageIo(buffer);
            return buffer.bytes();
        }
        if (isWebp(buffer)) {
            validateWebpDimensions(buffer);
            return buffer.bytes();
        }
        throw new IllegalArgumentException("Unsupported image format. Only PNG, JPEG, and WebP images are allowed.");
    }

    private static ImageBuffer readBoundedImageFile(MultipartFile file) {
        requireSizedMultipartFile(file);
        byte[] bytes = readRawMultipartBytes(file);
        if (bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("Image file size is invalid.");
        }
        return new ImageBuffer(bytes);
    }

    private static void requireSizedMultipartFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Image file must not be empty.");
        }
        if (file.getSize() > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("Image file exceeds maximum allowed size of 10 MB.");
        }
    }

    private static byte[] readRawMultipartBytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read uploaded image file.");
        }
    }

    private static boolean isPng(ImageBuffer buffer) {
        byte[] bytes = buffer.bytes();
        return bytes.length >= PNG_SIGNATURE.length
                && Arrays.equals(Arrays.copyOf(bytes, PNG_SIGNATURE.length), PNG_SIGNATURE);
    }

    private static boolean isJpeg(ImageBuffer buffer) {
        byte[] bytes = buffer.bytes();
        if (bytes.length < 3) {
            return false;
        }
        return (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF;
    }

    private static boolean isWebp(ImageBuffer buffer) {
        byte[] bytes = buffer.bytes();
        if (bytes.length < 30) {
            return false;
        }
        String riff = new String(bytes, 0, 4, StandardCharsets.US_ASCII);
        String webp = new String(bytes, 8, 4, StandardCharsets.US_ASCII);
        return "RIFF".equals(riff) && "WEBP".equals(webp);
    }

    private static void validateRasterDimensionsWithImageIo(ImageBuffer buffer) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(buffer.bytes()))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IllegalArgumentException("Invalid or corrupted image file.");
            }
            ImageReader reader = readers.next();
            try {
                verifyImageReaderFrame(reader, input);
            } finally {
                reader.dispose();
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid or corrupted image file.");
        }
    }

    private static void verifyImageReaderFrame(ImageReader reader, MemoryCacheImageInputStream input) throws IOException {
        reader.setInput(input, true, true);
        Dimensions dims = new Dimensions(reader.getWidth(0), reader.getHeight(0));
        if (!dims.withinLimits()) {
            throw new IllegalArgumentException("Image dimensions exceed allowed limits.");
        }
        if (reader.read(0) == null) {
            throw new IllegalArgumentException("Invalid or corrupted image payload.");
        }
    }

    private static void validateWebpDimensions(ImageBuffer buffer) {
        byte[] bytes = buffer.bytes();
        String chunk = new String(bytes, 12, 4, StandardCharsets.US_ASCII);
        Dimensions dims = switch (chunk) {
            case "VP8 " -> parseVp8Dimensions(buffer);
            case "VP8L" -> parseVp8LosslessDimensions(buffer);
            case "VP8X" -> parseVp8ExtendedDimensions(buffer);
            default -> throw new IllegalArgumentException("Unsupported WebP chunk layout.");
        };
        if (!dims.withinLimits()) {
            throw new IllegalArgumentException("Image dimensions exceed allowed limits.");
        }
    }

    private static Dimensions parseVp8Dimensions(ImageBuffer buffer) {
        byte[] bytes = buffer.bytes();
        boolean validSync = (bytes[23] & 0xFF) == 0x9D && (bytes[24] & 0xFF) == 0x01;
        if (!validSync || (bytes[25] & 0xFF) != 0x2A) {
            throw new IllegalArgumentException("Invalid WebP VP8 frame header.");
        }
        int width = ((bytes[26] & 0xFF) | ((bytes[27] & 0xFF) << 8)) & 0x3FFF;
        int height = ((bytes[28] & 0xFF) | ((bytes[29] & 0xFF) << 8)) & 0x3FFF;
        return new Dimensions(width, height);
    }

    private static Dimensions parseVp8LosslessDimensions(ImageBuffer buffer) {
        byte[] bytes = buffer.bytes();
        if ((bytes[20] & 0xFF) != 0x2F) {
            throw new IllegalArgumentException("Invalid WebP VP8L header.");
        }
        int bits = (bytes[21] & 0xFF)
                | ((bytes[22] & 0xFF) << 8)
                | ((bytes[23] & 0xFF) << 16)
                | ((bytes[24] & 0xFF) << 24);
        return new Dimensions((bits & 0x3FFF) + 1, ((bits >>> 14) & 0x3FFF) + 1);
    }

    private static Dimensions parseVp8ExtendedDimensions(ImageBuffer buffer) {
        byte[] bytes = buffer.bytes();
        int width = ((bytes[24] & 0xFF) | ((bytes[25] & 0xFF) << 8) | ((bytes[26] & 0xFF) << 16)) + 1;
        int height = ((bytes[27] & 0xFF) | ((bytes[28] & 0xFF) << 8) | ((bytes[29] & 0xFF) << 16)) + 1;
        return new Dimensions(width, height);
    }

    public static String extractOwnedPublicId(UUID sellerId, String imageUrl) {
        try {
            URI uri = URI.create(imageUrl.trim());
            if (!isCloudinaryHttpsUri(uri)) {
                return null;
            }
            return extractSellerAssetPath(sellerId, uri);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static boolean isCloudinaryHttpsUri(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && "res.cloudinary.com".equalsIgnoreCase(uri.getHost());
    }

    private static String extractSellerAssetPath(UUID sellerId, URI uri) {
        String path = uri.getPath();
        String marker = "smarttijara/products/" + sellerId + "/";
        int idx = path != null ? path.indexOf(marker) : -1;
        if (idx < 0) {
            return null;
        }
        String candidate = path.substring(idx);
        int dot = candidate.lastIndexOf('.');
        if (dot > marker.length()) {
            candidate = candidate.substring(0, dot);
        }
        return candidate.matches("smarttijara/products/[0-9a-fA-F-]+/[A-Za-z0-9_-]+") ? candidate : null;
    }
}
