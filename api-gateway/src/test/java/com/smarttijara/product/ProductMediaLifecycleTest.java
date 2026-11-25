package com.smarttijara.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloudinary.Api;
import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.cloudinary.api.ApiResponse;
import com.cloudinary.api.RateLimit;
import com.cloudinary.utils.ObjectUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.security.AuthenticatedSeller;
import com.smarttijara.storage.CloudinaryMedia;
import com.smarttijara.storage.CloudinaryStorageServiceImpl;
import com.smarttijara.storage.ImageStorageService;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

class ProductMediaLifecycleTest {

    @Test
    void replaceVerifiesNewVideoWithSingleExplicitCallAndZeroAdminApiCalls() throws Exception {
        Cloudinary cloudinary = spy(new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "demo", "api_key", "1234567890", "api_secret", "synthetic-secret")));
        Api api = mock(Api.class);
        Uploader uploader = mock(Uploader.class);
        doReturn(api).when(cloudinary).api();
        doReturn(uploader).when(cloudinary).uploader();

        UUID sellerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        String publicId = "smarttijara/products/" + sellerId + "/clipabcdef";
        when(uploader.explicit(eq(publicId), any())).thenReturn(Map.of(
                "format", "mp4",
                "bytes", 1_800_000,
                "duration", "4",
                "width", 640,
                "height", 360,
                "secure_url", "https://res.cloudinary.com/demo/video.mp4"));

        ProductMediaRepository media = mock(ProductMediaRepository.class);
        ProductMediaStagingRepository staging = mock(ProductMediaStagingRepository.class);
        when(staging.findOwnedUnexpiredBatch(sellerId, List.of(publicId))).thenReturn(Map.of(publicId, "video"));
        when(media.findBySellerIdAndProductId(sellerId, productId)).thenReturn(List.of());
        ProductMediaService service = new ProductMediaService(
                media, staging, mock(ProductMediaDeletionService.class), new CloudinaryStorageServiceImpl(cloudinary));

        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        service.replace(sellerId, product, List.of(new ProductDTOs.ProductMediaInput(publicId, "video", 0, false)));

        ArgumentCaptor<ProductMedia> saved = ArgumentCaptor.forClass(ProductMedia.class);
        verify(media).saveAll(argThat(iterable -> {
            List<ProductMedia> list = new ArrayList<>();
            iterable.forEach(list::add);
            if (list.size() == 1) {
                assertThat(list.get(0).getDurationSeconds()).isEqualTo(4.0);
                return true;
            }
            return false;
        }));
        verify(api, never()).resource(any(), any());
        verify(uploader).explicit(eq(publicId), argThat(options ->
                "upload".equals(options.get("type")) && requestsVideoMetadata(options)));
        verify(staging).deleteBatch(List.of(publicId));
    }

    @Test
    void inspectsUnsignedLegacyImagesConcurrently() {
        ImageStorageService storage = mock(ImageStorageService.class);
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxInFlight = new AtomicInteger();
        when(storage.verifyUploadedAsset(any(), any(), eq("image"))).thenAnswer(invocation -> {
            int current = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(current, Math::max);
            try {
                Thread.sleep(50);
            } finally {
                inFlight.decrementAndGet();
            }
            String id = invocation.getArgument(1);
            return new CloudinaryMedia.InspectedAsset(id, "image", "jpg", "https://cdn/" + id,
                    "https://cdn/" + id, "https://cdn/" + id, 1000L, null, 800, 600, "image/jpeg");
        });
        UUID sellerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        String first = "smarttijara/products/" + sellerId + "/imageone1";
        String second = "smarttijara/products/" + sellerId + "/imagetwo2";
        ProductMediaRepository media = mock(ProductMediaRepository.class);
        ProductMediaStagingRepository staging = mock(ProductMediaStagingRepository.class);
        when(staging.findOwnedUnexpiredBatch(sellerId, List.of(first, second)))
                .thenReturn(Map.of(first, "image", second, "image"));
        when(media.findBySellerIdAndProductId(sellerId, productId)).thenReturn(List.of());
        ProductMediaService service = new ProductMediaService(media, staging, mock(ProductMediaDeletionService.class), storage);
        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);

        service.replace(sellerId, product, List.of(
                new ProductDTOs.ProductMediaInput(first, "image", 0, true),
                new ProductDTOs.ProductMediaInput(second, "image", 1, false)));

        assertThat(maxInFlight.get()).isEqualTo(2);
        verify(storage, org.mockito.Mockito.times(2)).verifyUploadedAsset(eq(sellerId), any(), eq("image"));
    }

    @Test
    void acceptsSignedImagesAndUnchangedOwnedMediaWithZeroCloudinaryNetworkCalls() throws Exception {
        Cloudinary raw = new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "demo", "api_key", "1234567890", "api_secret", "synthetic-secret"));
        Cloudinary cloudinary = spy(raw);
        Api api = mock(Api.class);
        Uploader uploader = mock(Uploader.class);
        doReturn(api).when(cloudinary).api();
        doReturn(uploader).when(cloudinary).uploader();

        UUID sellerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        String existingVideoId = "smarttijara/products/" + sellerId + "/existingvid1";
        String newImageId = "smarttijara/products/" + sellerId + "/freshimage1";
        long version = 1732000456L;
        String sig = raw.apiSignRequest(Map.of("public_id", newImageId, "version", String.valueOf(version)), "synthetic-secret");

        ProductMedia existingVideo = new ProductMedia();
        existingVideo.setId(UUID.randomUUID());
        existingVideo.setProductId(productId);
        existingVideo.setSellerId(sellerId);
        existingVideo.setMediaType("video");
        existingVideo.setResourceType("video");
        existingVideo.setPublicId(existingVideoId);
        existingVideo.setUrl("https://res.cloudinary.com/demo/video/upload/" + existingVideoId + ".mp4");
        existingVideo.setDeliveryUrl("https://res.cloudinary.com/demo/video/upload/f_mp4,vc_h264,ac_aac,c_limit,w_1280,h_1280,br_2m/" + existingVideoId + ".mp4");
        existingVideo.setThumbnailUrl("https://res.cloudinary.com/demo/video/upload/so_0,f_jpg,w_640/" + existingVideoId + ".jpg");
        existingVideo.setMimeType("video/mp4");
        existingVideo.setFormat("mp4");
        existingVideo.setBytes(2_500_000L);
        existingVideo.setDurationSeconds(12.5);
        existingVideo.setWidth(1280);
        existingVideo.setHeight(720);

        ProductMediaRepository media = mock(ProductMediaRepository.class);
        ProductMediaStagingRepository staging = mock(ProductMediaStagingRepository.class);
        when(media.findBySellerIdAndProductId(sellerId, productId)).thenReturn(List.of(existingVideo));
        when(staging.findOwnedUnexpiredBatch(sellerId, List.of(newImageId))).thenReturn(Map.of(newImageId, "image"));

        ProductMediaService service = new ProductMediaService(
                media, staging, mock(ProductMediaDeletionService.class), new CloudinaryStorageServiceImpl(cloudinary));

        List<ProductMediaService.PreparedMedia> prepared = service.inspectAll(sellerId, productId, List.of(
                new ProductDTOs.ProductMediaInput(newImageId, "image", 0, true, version, sig, "webp", 85_000L, 1080, 1080),
                new ProductDTOs.ProductMediaInput(existingVideoId, "video", 0, false)));

        assertThat(prepared).hasSize(2);
        assertThat(prepared.get(0).staged()).isTrue();
        assertThat(prepared.get(0).asset().deliveryUrl())
                .isEqualTo("https://res.cloudinary.com/demo/image/upload/f_jpg,q_auto:good,w_1080,c_limit/" + newImageId + ".jpg");
        assertThat(prepared.get(1).staged()).isFalse();
        assertThat(prepared.get(1).asset().durationSeconds()).isEqualTo(12.5);
        verify(api, never()).resource(any(), any());
        verify(uploader, never()).explicit(any(), any());
    }

    @Test
    void rejectsForgedImageSignatureWithForbiddenAndEnqueuesCleanup() {
        Cloudinary raw = new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "demo", "api_key", "1234567890", "api_secret", "synthetic-secret"));
        UUID sellerId = UUID.randomUUID();
        String newImageId = "smarttijara/products/" + sellerId + "/freshimage1";

        ProductMediaRepository media = mock(ProductMediaRepository.class);
        ProductMediaStagingRepository staging = mock(ProductMediaStagingRepository.class);
        ProductMediaDeletionService deletions = mock(ProductMediaDeletionService.class);
        when(staging.findOwnedUnexpiredBatch(sellerId, List.of(newImageId))).thenReturn(Map.of(newImageId, "image"));

        ProductMediaService service = new ProductMediaService(
                media, staging, deletions, new CloudinaryStorageServiceImpl(raw));

        assertThatThrownBy(() -> service.inspectAll(sellerId, null, List.of(
                new ProductDTOs.ProductMediaInput(newImageId, "image", 0, true, 1732000456L, "forged", "jpg", 10_000L, 800, 600))))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        verify(deletions).enqueue(sellerId, newImageId, "image");
    }

    @Test
    void signBatchIssuesBatchSignaturesAndEnforcesMediaLimits() {
        Cloudinary raw = new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "demo", "api_key", "1234567890", "api_secret", "synthetic-secret"));
        UUID sellerId = UUID.randomUUID();
        ProductMediaRepository media = mock(ProductMediaRepository.class);
        ProductMediaStagingRepository staging = mock(ProductMediaStagingRepository.class);
        ProductMediaService service = new ProductMediaService(
                media, staging, mock(ProductMediaDeletionService.class), new CloudinaryStorageServiceImpl(raw));

        List<CloudinaryMedia.SignedUpload> uploads = service.signBatch(sellerId, List.of("image", "image", "image", "video"));
        assertThat(uploads).hasSize(4);
        assertThat(uploads.stream().filter(u -> "image".equals(u.resourceType())).count()).isEqualTo(3);
        assertThat(uploads.stream().filter(u -> "video".equals(u.resourceType())).count()).isEqualTo(1);
        verify(staging).insertBatch(sellerId, uploads);

        ProductController controller = new ProductController(
                mock(ProductService.class), service, mock(ImageStorageService.class));
        ProductDTOs.BatchMediaUploadSignatureResponse batchResponse = controller.signMediaUploads(
                new AuthenticatedSeller(sellerId, "seller@example.test", Set.of("ROLE_SELLER")),
                new ProductDTOs.BatchMediaUploadSignatureRequest(List.of(
                        new ProductDTOs.MediaUploadSignatureRequest("image"),
                        new ProductDTOs.MediaUploadSignatureRequest("video"))));
        assertThat(batchResponse.signatures()).hasSize(2);

        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        assertThat(validator.validate(new ProductDTOs.BatchMediaUploadSignatureRequest(List.of()))).isNotEmpty();
        assertThat(validator.validate(new ProductDTOs.BatchMediaUploadSignatureRequest(List.of(
                new ProductDTOs.MediaUploadSignatureRequest("image"),
                new ProductDTOs.MediaUploadSignatureRequest("image"),
                new ProductDTOs.MediaUploadSignatureRequest("image"),
                new ProductDTOs.MediaUploadSignatureRequest("image"),
                new ProductDTOs.MediaUploadSignatureRequest("video"))))).isNotEmpty();
        assertThat(validator.validate(new ProductDTOs.BatchMediaUploadSignatureRequest(List.of(
                new ProductDTOs.MediaUploadSignatureRequest("audio"))))).isNotEmpty();

        assertThatThrownBy(() -> service.signBatch(sellerId, List.of("image", "image", "image", "image")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.signBatch(sellerId, List.of("video", "video")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void deserializesProductMediaInputBothWithAndWithoutSignatureFields() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ProductDTOs.ProductMediaInput legacy = mapper.readValue(
                "{\"publicId\":\"smarttijara/products/a/b\",\"resourceType\":\"image\",\"position\":0,\"isCover\":true}",
                ProductDTOs.ProductMediaInput.class);
        assertThat(legacy.publicId()).isEqualTo("smarttijara/products/a/b");
        assertThat(legacy.version()).isNull();
        assertThat(legacy.cloudinarySignature()).isNull();

        ProductDTOs.ProductMediaInput signed = mapper.readValue(
                "{\"publicId\":\"smarttijara/products/a/b\",\"resourceType\":\"image\",\"position\":0,\"isCover\":true,"
                        + "\"version\":1732000123,\"cloudinarySignature\":\"abc123\",\"format\":\"webp\",\"bytes\":54321,\"width\":1080,\"height\":720}",
                ProductDTOs.ProductMediaInput.class);
        assertThat(signed.version()).isEqualTo(1732000123L);
        assertThat(signed.cloudinarySignature()).isEqualTo("abc123");
        assertThat(signed.format()).isEqualTo("webp");
        assertThat(signed.bytes()).isEqualTo(54321L);
        assertThat(signed.width()).isEqualTo(1080);
        assertThat(signed.height()).isEqualTo(720);
    }

    @Test
    void createProductInspectsMediaBeforeTheDatabaseTransaction() {
        List<String> order = new ArrayList<>();
        ProductMediaService media = mock(ProductMediaService.class);
        when(media.inspectAll(any(), isNull(), any())).thenAnswer(invocation -> {
            order.add("inspect");
            return List.of();
        });
        ProductRepository products = mock(ProductRepository.class);
        when(products.saveAndFlush(any(Product.class))).thenAnswer(invocation -> {
            order.add("save");
            Product product = invocation.getArgument(0);
            if (product.getId() == null) {
                product.setId(UUID.randomUUID());
            }
            return product;
        });
        ProductService service = productService(products, media, new SyncTransactionManager());
        UUID sellerId = UUID.randomUUID();

        service.createProduct(sellerId, new ProductDTOs.CreateProductRequest(
                "Scarf", "Soft", new BigDecimal("10.00"), "Fashion", 1,
                List.of(new ProductDTOs.ProductMediaInput("smarttijara/products/" + sellerId + "/imageone1", "image", 0, true))),
                null);

        assertThat(order).startsWith("inspect", "save");
    }

    @Test
    void createProductDoesNotWriteWhenInspectionFails() {
        ProductMediaService media = mock(ProductMediaService.class);
        when(media.inspectAll(any(), isNull(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "MEDIA_DURATION_INVALID"));
        ProductRepository products = mock(ProductRepository.class);
        ProductService service = productService(products, media, new SyncTransactionManager());
        UUID sellerId = UUID.randomUUID();

        assertThatThrownBy(() -> service.createProduct(sellerId, new ProductDTOs.CreateProductRequest(
                "Scarf", "Soft", new BigDecimal("10.00"), "Fashion", 1,
                List.of(new ProductDTOs.ProductMediaInput("smarttijara/products/" + sellerId + "/imageone1", "image", 0, true))),
                null)).isInstanceOf(ResponseStatusException.class);
        verify(products, never()).saveAndFlush(any());
    }

    @Test
    void replaceDiffsRemovedKeptAndNewMediaWithoutDeletingKeptRows() {
        UUID sellerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        String img1Id = "smarttijara/products/" + sellerId + "/keptimg1";
        String img2Id = "smarttijara/products/" + sellerId + "/removedimg2";
        String img3Id = "smarttijara/products/" + sellerId + "/addedimg3";
        String vidId = "smarttijara/products/" + sellerId + "/keptvid1";

        ProductMedia rowImg1 = storedCover(sellerId, productId, img1Id, 0);
        ProductMedia rowImg2 = storedImage(sellerId, productId, img2Id, 1);
        ProductMedia rowVid = storedVideo(sellerId, productId, vidId, 10.0);

        ProductMediaRepository media = mock(ProductMediaRepository.class);
        when(media.findBySellerIdAndProductId(sellerId, productId)).thenReturn(List.of(rowImg1, rowImg2, rowVid));
        ProductMediaStagingRepository staging = mock(ProductMediaStagingRepository.class);
        ProductMediaDeletionService deletions = mock(ProductMediaDeletionService.class);
        ProductMediaService service = new ProductMediaService(media, staging, deletions, mock(ImageStorageService.class));

        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);

        List<ProductMediaService.PreparedMedia> unchangedPrepared = List.of(
                new ProductMediaService.PreparedMedia(new ProductDTOs.ProductMediaInput(img1Id, "image", 0, true), toAsset(rowImg1), false),
                new ProductMediaService.PreparedMedia(new ProductDTOs.ProductMediaInput(img2Id, "image", 1, false), toAsset(rowImg2), false),
                new ProductMediaService.PreparedMedia(new ProductDTOs.ProductMediaInput(vidId, "video", 0, false), toAsset(rowVid), false));
        List<ProductMedia> persistedUnchanged = service.persist(sellerId, product, unchangedPrepared);
        assertThat(persistedUnchanged).hasSize(3);
        verify(media, never()).deleteAllInBatch(any());
        verify(media, never()).deleteAll(any());
        verify(media, never()).saveAll(any());
        verify(media, never()).save(any());

        String img3Delivery = "https://res.cloudinary.com/demo/image/upload/f_jpg,q_auto:good,w_1080,c_limit/" + img3Id + ".jpg";
        CloudinaryMedia.InspectedAsset img3Asset = new CloudinaryMedia.InspectedAsset(
                img3Id, "image", "webp", "https://res.cloudinary.com/demo/image/upload/v1/" + img3Id + ".webp",
                img3Delivery, img3Delivery, 50_000L, null, 1080, 1080, "image/jpeg");
        List<ProductMediaService.PreparedMedia> diffPrepared = List.of(
                new ProductMediaService.PreparedMedia(new ProductDTOs.ProductMediaInput(img1Id, "image", 0, false), toAsset(rowImg1), false),
                new ProductMediaService.PreparedMedia(new ProductDTOs.ProductMediaInput(img3Id, "image", 1, true), img3Asset, true),
                new ProductMediaService.PreparedMedia(new ProductDTOs.ProductMediaInput(vidId, "video", 0, false), toAsset(rowVid), false));
        List<ProductMedia> persistedDiff = service.persist(sellerId, product, diffPrepared);

        assertThat(rowImg1.isCover()).isFalse();
        assertThat(product.getCoverImageUrl()).isEqualTo(img3Delivery);
        assertThat(persistedDiff).hasSize(3);
        verify(media).deleteAllInBatch(argThat(rows -> {
            List<ProductMedia> list = new ArrayList<>();
            rows.forEach(list::add);
            return list.size() == 1 && list.get(0) == rowImg2;
        }));
        verify(media).saveAll(argThat(rows -> {
            List<ProductMedia> list = new ArrayList<>();
            rows.forEach(list::add);
            return list.size() == 1 && img3Id.equals(list.get(0).getPublicId()) && list.get(0).isCover();
        }));
        verify(staging).deleteBatch(List.of(img3Id));
    }

    @Test
    void createAndUpdateWithMediaPersistInOneProductSaveAndSkipForProductQuery() {
        UUID sellerId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        String imgId = "smarttijara/products/" + sellerId + "/cover1";
        String coverDelivery = "https://res.cloudinary.com/demo/image/upload/f_jpg,q_auto:good,w_1080,c_limit/" + imgId + ".jpg";
        CloudinaryMedia.InspectedAsset asset = new CloudinaryMedia.InspectedAsset(
                imgId, "image", "jpg", coverDelivery, coverDelivery, coverDelivery, 42_000L, null, 1080, 1080, "image/jpeg");
        ProductDTOs.ProductMediaInput input = new ProductDTOs.ProductMediaInput(imgId, "image", 0, true);
        ProductMediaService.PreparedMedia preparedItem = new ProductMediaService.PreparedMedia(input, asset, true);
        ProductMedia persistedRow = storedCover(sellerId, productId, imgId, 0);

        ProductMediaService media = mock(ProductMediaService.class);
        when(media.inspectAll(eq(sellerId), isNull(), any())).thenReturn(List.of(preparedItem));
        when(media.inspectAll(eq(sellerId), eq(productId), any())).thenReturn(List.of(preparedItem));
        when(media.persist(eq(sellerId), any(Product.class), any())).thenReturn(List.of(persistedRow));

        ProductRepository products = mock(ProductRepository.class);
        when(products.saveAndFlush(any(Product.class))).thenAnswer(invocation -> {
            Product p = invocation.getArgument(0);
            if (p.getId() == null) {
                p.setId(productId);
            }
            assertThat(p.getCoverImageUrl()).isEqualTo(coverDelivery);
            return p;
        });
        ProductService service = productService(products, media, new SyncTransactionManager());

        ProductDTOs.ProductResponse created = service.createProduct(sellerId, new ProductDTOs.CreateProductRequest(
                "Scarf", "Soft", new BigDecimal("10.00"), "Fashion", 1, List.of(input)), null);

        verify(products, org.mockito.Mockito.times(1)).saveAndFlush(any(Product.class));
        verify(media, never()).forProduct(any(), any());
        assertThat(created.coverImageUrl()).isEqualTo(coverDelivery);
        assertThat(created.images()).hasSize(1);

        Product existingProduct = new Product();
        existingProduct.setId(productId);
        existingProduct.setSellerId(sellerId);
        when(products.findBySellerIdAndId(sellerId, productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(media.forProduct(sellerId, productId)).thenReturn(List.of(persistedRow));

        ProductDTOs.ProductResponse updatedWithMedia = service.updateProduct(sellerId, productId, new ProductDTOs.UpdateProductRequest(
                "Scarf", "Soft", new BigDecimal("12.00"), "Fashion", 2, List.of(input)), null);
        verify(media, never()).forProduct(any(), any());
        assertThat(updatedWithMedia.images()).hasSize(1);

        ProductDTOs.ProductResponse updatedMetadataOnly = service.updateProduct(sellerId, productId, new ProductDTOs.UpdateProductRequest(
                "Scarf", "Soft", new BigDecimal("12.00"), "Fashion", 3, null), null);
        verify(media, org.mockito.Mockito.times(1)).forProduct(sellerId, productId);
        assertThat(updatedMetadataOnly.images()).hasSize(1);
    }

    @Test
    void catalogCoversQueriesBatchRepositoryOnceAndPreservesOrder() {
        UUID sellerId = UUID.randomUUID();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        ProductMedia cover1 = storedCover(sellerId, p1, "smarttijara/products/" + sellerId + "/c1", 0);
        ProductMedia nonCover2 = storedImage(sellerId, p2, "smarttijara/products/" + sellerId + "/nc2", 1);
        ProductMedia cover3 = storedCover(sellerId, p3, "smarttijara/products/" + sellerId + "/c3", 0);

        ProductMediaRepository repo = mock(ProductMediaRepository.class);
        when(repo.findBySellerIdAndProductIdIn(eq(sellerId), any())).thenReturn(List.of(cover3, nonCover2, cover1));

        ProductMediaCatalog catalog = new ProductMediaCatalog(repo);
        List<OutboundProductMedia> resolved = catalog.resolve(sellerId, "COVER", null, List.of(p1, p2, p3));

        verify(repo, org.mockito.Mockito.times(1)).findBySellerIdAndProductIdIn(eq(sellerId), any());
        verify(repo, never()).findBySellerIdAndProductId(any(), any());
        assertThat(resolved).extracting(OutboundProductMedia::productId).containsExactly(p1, p3);
        assertThat(resolved).extracting(OutboundProductMedia::position).containsExactly(0, 1);
    }

    private record StoredMediaSpec(
            UUID sellerId,
            UUID productId,
            String type,
            String publicId,
            int position,
            boolean cover,
            Double duration) {}

    private static ProductMedia storedCover(UUID sellerId, UUID productId, String publicId, int position) {
        return storedMedia(new StoredMediaSpec(sellerId, productId, "image", publicId, position, true, null));
    }

    private static ProductMedia storedImage(UUID sellerId, UUID productId, String publicId, int position) {
        return storedMedia(new StoredMediaSpec(sellerId, productId, "image", publicId, position, false, null));
    }

    private static ProductMedia storedVideo(UUID sellerId, UUID productId, String publicId, Double duration) {
        return storedMedia(new StoredMediaSpec(sellerId, productId, "video", publicId, 0, false, duration));
    }

    private static ProductMedia storedMedia(StoredMediaSpec spec) {
        String type = spec.type();
        ProductMedia row = new ProductMedia();
        row.setId(UUID.randomUUID());
        row.setSellerId(spec.sellerId());
        row.setProductId(spec.productId());
        row.setMediaType(type);
        row.setResourceType(type);
        row.setPublicId(spec.publicId());
        String ext = "video".equals(type) ? ".mp4" : ".jpg";
        String url = "https://res.cloudinary.com/demo/" + type + "/upload/" + spec.publicId() + ext;
        row.setUrl(url);
        row.setDeliveryUrl(url);
        row.setThumbnailUrl(url);
        row.setMimeType("video".equals(type) ? "video/mp4" : "image/jpeg");
        row.setFormat("video".equals(type) ? "mp4" : "jpg");
        row.setBytes(12_000L);
        row.setDurationSeconds(spec.duration());
        row.setPosition(spec.position());
        row.setCover(spec.cover());
        return row;
    }

    private static CloudinaryMedia.InspectedAsset toAsset(ProductMedia row) {
        return new CloudinaryMedia.InspectedAsset(
                row.getPublicId(), row.getResourceType(), row.getFormat(), row.getUrl(),
                row.getDeliveryUrl(), row.getThumbnailUrl(), row.getBytes(), row.getDurationSeconds(),
                row.getWidth(), row.getHeight(), row.getMimeType());
    }

    private static ProductService productService(ProductRepository products, ProductMediaService media, PlatformTransactionManager transactions) {
        return new ProductService(products, event -> { }, mock(ImageStorageService.class), mock(RedisStreamProducer.class),
                mock(ProductCsvImportAnalyzer.class), mock(ProductImportReceiptRepository.class), media, transactions);
    }

    private static boolean requestsVideoMetadata(Map<?, ?> options) {
        return "video".equals(options.get("resource_type"))
                && Boolean.TRUE.equals(options.get("image_metadata"))
                && Boolean.TRUE.equals(options.get("media_metadata"));
    }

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

    private static final class SyncTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
