package com.smarttijara.product;

import com.smarttijara.storage.ImageStorageService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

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
    private final ProductMediaService productMediaService;
    private final PlatformTransactionManager transactionManager;

    private record ProductCreateCommand(
            UUID sellerId,
            ProductDTOs.CreateProductRequest request,
            String imageUrl,
            List<ProductMediaService.PreparedMedia> prepared) {}

    private record ProductUpdateCommand(
            UUID sellerId,
            UUID productId,
            ProductDTOs.UpdateProductRequest request,
            String imageUrl,
            List<ProductMediaService.PreparedMedia> prepared) {}

    public ProductDTOs.ProductResponse createProduct(
            UUID sellerId, ProductDTOs.CreateProductRequest request, String imageUrl) {
        return executeWithPreparedMedia(sellerId, null, request.media(),
                prepared -> writeProduct(new ProductCreateCommand(sellerId, request, imageUrl, prepared)));
    }

    private ProductDTOs.ProductResponse writeProduct(ProductCreateCommand cmd) {
        Product product = new Product();
        product.setSellerId(cmd.sellerId());
        product.setName(cmd.request().name());
        product.setDescription(cmd.request().description());
        product.setPrice(cmd.request().price());
        product.setCategory(cmd.request().category());
        product.setStockQuantity(cmd.request().stockQuantity());
        if (cmd.prepared() != null) {
            product.setCoverImageUrl(ProductMediaService.coverUrl(cmd.prepared()));
        }

        Product savedProduct = productRepository.saveAndFlush(product);
        List<ProductMedia> persistedMedia = applyMedia(cmd.sellerId(), savedProduct, cmd.prepared(), cmd.imageUrl());
        if (cmd.prepared() == null && StringUtils.hasText(cmd.imageUrl())) {
            savedProduct = productRepository.saveAndFlush(savedProduct);
        }
        return publishIngestionAndBuildResponse(cmd.sellerId(), savedProduct, persistedMedia);
    }

    @Transactional(readOnly = true)
    public Page<ProductDTOs.ProductResponse> getProducts(UUID sellerId, Pageable pageable) {
        Page<Product> page = productRepository.findBySellerId(sellerId, pageable);
        var grouped = productMediaService.grouped(sellerId, page.getContent().stream().map(Product::getId).toList());
        return page.map(product -> ProductDTOs.ProductResponse.from(
                product, grouped.getOrDefault(product.getId(), List.of())));
    }

    public ProductDTOs.ProductResponse updateProduct(
            UUID sellerId, UUID productId, ProductDTOs.UpdateProductRequest request, String imageUrl) {
        return executeWithPreparedMedia(sellerId, productId, request.media(),
                prepared -> writeProductUpdate(new ProductUpdateCommand(sellerId, productId, request, imageUrl, prepared)));
    }

    private ProductDTOs.ProductResponse writeProductUpdate(ProductUpdateCommand cmd) {
        Product product = productRepository.findBySellerIdAndId(cmd.sellerId(), cmd.productId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));

        product.setName(cmd.request().name());
        product.setDescription(cmd.request().description());
        product.setPrice(cmd.request().price());
        product.setCategory(cmd.request().category());
        product.setStockQuantity(cmd.request().stockQuantity());
        resetIngestion(product);

        List<ProductMedia> persistedMedia = null;
        if (hasMediaPayload(cmd.prepared(), cmd.imageUrl())) {
            persistedMedia = applyMedia(cmd.sellerId(), product, cmd.prepared(), cmd.imageUrl());
            if (cmd.prepared() != null) {
                product.setCoverImageUrl(ProductMediaService.coverUrl(cmd.prepared()));
            }
        }

        Product savedProduct = productRepository.saveAndFlush(product);
        return publishIngestionAndBuildResponse(cmd.sellerId(), savedProduct, persistedMedia);
    }

    private ProductDTOs.ProductResponse executeWithPreparedMedia(
            UUID sellerId,
            UUID productId,
            List<ProductDTOs.ProductMediaInput> mediaInputs,
            Function<List<ProductMediaService.PreparedMedia>, ProductDTOs.ProductResponse> txWriter) {
        List<ProductMediaService.PreparedMedia> prepared = mediaInputs == null
                ? null
                : productMediaService.inspectAll(sellerId, productId, mediaInputs);
        ProductDTOs.ProductResponse response = new TransactionTemplate(transactionManager)
                .execute(status -> txWriter.apply(prepared));
        if (response == null) {
            throw new IllegalStateException("PRODUCT_SAVE_FAILED");
        }
        return response;
    }

    private ProductDTOs.ProductResponse publishIngestionAndBuildResponse(
            UUID sellerId, Product savedProduct, List<ProductMedia> persistedMedia) {
        ProductCreatedEvent snapshot = ProductCreatedEvent.fromEntity(savedProduct);
        com.smarttijara.ai.AiModels.IngestRequest ingestionRequest = ProductAiIngestionPayload.request(snapshot);
        Map<String, String> ingestionMetadata = ingestionRequest.metadata().entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> String.valueOf(entry.getValue())));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                redisStreamProducer.publishProductEvent(
                        snapshot.sellerId(),
                        snapshot.productId(),
                        ingestionRequest.content(),
                        ingestionMetadata);
            }
        });
        eventPublisher.publishEvent(snapshot);
        return persistedMedia != null
                ? ProductDTOs.ProductResponse.from(savedProduct, persistedMedia)
                : toResponse(sellerId, savedProduct);
    }

    private static boolean hasMediaPayload(List<ProductMediaService.PreparedMedia> prepared, String imageUrl) {
        return prepared != null || StringUtils.hasText(imageUrl);
    }

    @Transactional
    public void deleteProduct(UUID sellerId, UUID productId) {
        Product product = productRepository.findBySellerIdAndId(sellerId, productId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));

        String coverImageUrl = product.getCoverImageUrl();
        productRepository.delete(product);
        if (StringUtils.hasText(coverImageUrl)) {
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

    private List<ProductMedia> applyMedia(
            UUID sellerId, Product product, List<ProductMediaService.PreparedMedia> prepared, String imageUrl) {
        if (prepared != null) {
            return productMediaService.persist(sellerId, product, prepared);
        }
        if (StringUtils.hasText(imageUrl)) {
            return productMediaService.attachLegacy(sellerId, product, imageUrl);
        }
        return null;
    }

    private ProductDTOs.ProductResponse toResponse(UUID sellerId, Product product) {
        return ProductDTOs.ProductResponse.from(product, productMediaService.forProduct(sellerId, product.getId()));
    }

    private static void resetIngestion(Product product) {
        product.setAiIngestionStatus(Product.AiIngestionStatus.PENDING);
        product.setAiIngestionAttempts(0);
        product.setAiIngestionLastError(null);
        product.setAiIngestionUpdatedAt(null);
    }

    private static ProductCsvImportException importFailure(
            HttpStatus status, String code, String message, ProductCsvImportDTOs.AnalysisResponse analysis) {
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
