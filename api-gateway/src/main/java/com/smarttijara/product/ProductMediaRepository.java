package com.smarttijara.product;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductMediaRepository extends JpaRepository<ProductMedia, UUID> {
    List<ProductMedia> findBySellerIdAndProductIdIn(UUID sellerId, Collection<UUID> productIds);

    List<ProductMedia> findBySellerIdAndProductId(UUID sellerId, UUID productId);

    Optional<ProductMedia> findFirstBySellerIdAndPublicId(UUID sellerId, String publicId);
}
