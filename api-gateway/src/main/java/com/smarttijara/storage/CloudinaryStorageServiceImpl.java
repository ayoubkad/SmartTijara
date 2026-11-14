package com.smarttijara.storage;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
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

    private final Cloudinary cloudinary;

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
                    "folder", folder
            ));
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

    static byte[] validateProductImage(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Image file must not be empty.");
        }
        if (file.getSize() > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("Image file exceeds maximum allowed size of 10 MB.");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read uploaded image file.");
        }
        if (bytes.length == 0 || bytes.length > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("Image file size is invalid.");
        }

        if (isPng(bytes) || isJpeg(bytes)) {
            validateRasterDimensionsWithImageIo(bytes);
            return bytes;
        }
        if (isWebp(bytes)) {
            validateWebpDimensions(bytes);
            return bytes;
        }
        throw new IllegalArgumentException("Unsupported image format. Only PNG, JPEG, and WebP images are allowed.");
    }

    private static boolean isPng(byte[] bytes) {
        return bytes.length >= PNG_SIGNATURE.length
                && Arrays.equals(Arrays.copyOf(bytes, PNG_SIGNATURE.length), PNG_SIGNATURE);
    }

    private static boolean isJpeg(byte[] bytes) {
        return bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF;
    }

    private static boolean isWebp(byte[] bytes) {
        return bytes.length >= 30
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
    }

    private static void validateRasterDimensionsWithImageIo(byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IllegalArgumentException("Invalid or corrupted image file.");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > MAX_IMAGE_PIXELS) {
                    throw new IllegalArgumentException("Image dimensions exceed allowed limits.");
                }
                if (reader.read(0) == null) {
                    throw new IllegalArgumentException("Invalid or corrupted image payload.");
                }
            } finally {
                reader.dispose();
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid or corrupted image file.");
        }
    }

    private static void validateWebpDimensions(byte[] bytes) {
        String chunk = new String(bytes, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        int width;
        int height;
        if ("VP8 ".equals(chunk)) {
            if ((bytes[23] & 0xFF) != 0x9D || (bytes[24] & 0xFF) != 0x01 || (bytes[25] & 0xFF) != 0x2A) {
                throw new IllegalArgumentException("Invalid WebP VP8 frame header.");
            }
            width = ((bytes[26] & 0xFF) | ((bytes[27] & 0xFF) << 8)) & 0x3FFF;
            height = ((bytes[28] & 0xFF) | ((bytes[29] & 0xFF) << 8)) & 0x3FFF;
        } else if ("VP8L".equals(chunk)) {
            if ((bytes[20] & 0xFF) != 0x2F) {
                throw new IllegalArgumentException("Invalid WebP VP8L header.");
            }
            int bits = (bytes[21] & 0xFF)
                    | ((bytes[22] & 0xFF) << 8)
                    | ((bytes[23] & 0xFF) << 16)
                    | ((bytes[24] & 0xFF) << 24);
            width = (bits & 0x3FFF) + 1;
            height = ((bits >>> 14) & 0x3FFF) + 1;
        } else if ("VP8X".equals(chunk)) {
            width = ((bytes[24] & 0xFF) | ((bytes[25] & 0xFF) << 8) | ((bytes[26] & 0xFF) << 16)) + 1;
            height = ((bytes[27] & 0xFF) | ((bytes[28] & 0xFF) << 8) | ((bytes[29] & 0xFF) << 16)) + 1;
        } else {
            throw new IllegalArgumentException("Unsupported WebP chunk layout.");
        }
        if (width < 1 || height < 1 || (long) width * height > MAX_IMAGE_PIXELS) {
            throw new IllegalArgumentException("Image dimensions exceed allowed limits.");
        }
    }

    static String extractOwnedPublicId(UUID sellerId, String imageUrl) {
        try {
            URI uri = URI.create(imageUrl.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !"res.cloudinary.com".equalsIgnoreCase(uri.getHost())) {
                return null;
            }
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
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
