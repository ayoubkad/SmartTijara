package com.smarttijara.product;

import com.smarttijara.storage.ImageStorageService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ImageStorageService imageStorageService;
    private final RedisStreamProducer redisStreamProducer;

    @Transactional
    public ProductDTOs.ProductResponse createProduct(UUID sellerId, ProductDTOs.CreateProductRequest request, MultipartFile image) {
        Product product = new Product();
        product.setSellerId(sellerId);
        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setCategory(request.category());
        product.setStockQuantity(request.stockQuantity());

        if (image != null && !image.isEmpty()) {
            String imageUrl = imageStorageService.uploadImage(image);
            product.setCoverImageUrl(imageUrl);
        }

        Product savedProduct = productRepository.save(product);
        
        // Use Redis Stream for outbox-like reliability
        redisStreamProducer.publishProductEvent(
                sellerId, 
                savedProduct.getId(), 
                formatContent(savedProduct),
                Map.of("category", savedProduct.getCategory())
        );

        eventPublisher.publishEvent(ProductCreatedEvent.fromEntity(savedProduct));
        return ProductDTOs.ProductResponse.fromEntity(savedProduct);
    }

    @Transactional(readOnly = true)
    public Page<ProductDTOs.ProductResponse> getProducts(UUID sellerId, Pageable pageable) {
        return productRepository.findBySellerId(sellerId, pageable)
                .map(ProductDTOs.ProductResponse::fromEntity);
    }

    @Transactional
    public ProductDTOs.ProductResponse updateProduct(UUID sellerId, UUID productId, ProductDTOs.UpdateProductRequest request, MultipartFile image) {
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new RuntimeException("Product not found"));

        if (!product.getSellerId().equals(sellerId)) {
            throw new RuntimeException("Unauthorized: Product does not belong to this seller");
        }

        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setCategory(request.category());
        product.setStockQuantity(request.stockQuantity());

        if (image != null && !image.isEmpty()) {
            String imageUrl = imageStorageService.uploadImage(image);
            product.setCoverImageUrl(imageUrl);
        }

        Product savedProduct = productRepository.save(product);

        // Publish to Redis Stream for ingestion
        redisStreamProducer.publishProductEvent(
                sellerId,
                savedProduct.getId(),
                formatContent(savedProduct),
                Map.of("category", savedProduct.getCategory())
        );

        // Keep local event for any other subscribers (logs, metrics)
        eventPublisher.publishEvent(ProductCreatedEvent.fromEntity(savedProduct));

        return ProductDTOs.ProductResponse.fromEntity(savedProduct);
    }

    @Transactional
    public void deleteProduct(UUID sellerId, UUID productId) {
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new RuntimeException("Product not found"));

        if (!product.getSellerId().equals(sellerId)) {
            throw new RuntimeException("Unauthorized: Product does not belong to this seller");
        }

        productRepository.delete(product);
        eventPublisher.publishEvent(ProductDeletedEvent.fromEntity(product));
    }

    @Transactional
    public ProductDTOs.BulkImportResponse bulkImportProducts(UUID sellerId, MultipartFile file) {
        if (file.isEmpty()) {
            throw new IllegalArgumentException("File is empty.");
        }

        int importedCount = 0;
        try (BufferedReader fileReader = new BufferedReader(new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8));
             CSVParser csvParser = new CSVParser(fileReader,
                     CSVFormat.DEFAULT.builder()
                             .setHeader()
                             .setSkipHeaderRecord(true)
                             .setIgnoreHeaderCase(true)
                             .setTrim(true)
                             .setIgnoreEmptyLines(true)
                             .build())) {

            List<Product> products = new ArrayList<>();
            for (CSVRecord csvRecord : csvParser) {
                // Skip rows that are essentially empty
                if (!csvRecord.isConsistent() || csvRecord.get(0).isBlank() && csvRecord.size() == 1) {
                    continue;
                }

                try {
                    Product product = new Product();
                    product.setSellerId(sellerId);
                    product.setName(requireColumn(csvRecord, "name"));
                    product.setDescription(csvRecord.isMapped("description") ? csvRecord.get("description") : "");
                    product.setPrice(new BigDecimal(requireColumn(csvRecord, "price")));
                    product.setCategory(csvRecord.isMapped("category") ? csvRecord.get("category") : "General");
                    product.setStockQuantity(Integer.parseInt(requireColumn(csvRecord, "stock")));
                    products.add(product);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Error at line " + csvRecord.getRecordNumber() + ": " + e.getMessage());
                }
            }

            if (products.isEmpty()) {
                throw new IllegalArgumentException("No valid products found in CSV.");
            }

            List<Product> savedProducts = productRepository.saveAll(products);

            // PUBLISH TO REDIS STREAMS
            // This is the core of the Transactional Outbox (Shallow). 
            // FastAPI will consume these messages at its own pace.
            for (Product savedProduct : savedProducts) {
                redisStreamProducer.publishProductEvent(
                        sellerId,
                        savedProduct.getId(),
                        formatContent(savedProduct),
                        Map.of("category", savedProduct.getCategory(), "source", "BULK_IMPORT")
                );
            }
            
            importedCount = savedProducts.size();

        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse CSV file: " + e.getMessage(), e);
        }

        return new ProductDTOs.BulkImportResponse(importedCount);
    }

    private String formatContent(Product p) {
        return String.format("%s | %s | %s", p.getName(), p.getCategory(), p.getDescription());
    }

    private String requireColumn(CSVRecord record, String column) {
        if (!record.isMapped(column) || record.get(column).isBlank()) {
            throw new IllegalArgumentException("Missing required column: " + column);
        }
        return record.get(column);
    }
}
