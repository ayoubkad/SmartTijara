package com.smarttijara.product;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;

    @PostMapping
    public ResponseEntity<ProductDTOs.ProductResponse> createProduct(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody ProductDTOs.CreateProductRequest request
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        ProductDTOs.ProductResponse response = productService.createProduct(sellerId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping
    public Page<ProductDTOs.ProductResponse> getProducts(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return productService.getProducts(sellerId, pageable);
    }

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new IllegalArgumentException("Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
