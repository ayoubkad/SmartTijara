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

    @Column(name = "cover_image_url", length = 2000)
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

    // --- GETTERS & SETTERS ---

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public UUID getSellerId() { return sellerId; }
    public void setSellerId(UUID sellerId) { this.sellerId = sellerId; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public Integer getStockQuantity() { return stockQuantity; }
    public void setStockQuantity(Integer stockQuantity) { this.stockQuantity = stockQuantity; }

    public String getCoverImageUrl() { return coverImageUrl; }
    public void setCoverImageUrl(String coverImageUrl) { this.coverImageUrl = coverImageUrl; }

    public AiIngestionStatus getAiIngestionStatus() { return aiIngestionStatus; }
    public void setAiIngestionStatus(AiIngestionStatus aiIngestionStatus) { this.aiIngestionStatus = aiIngestionStatus; }

    public Integer getAiIngestionAttempts() { return aiIngestionAttempts; }
    public void setAiIngestionAttempts(Integer aiIngestionAttempts) { this.aiIngestionAttempts = aiIngestionAttempts; }

    public String getAiIngestionLastError() { return aiIngestionLastError; }
    public void setAiIngestionLastError(String aiIngestionLastError) { this.aiIngestionLastError = aiIngestionLastError; }

    public Instant getAiIngestionUpdatedAt() { return aiIngestionUpdatedAt; }
    public void setAiIngestionUpdatedAt(Instant aiIngestionUpdatedAt) { this.aiIngestionUpdatedAt = aiIngestionUpdatedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
