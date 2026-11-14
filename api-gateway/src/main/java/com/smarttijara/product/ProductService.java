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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.io.IOException;
import java.util.HexFormat;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataAccessException;

@Service
@RequiredArgsConstructor
@Slf4j
public class ProductService {

    private final ProductRepository productRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ImageStorageService imageStorageService;
    private final RedisStreamProducer redisStreamProducer;
    private final ProductCsvImportAnalyzer csvImportAnalyzer;
    private final ProductImportReceiptRepository importReceiptRepository;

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

        Product savedProduct = productRepository.saveAndFlush(product);
        ProductCreatedEvent snapshot = ProductCreatedEvent.fromEntity(savedProduct);
        com.smarttijara.ai.AiModels.IngestRequest ingestionRequest = ProductAiIngestionPayload.request(snapshot);
        Map<String, String> ingestionMetadata = ingestionRequest.metadata().entrySet().stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        entry -> String.valueOf(entry.getValue())));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                redisStreamProducer.publishProductEvent(
                        snapshot.sellerId(),
                        snapshot.productId(),
                        ingestionRequest.content(),
                        ingestionMetadata
                );
            }
        });

        eventPublisher.publishEvent(snapshot);
        return ProductDTOs.ProductResponse.fromEntity(savedProduct);
    }

    @Transactional(readOnly = true)
    public Page<ProductDTOs.ProductResponse> getProducts(UUID sellerId, Pageable pageable) {
        return productRepository.findBySellerId(sellerId, pageable)
                .map(ProductDTOs.ProductResponse::fromEntity);
    }

    @Transactional
    public ProductDTOs.ProductResponse updateProduct(UUID sellerId, UUID productId, ProductDTOs.UpdateProductRequest request, String imageUrl) {
        Product product = productRepository.findBySellerIdAndId(sellerId, productId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));

        product.setName(request.name());
        product.setDescription(request.description());
        product.setPrice(request.price());
        product.setCategory(request.category());
        product.setStockQuantity(request.stockQuantity());
        resetIngestion(product);

        String previousCoverImageUrl = product.getCoverImageUrl();
        if (imageUrl != null && !imageUrl.isBlank()) {
            product.setCoverImageUrl(imageUrl);
        }

        Product savedProduct = productRepository.saveAndFlush(product);
        ProductCreatedEvent snapshot = ProductCreatedEvent.fromEntity(savedProduct);
        com.smarttijara.ai.AiModels.IngestRequest ingestionRequest = ProductAiIngestionPayload.request(snapshot);
        Map<String, String> ingestionMetadata = ingestionRequest.metadata().entrySet().stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        entry -> String.valueOf(entry.getValue())));

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                if (imageUrl != null && !imageUrl.isBlank()
                        && previousCoverImageUrl != null && !previousCoverImageUrl.equals(imageUrl)) {
                    imageStorageService.deleteImageByUrl(sellerId, previousCoverImageUrl);
                }
                redisStreamProducer.publishProductEvent(
                        snapshot.sellerId(),
                        snapshot.productId(),
                        ingestionRequest.content(),
                        ingestionMetadata
                );
            }
        });

        eventPublisher.publishEvent(snapshot);

        return ProductDTOs.ProductResponse.fromEntity(savedProduct);
    }

    @Transactional
    public void deleteProduct(UUID sellerId, UUID productId) {
        Product product = productRepository.findBySellerIdAndId(sellerId, productId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));

        String coverImageUrl = product.getCoverImageUrl();
        productRepository.delete(product);
        if (coverImageUrl != null && !coverImageUrl.isBlank()) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        imageStorageService.deleteImageByUrl(sellerId, coverImageUrl);
                    }
                });
            } else {
                imageStorageService.deleteImageByUrl(sellerId, coverImageUrl);
            }
        }
        eventPublisher.publishEvent(ProductDeletedEvent.fromEntity(product));
    }

    @Transactional(readOnly = true)
    public ProductCsvImportDTOs.AnalysisResponse analyzeProductImport(
            UUID sellerId, MultipartFile file, ProductCsvImportDTOs.ImportOptions options) {
        ProductCsvImportDTOs.AnalysisResponse analysis = csvImportAnalyzer
                .prepare(file, options == null ? null : options.mappings()).analysis();
        log.info("csv_import_analysis sellerId={} row_count={} delimiter={} mapping_required={} valid_rows={} invalid_rows={} code={}",
                sellerId, analysis.rowCount(), analysis.delimiter(), "MAPPING_REQUIRED".equals(analysis.status()),
                analysis.validRows(), analysis.invalidRows(), analysis.code());
        return analysis;
    }

    @Transactional
    public ProductCsvImportDTOs.ImportResponse bulkImportProducts(UUID sellerId, MultipartFile file) {
        return bulkImportProducts(sellerId, file, null);
    }

    @Transactional
    public ProductCsvImportDTOs.ImportResponse bulkImportProducts(
            UUID sellerId, MultipartFile file, ProductCsvImportDTOs.ImportOptions options) {
        ProductCsvImportDTOs.PreparedImport prepared = csvImportAnalyzer
                .prepare(file, options == null ? null : options.mappings());
        ProductCsvImportDTOs.AnalysisResponse analysis = prepared.analysis();
        if (!analysis.canImport() || prepared.validRows().isEmpty()) {
            log.info("csv_import_rejected sellerId={} row_count={} code={}",
                    sellerId, analysis.rowCount(), analysis.code());
            HttpStatus failureStatus = "CSV_FILE_TOO_LARGE".equals(analysis.code())
                    ? HttpStatus.PAYLOAD_TOO_LARGE : HttpStatus.BAD_REQUEST;
            throw importFailure(failureStatus, analysis.code(), analysis.message(), analysis);
        }

        // Reparsed, validated rows are the only input to persistence. CSV IDs never set entity IDs.
        String fingerprint = fingerprint(file, analysis.mappings());
        final boolean claimed;
        try {
            claimed = importReceiptRepository.claim(sellerId, fingerprint, prepared.validRows().size());
        } catch (DataAccessException exception) {
            log.error("csv_import_receipt_failed sellerId={} errorType={}", sellerId,
                    exception.getClass().getSimpleName());
            throw importFailure(HttpStatus.INTERNAL_SERVER_ERROR, "CSV_IMPORT_FAILED",
                    "Aucun produit n’a été importé. Réessayez dans quelques instants.", analysis);
        }
        if (!claimed) {
            log.info("csv_import_duplicate sellerId={} row_count={}", sellerId, analysis.rowCount());
            throw importFailure(HttpStatus.CONFLICT, "CSV_ALREADY_IMPORTED",
                    "Ce fichier a déjà été importé avec ces colonnes. Aucun nouveau produit n’a été créé.", analysis);
        }

        List<Product> products = new ArrayList<>(prepared.validRows().size());
        for (ProductCsvImportDTOs.CanonicalProductRow row : prepared.validRows()) {
            Product product = new Product();
            product.setSellerId(sellerId);
            product.setName(row.name());
            product.setDescription(row.description());
            product.setPrice(row.price());
            product.setStockQuantity(row.stock());
            product.setCategory(row.category());
            products.add(product);
        }
        List<Product> savedProducts;
        try {
            savedProducts = productRepository.saveAllAndFlush(products);
        } catch (DataAccessException exception) {
            log.error("csv_import_persistence_failed sellerId={} errorType={}", sellerId,
                    exception.getClass().getSimpleName());
            throw importFailure(HttpStatus.INTERNAL_SERVER_ERROR, "CSV_IMPORT_FAILED",
                    "Aucun produit n’a été importé. Réessayez dans quelques instants.", analysis);
        }
        if (savedProducts.isEmpty()) {
            throw importFailure(HttpStatus.INTERNAL_SERVER_ERROR, "CSV_IMPORT_FAILED",
                    "Aucun produit n’a été importé. Réessayez dans quelques instants.", analysis);
        }
        // The existing asynchronous listener observes this event only after the transaction commits.
        eventPublisher.publishEvent(new ProductBulkIngestRequestedEvent(savedProducts.stream()
                .map(ProductCreatedEvent::fromEntity).toList()));
        int imported = savedProducts.size();
        log.info("csv_import_completed sellerId={} row_count={} imported_rows={} invalid_rows={}",
                sellerId, analysis.rowCount(), imported, analysis.invalidRows());
        String status = analysis.invalidRows() > 0 ? "PARTIAL_SUCCESS" : "SUCCESS";
        return new ProductCsvImportDTOs.ImportResponse(status, "CSV_IMPORTED",
                imported == 1 ? "1 produit importé avec succès." : imported + " produits importés avec succès.",
                imported, analysis.rowCount(), analysis.invalidRows(), analysis.rowErrors(), analysis.warnings());
    }

    private static void resetIngestion(Product product) {
        product.setAiIngestionStatus(Product.AiIngestionStatus.PENDING);
        product.setAiIngestionAttempts(0);
        product.setAiIngestionLastError(null);
        product.setAiIngestionUpdatedAt(null);
    }

    private static ProductCsvImportException importFailure(HttpStatus status, String code, String message,
                                                           ProductCsvImportDTOs.AnalysisResponse analysis) {
        return new ProductCsvImportException(status, new ProductCsvImportDTOs.ImportResponse(
                "ERROR", code, message, 0, analysis.rowCount(), analysis.invalidRows(),
                analysis.rowErrors(), analysis.warnings()));
    }

    private static String fingerprint(MultipartFile file, Map<String, Integer> mappings) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("smarttijara-product-import-v1\0".getBytes(StandardCharsets.UTF_8));
            digest.update(file.getBytes());
            digest.update((byte) 0);
            for (Map.Entry<String, Integer> entry : new TreeMap<>(mappings).entrySet()) {
                digest.update((entry.getKey() + "=" + entry.getValue() + "\0").getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException exception) {
            throw new ProductCsvImportException(HttpStatus.BAD_REQUEST, new ProductCsvImportDTOs.ImportResponse(
                    "ERROR", "CSV_IMPORT_FAILED", "Le fichier CSV n’a pas pu être lu. Choisissez-le à nouveau.",
                    0, 0, 0, List.of(), List.of()));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required for CSV import idempotency", exception);
        }
    }

}
