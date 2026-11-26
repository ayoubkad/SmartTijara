package com.smarttijara.product;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Resolves authoritative product media for browse covers or a single-product gallery. */
@Service
public class ProductMediaCatalog {
    private final ProductMediaRepository media;

    public ProductMediaCatalog(ProductMediaRepository media) {
        this.media = media;
    }

    public List<OutboundProductMedia> resolve(
            UUID sellerId, String mediaMode, UUID productId, List<UUID> browseProductIds) {
        if (!StringUtils.hasText(mediaMode)) {
            return List.of();
        }
        return switch (mediaMode) {
            case "NONE" -> List.of();
            case "COVER" -> covers(sellerId, productId, browseProductIds);
            case "GALLERY" -> requireGallery(sellerId, productId);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "MEDIA_MODE_INVALID");
        };
    }

    private List<OutboundProductMedia> requireGallery(UUID sellerId, UUID productId) {
        if (productId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "MEDIA_PRODUCT_REQUIRED");
        }
        return gallery(sellerId, productId);
    }

    private List<OutboundProductMedia> covers(UUID sellerId, UUID productId, List<UUID> browseProductIds) {
        LinkedHashSet<UUID> ids = selectBrowseProductIds(productId, browseProductIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<UUID, ProductMedia> coversByProduct = indexCoversByProduct(sellerId, ids);
        List<OutboundProductMedia> assets = new ArrayList<>();
        int position = 0;
        for (UUID id : ids) {
            ProductMedia cover = coversByProduct.get(id);
            if (cover != null) {
                assets.add(OutboundProductMedia.from(cover, position++));
            }
        }
        return List.copyOf(assets);
    }

    private static LinkedHashSet<UUID> selectBrowseProductIds(UUID productId, List<UUID> browseProductIds) {
        LinkedHashSet<UUID> ids = new LinkedHashSet<>();
        if (browseProductIds != null) {
            browseProductIds.stream().filter(Objects::nonNull).limit(3).forEach(ids::add);
        }
        if (ids.isEmpty() && productId != null) {
            ids.add(productId);
        }
        return ids;
    }

    private Map<UUID, ProductMedia> indexCoversByProduct(UUID sellerId, Collection<UUID> ids) {
        Map<UUID, ProductMedia> coversByProduct = new HashMap<>();
        for (ProductMedia row : media.findBySellerIdAndProductIdIn(sellerId, ids)) {
            if ("image".equals(row.getMediaType()) && row.isCover()) {
                coversByProduct.putIfAbsent(row.getProductId(), row);
            }
        }
        return coversByProduct;
    }

    private List<OutboundProductMedia> gallery(UUID sellerId, UUID productId) {
        List<ProductMedia> rows = new ArrayList<>(media.findBySellerIdAndProductId(sellerId, productId));
        rows.sort(ProductMediaCatalog::compareGalleryOrder);
        List<OutboundProductMedia> assets = new ArrayList<>();
        for (int index = 0; index < rows.size(); index++) {
            assets.add(OutboundProductMedia.from(rows.get(index), index));
        }
        return List.copyOf(assets);
    }

    private static int compareGalleryOrder(ProductMedia left, ProductMedia right) {
        if ("video".equals(left.getMediaType()) != "video".equals(right.getMediaType())) {
            return "video".equals(left.getMediaType()) ? 1 : -1;
        }
        if (left.isCover() != right.isCover()) {
            return left.isCover() ? -1 : 1;
        }
        return Integer.compare(left.getPosition(), right.getPosition());
    }
}
