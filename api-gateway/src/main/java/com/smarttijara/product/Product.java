package com.smarttijara.product;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.UuidGenerator;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Getter
@Setter
@Entity
@Table(
        name = "products",
        indexes = {
                @Index(name = "idx_products_seller_id", columnList = "seller_id")
        }
)
@EntityListeners(AuditingEntityListener.class)
public class Product {

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "seller_id", nullable = false)
    private UUID sellerId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal price;

    @Column(nullable = false)
    private String category;

    @Column(name = "stock_quantity", nullable = false)
    private Integer stockQuantity;

    @Column(name = "cover_image_url")
    private String coverImageUrl;

    public enum AiIngestionStatus {
        PENDING, SUCCESS, FAILED
    }

    @Column(name = "ai_ingestion_status", nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private AiIngestionStatus aiIngestionStatus = AiIngestionStatus.PENDING;

    @Column(name = "ai_ingestion_attempts", nullable = false)
    private Integer aiIngestionAttempts = 0;

    @Column(name = "ai_ingestion_last_error", columnDefinition = "TEXT")
    private String aiIngestionLastError;

    @Column(name = "ai_ingestion_updated_at")
    private Instant aiIngestionUpdatedAt;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
