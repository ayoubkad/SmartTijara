package com.smarttijara.product;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public ProductDTOs.ProductResponse createProduct(UUID sellerId, ProductDTOs.CreateProductRequest request) {
        Product product = new Product();
        product.setSellerId(sellerId);
        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setCategory(request.category());
        product.setStockQuantity(request.stockQuantity());

        Product savedProduct = productRepository.save(product);
        eventPublisher.publishEvent(ProductCreatedEvent.fromEntity(savedProduct));
        return ProductDTOs.ProductResponse.fromEntity(savedProduct);
    }

    @Transactional(readOnly = true)
    public Page<ProductDTOs.ProductResponse> getProducts(UUID sellerId, Pageable pageable) {
        return productRepository.findBySellerId(sellerId, pageable)
                .map(ProductDTOs.ProductResponse::fromEntity);
    }
}
