package com.smarttijara.product;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class ProductIngestionStatusService {

    private static final int MAX_ERROR_LENGTH = 500;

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
        productRepository.findById(productId).ifPresent(product -> {
            product.setAiIngestionStatus(Product.AiIngestionStatus.SUCCESS);
            product.setAiIngestionAttempts(product.getAiIngestionAttempts() + 1);
            product.setAiIngestionLastError(null);
            product.setAiIngestionUpdatedAt(Instant.now(clock));
            productRepository.save(product);
        });
        ingestSuccessCounter.increment();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(UUID productId, Throwable cause) {
        productRepository.findById(productId).ifPresent(product -> {
            product.setAiIngestionStatus(Product.AiIngestionStatus.FAILED);
            product.setAiIngestionAttempts(product.getAiIngestionAttempts() + 1);
            product.setAiIngestionLastError(truncate(cause));
            product.setAiIngestionUpdatedAt(Instant.now(clock));
            productRepository.save(product);
        });
        ingestFailureCounter.increment();
    }

    private static String truncate(Throwable cause) {
        if (cause == null) {
            return null;
        }
        String message = cause.getClass().getSimpleName() + ": "
                + (StringUtils.hasText(cause.getMessage()) ? cause.getMessage() : "(no message)");
        return message.length() > MAX_ERROR_LENGTH
                ? message.substring(0, MAX_ERROR_LENGTH) + "..."
                : message;
    }
}
