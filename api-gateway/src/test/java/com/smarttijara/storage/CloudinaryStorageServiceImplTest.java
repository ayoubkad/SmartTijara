package com.smarttijara.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class CloudinaryStorageServiceImplTest {

    @Test
    void validPngUploadsWithImageResourceTypeAllowedFormatsAndSellerFolder() throws Exception {
        Cloudinary cloudinary = mock(Cloudinary.class);
        Uploader uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        when(uploader.upload(any(byte[].class), any())).thenReturn(Map.of("secure_url", "https://res.cloudinary.com/demo/image/upload/v1/smarttijara/products/test.png"));

        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        MockMultipartFile file = new MockMultipartFile("image", "item.png", "image/png", baos.toByteArray());

        CloudinaryStorageServiceImpl service = new CloudinaryStorageServiceImpl(cloudinary);
        UUID sellerId = UUID.randomUUID();
        String url = service.uploadImage(sellerId, file);

        assertThat(url).startsWith("https://res.cloudinary.com/");
        verify(uploader).upload(any(byte[].class), org.mockito.ArgumentMatchers.argThat(options ->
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
                new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01})) {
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
        String sellerAUrl = "https://res.cloudinary.com/demo/image/upload/v1700000000/smarttijara/products/" + sellerA + "/shoe_01.jpg";

        service.deleteImageByUrl(sellerB, sellerAUrl);
        verify(uploader, never()).destroy(any(), any());

        service.deleteImageByUrl(sellerA, sellerAUrl);
        verify(uploader).destroy(eq("smarttijara/products/" + sellerA + "/shoe_01"),
                eq(Map.of("resource_type", "image", "invalidate", true)));
    }
}
