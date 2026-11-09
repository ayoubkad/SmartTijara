package com.smarttijara.conversation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(
        name = "conversations",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_conversations_seller_customer_phone",
                columnNames = {"seller_id", "customer_phone"}
        ),
        indexes = {
                @Index(name = "idx_conversations_seller_status", columnList = "seller_id,status"),
                @Index(name = "idx_conversations_seller_last_activity", columnList = "seller_id,last_activity")
        }
)
@EntityListeners(AuditingEntityListener.class)
public class Conversation {

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "seller_id", nullable = false)
    private UUID sellerId;

    @Column(name = "customer_phone", length = 20)
    private String customerPhone;

    @Column(nullable = false, length = 20)
    private String channel = "WHATSAPP";

    @Column(name = "provider_external_id", length = 255)
    private String providerExternalId;

    @Column(name = "integration_id")
    private UUID integrationId;

    @Column(name = "last_customer_message_at")
    private Instant lastCustomerMessageAt;

    @Column(name = "customer_name", length = 100)
    private String customerName;

    @Column(name = "last_message", columnDefinition = "TEXT")
    private String lastMessage;

    @Column(name = "last_message_role", length = 20)
    private String lastMessageRole;

    @Column(name = "last_message_id", length = 512)
    private String lastMessageId;

    @Column(nullable = false, length = 20)
    private String status = MessageClassifier.AI_HANDLING;

    @Column(name = "priority_score", nullable = false)
    private Integer priorityScore = 0;

    @Column(name = "last_activity", nullable = false)
    private Instant lastActivity;

    @Column(name = "previous_status", length = 20)
    private String previousStatus;

    @Column(name = "instagram_username", length = 100)
    private String instagramUsername;

    @Column(name = "customer_avatar_url", columnDefinition = "TEXT")
    private String customerAvatarUrl;

    @Column(name = "customer_avatar_public_id", length = 255)
    private String customerAvatarPublicId;

    @Column(name = "profile_updated_at")
    private Instant profileUpdatedAt;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getSellerId() {
        return sellerId;
    }

    public void setSellerId(UUID sellerId) {
        this.sellerId = sellerId;
    }

    public String getCustomerPhone() {
        return customerPhone;
    }

    public void setCustomerPhone(String customerPhone) {
        this.customerPhone = customerPhone;
    }

    public String getChannel() { return channel; }
    public void setChannel(String channel) { this.channel = channel; }
    public String getProviderExternalId() { return providerExternalId; }
    public void setProviderExternalId(String providerExternalId) { this.providerExternalId = providerExternalId; }
    public UUID getIntegrationId() { return integrationId; }
    public void setIntegrationId(UUID integrationId) { this.integrationId = integrationId; }
    public Instant getLastCustomerMessageAt() { return lastCustomerMessageAt; }
    public void setLastCustomerMessageAt(Instant lastCustomerMessageAt) { this.lastCustomerMessageAt = lastCustomerMessageAt; }

    public boolean isInstagram() { return "INSTAGRAM".equals(channel); }

    public String getCustomerName() {
        return customerName;
    }

    public void setCustomerName(String customerName) {
        this.customerName = customerName;
    }

    public String getLastMessage() {
        return lastMessage;
    }

    public void setLastMessage(String lastMessage) {
        this.lastMessage = lastMessage;
    }

    public String getLastMessageRole() {
        return lastMessageRole;
    }

    public void setLastMessageRole(String lastMessageRole) {
        this.lastMessageRole = lastMessageRole;
    }

    public String getLastMessageId() {
        return lastMessageId;
    }

    public void setLastMessageId(String lastMessageId) {
        this.lastMessageId = lastMessageId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getPriorityScore() {
        return priorityScore;
    }

    public void setPriorityScore(Integer priorityScore) {
        this.priorityScore = priorityScore;
    }

    public Instant getLastActivity() {
        return lastActivity;
    }

    public void setLastActivity(Instant lastActivity) {
        this.lastActivity = lastActivity;
    }

    public String getPreviousStatus() {
        return previousStatus;
    }

    public void setPreviousStatus(String previousStatus) {
        this.previousStatus = previousStatus;
    }

    public String getInstagramUsername() {
        return instagramUsername;
    }

    public void setInstagramUsername(String instagramUsername) {
        this.instagramUsername = instagramUsername;
    }

    public String getCustomerAvatarUrl() {
        return customerAvatarUrl;
    }

    public void setCustomerAvatarUrl(String customerAvatarUrl) {
        this.customerAvatarUrl = customerAvatarUrl;
    }

    public String getCustomerAvatarPublicId() {
        return customerAvatarPublicId;
    }

    public void setCustomerAvatarPublicId(String customerAvatarPublicId) {
        this.customerAvatarPublicId = customerAvatarPublicId;
    }

    public Instant getProfileUpdatedAt() {
        return profileUpdatedAt;
    }

    public void setProfileUpdatedAt(Instant profileUpdatedAt) {
        this.profileUpdatedAt = profileUpdatedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
