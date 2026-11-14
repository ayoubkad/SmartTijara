package com.smarttijara.auth;

import com.smarttijara.security.SellerPlanResolver.SellerPlan;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.domain.Persistable;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(
        name = "sellers",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_sellers_email", columnNames = "email"),
                @UniqueConstraint(name = "uk_sellers_google_subject", columnNames = "google_subject")
        }
)
@EntityListeners(AuditingEntityListener.class)
public class Seller implements Persistable<UUID> {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String email;

    @Column
    private String password;

    /** Stable OIDC subject for the GOOGLE provider; email is not its identity key. */
    @Column(name = "google_subject", length = 255)
    private String googleSubject;

    @Column(name = "personal_phone")
    private String personalPhone;

    @Column(name = "custom_prompt", columnDefinition = "TEXT")
    private String customPrompt;

    @Column(name = "max_discount_percent")
    private Integer maxDiscountPercent;

    @Column(name = "studio_config_json", columnDefinition = "TEXT")
    private String studioConfigJson;

    @Column(nullable = false, length = 20)
    @Enumerated(EnumType.STRING)
    private SellerPlan plan = SellerPlan.FREE;

    @Column(name = "whatsapp_status", length = 30)
    @Enumerated(EnumType.STRING)
    private AuthDTOs.WhatsAppProvisioningStatus whatsappStatus;

    @Column(name = "whatsapp_instance_name")
    private String whatsappInstanceName;

    @Column(name = "whatsapp_setup_at")
    private Instant whatsappSetupAt;

    @Column(name = "onboarding_dismissed_at")
    private Instant onboardingDismissedAt;

    @Column(name = "whatsapp_ai_enabled", nullable = false)
    private boolean whatsappAiEnabled = true;

    @Column(name = "instagram_ai_enabled", nullable = false)
    private boolean instagramAiEnabled = true;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @jakarta.persistence.Version
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Transient
    private boolean isNew = true;

    // --- PERSISTABLE IMPLEMENTATION ---

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    // --- GETTERS & SETTERS ---

    public void setId(UUID id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    public String getGoogleSubject() { return googleSubject; }
    public void setGoogleSubject(String googleSubject) { this.googleSubject = googleSubject; }

    public boolean isPhoneCompletionRequired() {
        return googleSubject != null
                && !PhoneNumberUtils.isValid(PhoneNumberUtils.normalize(personalPhone));
    }

    public String getPersonalPhone() { return personalPhone; }
    public void setPersonalPhone(String personalPhone) { this.personalPhone = personalPhone; }

    public String getPhoneNumber() { return personalPhone; }

    public String getCustomPrompt() { return customPrompt; }
    public void setCustomPrompt(String customPrompt) { this.customPrompt = customPrompt; }

    public Integer getMaxDiscountPercent() { return maxDiscountPercent; }
    public void setMaxDiscountPercent(Integer maxDiscountPercent) { this.maxDiscountPercent = maxDiscountPercent; }

    public String getStudioConfigJson() { return studioConfigJson; }
    public void setStudioConfigJson(String studioConfigJson) { this.studioConfigJson = studioConfigJson; }

    public SellerPlan getPlan() { return plan; }
    public void setPlan(SellerPlan plan) { this.plan = plan; }

    public AuthDTOs.WhatsAppProvisioningStatus getWhatsAppStatus() { return whatsappStatus; }
    public void setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus whatsappStatus) { this.whatsappStatus = whatsappStatus; }

    public String getWhatsAppInstanceName() { return whatsappInstanceName; }
    public void setWhatsAppInstanceName(String whatsappInstanceName) { this.whatsappInstanceName = whatsappInstanceName; }

    public Instant getWhatsAppSetupAt() { return whatsappSetupAt; }
    public void setWhatsAppSetupAt(Instant whatsappSetupAt) { this.whatsappSetupAt = whatsappSetupAt; }

    public Instant getOnboardingDismissedAt() { return onboardingDismissedAt; }
    public void setOnboardingDismissedAt(Instant onboardingDismissedAt) { this.onboardingDismissedAt = onboardingDismissedAt; }

    public boolean isWhatsappAiEnabled() { return whatsappAiEnabled; }
    public void setWhatsappAiEnabled(boolean whatsappAiEnabled) { this.whatsappAiEnabled = whatsappAiEnabled; }

    public boolean isInstagramAiEnabled() { return instagramAiEnabled; }
    public void setInstagramAiEnabled(boolean instagramAiEnabled) { this.instagramAiEnabled = instagramAiEnabled; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
}
