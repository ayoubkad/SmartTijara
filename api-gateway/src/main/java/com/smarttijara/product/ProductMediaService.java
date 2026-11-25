package com.smarttijara.product;

import com.smarttijara.storage.CloudinaryMedia;
import com.smarttijara.storage.CloudinaryMedia.SignedImageVerificationCommand;
import com.smarttijara.storage.CloudinaryStorageServiceImpl;
import com.smarttijara.storage.ImageStorageService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class ProductMediaService {
    private static final ExecutorService MEDIA_INSPECTION = Executors.newVirtualThreadPerTaskExecutor();

    private final ProductMediaRepository media;
    private final ProductMediaStagingRepository staging;
    private final ProductMediaDeletionService deletions;
    private final ImageStorageService storage;

    private record InspectionLookup(
            UUID sellerId,
            Map<String, ProductMedia> existingByPublicId,
            Map<String, String> stagedTypes) {}

    @Transactional
    public CloudinaryMedia.SignedUpload sign(UUID sellerId, String mediaType) {
        CloudinaryMedia.SignedUpload signed = storage.signProductMediaUpload(sellerId, mediaType);
        staging.insert(sellerId, signed);
        return signed;
    }

    @Transactional
    public List<CloudinaryMedia.SignedUpload> signBatch(UUID sellerId, List<String> mediaTypes) {
        validateSignBatchTypes(mediaTypes);
        List<CloudinaryMedia.SignedUpload> uploads = mediaTypes.stream()
                .map(type -> storage.signProductMediaUpload(sellerId, type))
                .toList();
        staging.insertBatch(sellerId, uploads);
        return uploads;
    }

    private static void validateSignBatchTypes(List<String> mediaTypes) {
        requireSupportedBatchTypes(mediaTypes);
        long images = mediaTypes.stream().filter("image"::equals).count();
        long videos = mediaTypes.stream().filter("video"::equals).count();
        if (images > 3 || videos > 1) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_LIMIT");
        }
    }

    private static void requireSupportedBatchTypes(List<String> mediaTypes) {
        if (mediaTypes == null || mediaTypes.isEmpty()) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_LIMIT");
        }
        if (!mediaTypes.stream().allMatch(ProductMediaService::isSupportedMediaType)) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_TYPE_INVALID");
        }
    }

    private static boolean isSupportedMediaType(String type) {
        return "image".equals(type) || "video".equals(type);
    }

    @Transactional
    public void discardStaged(UUID sellerId, String publicId) {
        if (!CloudinaryStorageServiceImpl.ownedPublicId(sellerId, publicId)) {
            throw rejected(HttpStatus.FORBIDDEN, "MEDIA_FORBIDDEN");
        }
        String resourceType = staging.findOwnedUnexpiredBatch(sellerId, List.of(publicId)).get(publicId);
        if (resourceType == null) {
            throw rejected(HttpStatus.NOT_FOUND, "MEDIA_STAGING_NOT_FOUND");
        }
        staging.deleteOwned(sellerId, publicId);
        deletions.enqueue(sellerId, publicId, resourceType);
    }

    public void replace(UUID sellerId, Product product, List<ProductDTOs.ProductMediaInput> inputs) {
        persist(sellerId, product, inspectAll(sellerId, product.getId(), inputs));
    }

    public List<PreparedMedia> inspectAll(UUID sellerId, UUID productId, List<ProductDTOs.ProductMediaInput> inputs) {
        List<ProductDTOs.ProductMediaInput> requested = inputs == null ? List.of() : inputs;
        validateShape(requested);
        if (requested.isEmpty()) {
            return List.of();
        }
        requireAllPublicIdsOwned(sellerId, requested);
        InspectionLookup lookup = buildInspectionLookup(sellerId, productId, requested);
        List<PreparedMedia> resolved = new ArrayList<>(Collections.nCopies(requested.size(), null));
        List<Integer> externalIndices = classifyLocalAndExternalItems(requested, lookup, resolved);
        if (!externalIndices.isEmpty()) {
            inspectExternalConcurrently(sellerId, requested, externalIndices, resolved);
        }
        return List.copyOf(resolved);
    }

    private static void requireAllPublicIdsOwned(UUID sellerId, List<ProductDTOs.ProductMediaInput> requested) {
        for (ProductDTOs.ProductMediaInput input : requested) {
            if (!CloudinaryStorageServiceImpl.ownedPublicId(sellerId, input.publicId())) {
                throw rejected(HttpStatus.FORBIDDEN, "MEDIA_FORBIDDEN");
            }
        }
    }

    private InspectionLookup buildInspectionLookup(
            UUID sellerId, UUID productId, List<ProductDTOs.ProductMediaInput> requested) {
        Map<String, ProductMedia> existingByPublicId = productId == null
                ? Map.of()
                : media.findBySellerIdAndProductId(sellerId, productId).stream()
                        .filter(row -> row.getPublicId() != null)
                        .collect(Collectors.toMap(ProductMedia::getPublicId, row -> row, (left, right) -> left));
        List<String> nonExistingPublicIds = requested.stream()
                .map(ProductDTOs.ProductMediaInput::publicId)
                .filter(id -> !existingByPublicId.containsKey(id))
                .distinct()
                .toList();
        Map<String, String> stagedTypes = nonExistingPublicIds.isEmpty()
                ? Map.of()
                : staging.findOwnedUnexpiredBatch(sellerId, nonExistingPublicIds);
        return new InspectionLookup(sellerId, existingByPublicId, stagedTypes);
    }

    private List<Integer> classifyLocalAndExternalItems(
            List<ProductDTOs.ProductMediaInput> requested,
            InspectionLookup lookup,
            List<PreparedMedia> resolved) {
        List<Integer> externalIndices = new ArrayList<>();
        for (int index = 0; index < requested.size(); index++) {
            PreparedMedia immediate = resolveImmediateMedia(requested.get(index), lookup);
            if (immediate != null) {
                resolved.set(index, immediate);
            } else {
                externalIndices.add(index);
            }
        }
        return externalIndices;
    }

    private PreparedMedia resolveImmediateMedia(ProductDTOs.ProductMediaInput input, InspectionLookup lookup) {
        ProductMedia existingRow = lookup.existingByPublicId().get(input.publicId());
        if (existingRow != null) {
            CloudinaryMedia.InspectedAsset asset = toInspectedAsset(existingRow);
            if (!input.resourceType().equals(asset.resourceType())) {
                throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_TYPE_INVALID");
            }
            return new PreparedMedia(input, asset, false);
        }
        if (!input.resourceType().equals(lookup.stagedTypes().get(input.publicId()))) {
            throw rejected(HttpStatus.FORBIDDEN, "MEDIA_FORBIDDEN");
        }
        if ("image".equals(input.resourceType()) && hasSignedMetadata(input)) {
            return new PreparedMedia(input, inspectSignedImageOrReject(lookup.sellerId(), input), true);
        }
        return null;
    }

    private void inspectExternalConcurrently(
            UUID sellerId,
            List<ProductDTOs.ProductMediaInput> requested,
            List<Integer> externalIndices,
            List<PreparedMedia> resolved) {
        List<CompletableFuture<PreparedMedia>> inspections = externalIndices.stream()
                .map(index -> CompletableFuture.supplyAsync(
                        () -> acceptExternal(sellerId, requested.get(index)),
                        MEDIA_INSPECTION))
                .toList();
        awaitAllInspections(inspections);
        for (int i = 0; i < externalIndices.size(); i++) {
            resolved.set(externalIndices.get(i), inspections.get(i).join());
        }
    }

    private static void awaitAllInspections(List<CompletableFuture<PreparedMedia>> inspections) {
        try {
            CompletableFuture.allOf(inspections.toArray(CompletableFuture[]::new)).join();
        } catch (CompletionException failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(cause);
        }
    }

    @Transactional
    public List<ProductMedia> persist(UUID sellerId, Product product, List<PreparedMedia> accepted) {
        List<PreparedMedia> prepared = accepted == null ? List.of() : accepted;
        registerRollback(sellerId, prepared);
        return new ProductMediaDiffPersister(media, staging).persist(sellerId, product, prepared);
    }

    @Transactional
    public List<ProductMedia> attachLegacy(UUID sellerId, Product product, String imageUrl) {
        if (!StringUtils.hasText(imageUrl)) {
            return List.of();
        }
        List<ProductMedia> existing = media.findBySellerIdAndProductId(sellerId, product.getId());
        List<ProductMedia> images = existing.stream().filter(row -> "image".equals(row.getMediaType())).toList();
        List<ProductMedia> remaining = existing.stream().filter(row -> !"image".equals(row.getMediaType())).toList();
        if (!images.isEmpty()) {
            media.deleteAllInBatch(images);
        }
        ProductMedia row = buildLegacyCoverRow(sellerId, product, imageUrl);
        media.save(row);
        product.setCoverImageUrl(row.getDeliveryUrl());
        List<ProductMedia> result = new ArrayList<>(remaining.size() + 1);
        result.addAll(remaining);
        result.add(row);
        return List.copyOf(result);
    }

    private ProductMedia buildLegacyCoverRow(UUID sellerId, Product product, String imageUrl) {
        Instant now = Instant.now();
        ProductMedia row = new ProductMedia();
        row.setId(UUID.randomUUID());
        row.setProductId(product.getId());
        row.setSellerId(sellerId);
        row.setMediaType("image");
        row.setResourceType("image");
        row.setPosition(0);
        row.setCover(true);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        String publicId = CloudinaryStorageServiceImpl.extractOwnedPublicId(sellerId, imageUrl);
        if (publicId != null) {
            ProductMediaDiffPersister.applyAsset(row, inspectOrReject(sellerId, publicId, "image", false));
        } else {
            row.setUrl(imageUrl);
            row.setDeliveryUrl(imageUrl);
            row.setThumbnailUrl(imageUrl);
            row.setMimeType("image/jpeg");
        }
        return row;
    }

    @Transactional(readOnly = true)
    public Map<UUID, List<ProductMedia>> grouped(UUID sellerId, List<UUID> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Map.of();
        }
        return media.findBySellerIdAndProductIdIn(sellerId, productIds).stream()
                .collect(Collectors.groupingBy(ProductMedia::getProductId));
    }

    @Transactional(readOnly = true)
    public List<ProductMedia> forProduct(UUID sellerId, UUID productId) {
        return media.findBySellerIdAndProductId(sellerId, productId);
    }

    private PreparedMedia acceptExternal(UUID sellerId, ProductDTOs.ProductMediaInput input) {
        CloudinaryMedia.InspectedAsset asset = inspectOrReject(sellerId, input.publicId(), input.resourceType(), true);
        if (!input.resourceType().equals(asset.resourceType())) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_TYPE_INVALID");
        }
        return new PreparedMedia(input, asset, true);
    }

    private CloudinaryMedia.InspectedAsset inspectSignedImageOrReject(UUID sellerId, ProductDTOs.ProductMediaInput input) {
        try {
            return storage.verifySignedImageUpload(new SignedImageVerificationCommand(
                    sellerId,
                    input.publicId(),
                    input.version(),
                    input.cloudinarySignature(),
                    input.format(),
                    input.bytes(),
                    input.width(),
                    input.height()));
        } catch (IllegalArgumentException failure) {
            deletions.enqueue(sellerId, input.publicId(), input.resourceType());
            throw mapVerificationFailure(failure);
        }
    }

    private static boolean hasSignedMetadata(ProductDTOs.ProductMediaInput input) {
        return input.version() != null || StringUtils.hasText(input.cloudinarySignature());
    }

    private static CloudinaryMedia.InspectedAsset toInspectedAsset(ProductMedia row) {
        String thumbnail = row.getThumbnailUrl() != null ? row.getThumbnailUrl() : row.getDeliveryUrl();
        String mimeType = row.getMimeType() != null
                ? row.getMimeType()
                : ("video".equals(row.getResourceType()) ? "video/mp4" : "image/jpeg");
        return new CloudinaryMedia.InspectedAsset(
                row.getPublicId(),
                row.getResourceType(),
                row.getFormat(),
                row.getUrl(),
                row.getDeliveryUrl(),
                thumbnail,
                row.getBytes(),
                row.getDurationSeconds(),
                row.getWidth(),
                row.getHeight(),
                mimeType);
    }

    private CloudinaryMedia.InspectedAsset inspectOrReject(
            UUID sellerId, String publicId, String resourceType, boolean enqueueOnReject) {
        try {
            return storage.verifyUploadedAsset(sellerId, publicId, resourceType);
        } catch (IllegalArgumentException failure) {
            if (enqueueOnReject) {
                deletions.enqueue(sellerId, publicId, resourceType);
            }
            throw mapVerificationFailure(failure);
        }
    }

    private static ResponseStatusException mapVerificationFailure(IllegalArgumentException failure) {
        String reason = failure.getMessage() == null ? "MEDIA_INVALID" : failure.getMessage();
        HttpStatus status = "MEDIA_FORBIDDEN".equals(reason) ? HttpStatus.FORBIDDEN : HttpStatus.BAD_REQUEST;
        return rejected(status, reason);
    }

    private static void validateShape(List<ProductDTOs.ProductMediaInput> inputs) {
        long images = validateMediaCounts(inputs);
        long covers = validatePositionsAndVideos(inputs);
        if (images > 0 && covers != 1) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_COVER_INVALID");
        }
    }

    private static long validateMediaCounts(List<ProductDTOs.ProductMediaInput> inputs) {
        long images = inputs.stream().filter(item -> "image".equals(item.resourceType())).count();
        long videos = inputs.stream().filter(item -> "video".equals(item.resourceType())).count();
        if (images > 3 || videos > 1) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_LIMIT");
        }
        if (inputs.size() != images + videos) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_LIMIT");
        }
        return images;
    }

    private static long validatePositionsAndVideos(List<ProductDTOs.ProductMediaInput> inputs) {
        Set<Integer> positions = new HashSet<>();
        long covers = 0;
        for (ProductDTOs.ProductMediaInput item : inputs) {
            covers += validateSingleShapeItem(item, positions);
        }
        return covers;
    }

    private static long validateSingleShapeItem(ProductDTOs.ProductMediaInput item, Set<Integer> positions) {
        if ("video".equals(item.resourceType())) {
            requireValidVideoInput(item);
            return 0L;
        }
        if (!positions.add(item.position())) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_POSITION_INVALID");
        }
        return item.isCover() ? 1L : 0L;
    }

    private static void requireValidVideoInput(ProductDTOs.ProductMediaInput item) {
        if (item.isCover() || item.position() != 0) {
            throw rejected(HttpStatus.BAD_REQUEST, "MEDIA_VIDEO_INVALID");
        }
    }

    private void registerRollback(UUID sellerId, List<PreparedMedia> accepted) {
        List<PreparedMedia> fresh = accepted.stream().filter(PreparedMedia::staged).toList();
        if (fresh.isEmpty() || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) {
                    return;
                }
                for (PreparedMedia item : fresh) {
                    deletions.enqueue(sellerId, item.asset().publicId(), item.asset().resourceType());
                }
                staging.deleteBatch(fresh.stream().map(item -> item.asset().publicId()).toList());
            }
        });
    }

    static String coverUrl(List<PreparedMedia> accepted) {
        if (accepted == null) {
            return null;
        }
        return accepted.stream()
                .filter(item -> item.input().isCover() && "image".equals(item.input().resourceType()))
                .map(item -> item.asset().deliveryUrl())
                .findFirst()
                .orElse(null);
    }

    private static ResponseStatusException rejected(HttpStatus status, String reason) {
        return new ResponseStatusException(status, reason);
    }

    public record PreparedMedia(
            ProductDTOs.ProductMediaInput input,
            CloudinaryMedia.InspectedAsset asset,
            boolean staged) {}
}
