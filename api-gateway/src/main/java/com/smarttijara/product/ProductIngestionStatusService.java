package com.smarttijara.product;

import io.micrometer.core.instrument.Counter;
import com.smarttijara.ai.AiFailureDiagnostics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
public class ProductIngestionStatusService {

    private final ProductRepository productRepository;
    private final Clock clock;
    private final Counter ingestSuccessCounter;
    private final Counter ingestFailureCounter;

    public ProductIngestionStatusService(ProductRepository productRepository,
                                         Clock clock,
                                         MeterRegistry meterRegistry) {
        this.productRepository = productRepository;
        this.clock = clock;
        this.ingestSuccessCounter = Counter.builder("smarttijara.ai.ingest.success")
                .description("Number of products successfully ingested to AI service")
                .register(meterRegistry);
        this.ingestFailureCounter = Counter.builder("smarttijara.ai.ingest.failure")
                .description("Number of products that failed AI ingestion")
                .register(meterRegistry);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSuccess(UUID productId) {
        productRepository.findByIdForUpdate(productId).ifPresent(product -> {
            product.setAiIngestionStatus(Product.AiIngestionStatus.SUCCESS);
            product.setAiIngestionAttempts(product.getAiIngestionAttempts() + 1);
            product.setAiIngestionLastError(null);
            product.setAiIngestionUpdatedAt(Instant.now(clock));
            productRepository.save(product);
            ingestSuccessCounter.increment();
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(UUID productId, Throwable cause) {
        productRepository.findByIdForUpdate(productId).ifPresent(product -> {
            product.setAiIngestionStatus(Product.AiIngestionStatus.FAILED);
            product.setAiIngestionAttempts(product.getAiIngestionAttempts() + 1);
            product.setAiIngestionLastError(truncate(cause));
            product.setAiIngestionUpdatedAt(Instant.now(clock));
            productRepository.save(product);
            ingestFailureCounter.increment();
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSuccess(ProductCreatedEvent snapshot) {
        productRepository.findByIdForUpdate(snapshot.productId()).ifPresent(product -> {
            if (!sameCatalogueVersion(product, snapshot)) {
                // An older HTTP request may have finished after the current one and
                // overwritten its vector. Reconcile the current catalogue again.
                product.setAiIngestionStatus(Product.AiIngestionStatus.PENDING);
                product.setAiIngestionAttempts(0);
                product.setAiIngestionLastError(null);
                product.setAiIngestionUpdatedAt(null);
            } else {
                product.setAiIngestionStatus(Product.AiIngestionStatus.SUCCESS);
                product.setAiIngestionAttempts(product.getAiIngestionAttempts() + 1);
                product.setAiIngestionLastError(null);
                product.setAiIngestionUpdatedAt(Instant.now(clock));
                ingestSuccessCounter.increment();
            }
            productRepository.save(product);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(ProductCreatedEvent snapshot, Throwable cause) {
        productRepository.findByIdForUpdate(snapshot.productId()).ifPresent(product -> {
            if (!sameCatalogueVersion(product, snapshot)) {
                return;
            }
            product.setAiIngestionStatus(Product.AiIngestionStatus.FAILED);
            product.setAiIngestionAttempts(product.getAiIngestionAttempts() + 1);
            product.setAiIngestionLastError(truncate(cause));
            product.setAiIngestionUpdatedAt(Instant.now(clock));
            productRepository.save(product);
            ingestFailureCounter.increment();
        });
    }

    private static boolean sameCatalogueVersion(Product product, ProductCreatedEvent snapshot) {
        return Objects.equals(product.getSellerId(), snapshot.sellerId())
                && Objects.equals(product.getName(), snapshot.name())
                && Objects.equals(product.getDescription(), snapshot.description())
                && Objects.equals(product.getCategory(), snapshot.category())
                && Objects.equals(product.getStockQuantity(), snapshot.stockQuantity())
                && product.getPrice().compareTo(snapshot.price()) == 0;
    }

    private static String truncate(Throwable cause) {
        if (cause == null) {
            return null;
        }
        return AiFailureDiagnostics.describe(cause).safeSummary();
    }
}
