package com.smarttijara.auth;

import com.smarttijara.instagram.SellerIntegrationStore;
import com.smarttijara.security.JwtUtils;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/** Resolves validated GOOGLE identity into the existing seller model. */
@Service
public class GoogleIdentityService {

    public static final String PROVIDER = "GOOGLE";
    private static final int MAX_RESOLUTION_ATTEMPTS = 2;

    private final SellerRepository sellerRepository;
    private final SellerPersistenceService sellerPersistenceService;
    private final TransactionTemplate transactionTemplate;
    @Nullable
    private final SellerIntegrationStore sellerIntegrationStore;
    @Nullable
    private final JwtUtils jwtUtils;

    public GoogleIdentityService(SellerRepository sellerRepository,
            SellerPersistenceService sellerPersistenceService, PlatformTransactionManager transactionManager) {
        this(sellerRepository, sellerPersistenceService, transactionManager, null, null);
    }

    @Autowired
    public GoogleIdentityService(SellerRepository sellerRepository,
            SellerPersistenceService sellerPersistenceService,
            PlatformTransactionManager transactionManager,
            @Nullable SellerIntegrationStore sellerIntegrationStore,
            @Nullable JwtUtils jwtUtils) {
        this.sellerRepository = sellerRepository;
        this.sellerPersistenceService = sellerPersistenceService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.sellerIntegrationStore = sellerIntegrationStore;
        this.jwtUtils = jwtUtils;
    }

    /**
     * Accepts only the allowlisted OIDC identity values. Additional provider profile
     * data is deliberately unavailable to account creation and linking.
     */
    public Seller resolve(String subject, String email, boolean emailVerified, String name) {
        if (!StringUtils.hasText(subject) || subject.length() > 255 || !subject.equals(subject.trim())) {
            throw new GoogleIdentityException("invalid_identity");
        }

        for (int attempt = 0; attempt < MAX_RESOLUTION_ATTEMPTS; attempt++) {
            try {
                return transactionTemplate.execute(status -> resolveInTransaction(subject, email, emailVerified, name));
            } catch (DataIntegrityViolationException race) {
                // A concurrent insert/link may have won either unique constraint.
                // The failed transaction has ended before we reload the winner.
                if (attempt + 1 == MAX_RESOLUTION_ATTEMPTS) {
                    throw new GoogleIdentityException("linking_conflict");
                }
            }
        }
        throw new GoogleIdentityException("linking_conflict");
    }

    private Seller resolveInTransaction(String subject, String email, boolean emailVerified, String name) {
        Seller linkedSeller = sellerRepository.findByGoogleSubject(subject).orElse(null);
        if (linkedSeller != null) {
            return linkedSeller;
        }
        if (!emailVerified) {
            throw new GoogleIdentityException("email_not_verified");
        }

        String normalizedEmail = normalizeVerifiedEmail(email);
        Seller existingSeller = sellerRepository.findByEmailForUpdate(normalizedEmail).orElse(null);
        if (existingSeller != null) {
            if (existingSeller.getGoogleSubject() != null && !subject.equals(existingSeller.getGoogleSubject())) {
                throw new GoogleIdentityException("linking_conflict");
            }
            if (hasEstablishedBusinessOwnership(existingSeller)) {
                // Established accounts with active/historical channel connections require
                // explicit authenticated linking rather than silent unauthenticated merge.
                throw new GoogleIdentityException("linking_conflict");
            }
            // Prevent pre-account takeover: password registration does not verify email
            // ownership, whereas Google OIDC cryptographically proves email_verified=true.
            // Supersede and wipe unverified pre-seeded credentials/phone and revoke prior tokens.
            existingSeller.setPassword(null);
            existingSeller.setPersonalPhone(null);
            existingSeller.setOnboardingDismissedAt(null);
            existingSeller.setName(displayName(name, normalizedEmail));
            existingSeller.setGoogleSubject(subject);
            Seller saved = sellerRepository.saveAndFlush(existingSeller);
            revokePriorSessionsAfterCommit(saved.getId());
            return saved;
        }

        UUID sellerId = UUID.randomUUID();
        return sellerPersistenceService.createGoogleSeller(sellerId, displayName(name, normalizedEmail),
                normalizedEmail, subject, "smarttijara-" + sellerId);
    }

    private boolean hasEstablishedBusinessOwnership(Seller seller) {
        AuthDTOs.WhatsAppProvisioningStatus waStatus = seller.getWhatsAppStatus();
        if (seller.getWhatsAppSetupAt() != null
                || waStatus == AuthDTOs.WhatsAppProvisioningStatus.READY
                || waStatus == AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED
                || waStatus == AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL) {
            return true;
        }
        return sellerIntegrationStore != null && sellerIntegrationStore.seller(seller.getId()).isPresent();
    }

    private void revokePriorSessionsAfterCommit(UUID sellerId) {
        if (jwtUtils == null || sellerId == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    jwtUtils.revokeAllSellerTokens(sellerId);
                }
            });
        } else {
            jwtUtils.revokeAllSellerTokens(sellerId);
        }
    }

    private static String normalizeVerifiedEmail(String email) {
        if (!StringUtils.hasText(email)) {
            throw new GoogleIdentityException("invalid_identity");
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        int separator = normalized.lastIndexOf('@');
        if (normalized.length() > 320 || separator <= 0 || separator == normalized.length() - 1) {
            throw new GoogleIdentityException("invalid_identity");
        }
        return normalized;
    }

    private static String displayName(String name, String email) {
        String displayName = StringUtils.hasText(name) ? name.trim() : email.substring(0, email.indexOf('@'));
        return displayName.substring(0, Math.min(displayName.length(), 255));
    }

    public static final class GoogleIdentityException extends RuntimeException {
        private final String category;

        public GoogleIdentityException(String category) {
            super("Google authentication could not be completed.");
            this.category = category;
        }

        public String category() {
            return category;
        }
    }
}
