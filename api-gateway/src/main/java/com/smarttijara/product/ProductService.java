package com.smarttijara.product;

import com.smarttijara.storage.ImageStorageService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
    public ProductDTOs.ProductResponse createProduct(UUID sellerId, ProductDTOs.CreateProductRequest request, String imageUrl) {
        Product product = new Product();
        product.setSellerId(sellerId);
        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setCategory(request.category());
        product.setStockQuantity(request.stockQuantity());

        if (imageUrl != null && !imageUrl.isBlank()) {
            product.setCoverImageUrl(imageUrl);
        }

        Product savedProduct = productRepository.save(product);
        
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                redisStreamProducer.publishProductEvent(
                        sellerId,
                        savedProduct.getId(),
                        formatContent(savedProduct),
                        Map.of("category", savedProduct.getCategory())
                );
            }
        });

        eventPublisher.publishEvent(ProductCreatedEvent.fromEntity(savedProduct));
        return ProductDTOs.ProductResponse.fromEntity(savedProduct);
    }

    @Transactional(readOnly = true)
    public Page<ProductDTOs.ProductResponse> getProducts(UUID sellerId, Pageable pageable) {
        return productRepository.findBySellerId(sellerId, pageable)
                .map(ProductDTOs.ProductResponse::fromEntity);
    }

    @Transactional
    public ProductDTOs.ProductResponse updateProduct(UUID sellerId, UUID productId, ProductDTOs.UpdateProductRequest request, String imageUrl) {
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

        if (imageUrl != null && !imageUrl.isBlank()) {
            product.setCoverImageUrl(imageUrl);
        }

        Product savedProduct = productRepository.save(product);

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                redisStreamProducer.publishProductEvent(
                        sellerId,
                        savedProduct.getId(),
                        formatContent(savedProduct),
                        Map.of("category", savedProduct.getCategory())
                );
            }
        });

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
        List<String> importErrors = new ArrayList<>();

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
                } catch (Exception e) {
                    importErrors.add("Row " + csvRecord.getRecordNumber() + ": " + e.getMessage());
                }
            }

            if (products.isEmpty() && importErrors.isEmpty()) {
                throw new IllegalArgumentException("No valid products found in CSV.");
            }

            List<Product> savedProducts = productRepository.saveAll(products);

            List<ProductCreatedEvent> events = new ArrayList<>();
            for (Product savedProduct : savedProducts) {
                events.add(ProductCreatedEvent.fromEntity(savedProduct));
            }

            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publishEvent(new ProductBulkIngestRequestedEvent(events));
                }
            });

            importedCount = savedProducts.size();

        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse CSV file: " + e.getMessage(), e);
        }

        return new ProductDTOs.BulkImportResponse(importedCount, importErrors);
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
