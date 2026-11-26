package com.smarttijara.product;

import com.smarttijara.product.ProductMediaService.PreparedMedia;
import com.smarttijara.storage.CloudinaryMedia;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Two-phase unique-constraint-safe diffing for product media:
 * 1. Delete removed rows in batch.
 * 2. Demote covers and shift image positions (with intermediate flushes) before final promotion & inserts.
 */
final class ProductMediaDiffPersister {

    private final ProductMediaRepository media;
    private final ProductMediaStagingRepository staging;

    ProductMediaDiffPersister(ProductMediaRepository media, ProductMediaStagingRepository staging) {
        this.media = media;
        this.staging = staging;
    }

    private static final class KeptMedia {
        final ProductMedia row;
        final PreparedMedia prepared;
        final int targetPos;
        final boolean targetCover;

        KeptMedia(ProductMedia row, PreparedMedia prepared, int targetPos, boolean targetCover) {
            this.row = row;
            this.prepared = prepared;
            this.targetPos = targetPos;
            this.targetCover = targetCover;
        }
    }

    private static final class DiffState {
        final List<KeptMedia> kept = new ArrayList<>();
        final List<PreparedMedia> toInsert = new ArrayList<>();
        final List<ProductMedia> toDelete = new ArrayList<>();
        final List<KeptMedia> pendingMoves = new ArrayList<>();
        final Set<Integer> occupiedImagePositions = new HashSet<>();
        final Instant now = Instant.now();
        boolean coverCleared;
        boolean dirtyBeforeInsert;
    }

    List<ProductMedia> persist(UUID sellerId, Product product, List<PreparedMedia> prepared) {
        List<ProductMedia> existing = media.findBySellerIdAndProductId(sellerId, product.getId());
        DiffState state = partitionDiff(existing, prepared);
        deleteRemovedMedia(state);
        demoteClearedCovers(state);
        stagePositionShifts(state);
        applyFinalCoverPromotions(state);
        List<ProductMedia> inserted = insertNewMedia(product, state);
        consumeStagedEntries(prepared);
        syncProductCoverUrl(product, prepared);
        return combinePersisted(state.kept, inserted);
    }

    private static DiffState partitionDiff(List<ProductMedia> existing, List<PreparedMedia> prepared) {
        Map<String, ProductMedia> existingByKey = indexExistingByKey(existing);
        Set<UUID> keptIds = new HashSet<>();
        DiffState state = new DiffState();
        for (PreparedMedia item : prepared) {
            String key = mediaKey(item.input().resourceType(), item.asset().publicId());
            ProductMedia match = existingByKey.get(key);
            if (match != null && keptIds.add(match.getId())) {
                state.kept.add(toKeptMedia(match, item));
            } else {
                state.toInsert.add(item);
            }
        }
        appendRemovedMedia(existing, keptIds, state.toDelete);
        return state;
    }

    private static void appendRemovedMedia(
            List<ProductMedia> existing, Set<UUID> keptIds, List<ProductMedia> toDelete) {
        for (ProductMedia row : existing) {
            if (!keptIds.contains(row.getId())) {
                toDelete.add(row);
            }
        }
    }

    private static Map<String, ProductMedia> indexExistingByKey(List<ProductMedia> existing) {
        Map<String, ProductMedia> map = new HashMap<>();
        for (ProductMedia row : existing) {
            if (row.getPublicId() != null) {
                map.putIfAbsent(mediaKey(row.getMediaType(), row.getPublicId()), row);
            }
        }
        return map;
    }

    private static KeptMedia toKeptMedia(ProductMedia match, PreparedMedia item) {
        boolean isImage = "image".equals(item.input().resourceType());
        int targetPos = isImage ? item.input().position() : 0;
        boolean targetCover = isImage && item.input().isCover();
        return new KeptMedia(match, item, targetPos, targetCover);
    }

    private void deleteRemovedMedia(DiffState state) {
        if (!state.toDelete.isEmpty()) {
            media.deleteAllInBatch(state.toDelete);
        }
    }

    private static void demoteClearedCovers(DiffState state) {
        for (KeptMedia entry : state.kept) {
            if (entry.row.isCover() && !entry.targetCover) {
                entry.row.setCover(false);
                entry.row.setUpdatedAt(state.now);
                state.coverCleared = true;
            }
        }
        state.dirtyBeforeInsert = state.coverCleared;
    }

    private void stagePositionShifts(DiffState state) {
        collectPendingImageMoves(state);
        if (state.pendingMoves.isEmpty()) {
            return;
        }
        if (state.coverCleared) {
            media.flush();
            state.dirtyBeforeInsert = false;
        }
        while (!state.pendingMoves.isEmpty()) {
            KeptMedia unblocked = findUnblockedMove(state);
            if (unblocked != null) {
                applyUnblockedMove(state, unblocked);
            } else {
                breakPositionCycle(state);
            }
        }
    }

    private static void collectPendingImageMoves(DiffState state) {
        for (KeptMedia entry : state.kept) {
            if (!"image".equals(entry.row.getMediaType())) {
                continue;
            }
            state.occupiedImagePositions.add(entry.row.getPosition());
            if (entry.row.getPosition() != entry.targetPos) {
                state.pendingMoves.add(entry);
            }
        }
    }

    private static KeptMedia findUnblockedMove(DiffState state) {
        for (KeptMedia candidate : state.pendingMoves) {
            if (!state.occupiedImagePositions.contains(candidate.targetPos)) {
                return candidate;
            }
        }
        return null;
    }

    private void applyUnblockedMove(DiffState state, KeptMedia unblocked) {
        int oldPos = unblocked.row.getPosition();
        unblocked.row.setPosition(unblocked.targetPos);
        if (unblocked.targetCover && !unblocked.row.isCover()) {
            unblocked.row.setCover(true);
        }
        unblocked.row.setUpdatedAt(state.now);
        state.occupiedImagePositions.remove(oldPos);
        state.occupiedImagePositions.add(unblocked.targetPos);
        state.pendingMoves.remove(unblocked);
        media.flush();
        state.dirtyBeforeInsert = false;
    }

    private void breakPositionCycle(DiffState state) {
        KeptMedia breaker = state.pendingMoves.get(0);
        Integer freeSlot = firstFreeImageSlot(state.occupiedImagePositions);
        int oldPos = breaker.row.getPosition();
        state.occupiedImagePositions.remove(oldPos);
        if (freeSlot != null) {
            breaker.row.setPosition(freeSlot);
            breaker.row.setUpdatedAt(state.now);
            state.occupiedImagePositions.add(freeSlot);
            media.flush();
            state.dirtyBeforeInsert = false;
            return;
        }
        state.pendingMoves.remove(0);
        state.kept.remove(breaker);
        media.deleteAllInBatch(List.of(breaker.row));
        state.toInsert.add(breaker.prepared);
    }

    private void applyFinalCoverPromotions(DiffState state) {
        boolean coverPendingOnKept = hasPendingCoverPromotion(state.kept);
        if (shouldFlushClearedCoverBeforePromotion(state, coverPendingOnKept)) {
            media.flush();
            state.dirtyBeforeInsert = false;
        }
        for (KeptMedia entry : state.kept) {
            if (entry.targetCover && !entry.row.isCover()) {
                entry.row.setCover(true);
                entry.row.setUpdatedAt(state.now);
                state.dirtyBeforeInsert = true;
            }
        }
        if (!state.toInsert.isEmpty() && state.dirtyBeforeInsert) {
            media.flush();
        }
    }

    private static boolean hasPendingCoverPromotion(List<KeptMedia> kept) {
        for (KeptMedia entry : kept) {
            if (entry.targetCover && !entry.row.isCover()) {
                return true;
            }
        }
        return false;
    }

    private static boolean shouldFlushClearedCoverBeforePromotion(DiffState state, boolean coverPendingOnKept) {
        if (!state.coverCleared || !state.dirtyBeforeInsert) {
            return false;
        }
        return coverPendingOnKept || !state.toInsert.isEmpty();
    }

    private List<ProductMedia> insertNewMedia(Product product, DiffState state) {
        if (state.toInsert.isEmpty()) {
            return List.of();
        }
        List<ProductMedia> insertedEntities = new ArrayList<>(state.toInsert.size());
        for (PreparedMedia item : state.toInsert) {
            insertedEntities.add(toEntity(product, item, state.now));
        }
        media.saveAll(insertedEntities);
        return insertedEntities;
    }

    private void consumeStagedEntries(List<PreparedMedia> prepared) {
        List<String> stagedPublicIds = prepared.stream()
                .filter(PreparedMedia::staged)
                .map(item -> item.asset().publicId())
                .distinct()
                .toList();
        if (!stagedPublicIds.isEmpty()) {
            staging.deleteBatch(stagedPublicIds);
        }
    }

    private static void syncProductCoverUrl(Product product, List<PreparedMedia> prepared) {
        String nextCover = ProductMediaService.coverUrl(prepared);
        if (!Objects.equals(product.getCoverImageUrl(), nextCover)) {
            product.setCoverImageUrl(nextCover);
        }
    }

    private static List<ProductMedia> combinePersisted(List<KeptMedia> kept, List<ProductMedia> inserted) {
        List<ProductMedia> result = new ArrayList<>(kept.size() + inserted.size());
        for (KeptMedia entry : kept) {
            result.add(entry.row);
        }
        result.addAll(inserted);
        return List.copyOf(result);
    }

    static ProductMedia toEntity(Product product, PreparedMedia item, Instant now) {
        ProductMedia row = new ProductMedia();
        row.setId(UUID.randomUUID());
        row.setProductId(product.getId());
        row.setSellerId(product.getSellerId());
        row.setMediaType(item.input().resourceType());
        row.setPosition("video".equals(item.input().resourceType()) ? 0 : item.input().position());
        row.setCover("image".equals(item.input().resourceType()) && item.input().isCover());
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        applyAsset(row, item.asset());
        return row;
    }

    static void applyAsset(ProductMedia row, CloudinaryMedia.InspectedAsset asset) {
        row.setResourceType(asset.resourceType());
        row.setPublicId(asset.publicId());
        row.setUrl(asset.sourceUrl());
        row.setDeliveryUrl(asset.deliveryUrl());
        row.setThumbnailUrl(asset.thumbnailUrl());
        row.setMimeType(asset.mimeType());
        row.setFormat(asset.format());
        row.setBytes(asset.bytes());
        row.setDurationSeconds(asset.durationSeconds());
        row.setWidth(asset.width());
        row.setHeight(asset.height());
    }

    private static String mediaKey(String mediaType, String publicId) {
        return mediaType + ":" + publicId;
    }

    private static Integer firstFreeImageSlot(Set<Integer> occupied) {
        for (int slot = 0; slot <= 2; slot++) {
            if (!occupied.contains(slot)) {
                return slot;
            }
        }
        return null;
    }
}
