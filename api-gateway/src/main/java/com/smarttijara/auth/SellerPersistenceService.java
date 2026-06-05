package com.smarttijara.auth;

import com.smarttijara.common.PhoneNormalizer;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SellerPersistenceService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SellerPersistenceService.class);

    private final SellerRepository sellerRepository;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public Seller createSeller(UUID id, String name, String email, String rawPassword, String personalPhone, String whatsappInstanceName) {
        Seller seller = new Seller();
        seller.setId(id);
        seller.setName(name);
        seller.setEmail(email);
        seller.setPassword(passwordEncoder.encode(rawPassword));
        seller.setPersonalPhone(PhoneNormalizer.normalizeMoroccan(personalPhone));
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        seller.setWhatsAppInstanceName(whatsappInstanceName);
        seller.setWhatsAppSetupAt(null);
        return sellerRepository.saveAndFlush(seller);
    }

    @Transactional
    public void deleteSeller(UUID id) {
        sellerRepository.deleteById(id);
    }

    /**
     * Activates a seller's onboarding by transitioning their status from PENDING_ONBOARDING to READY.
     * This method is intentionally non-blocking and single-attempt.
     * Retry logic is handled asynchronously by the caller (MessageProcessingService)
     * to avoid thread starvation under high concurrency.
     *
     * @return true if the seller was found and activated, false if not found or already activated
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean activateSellerOnboarding(UUID sellerId, String instanceName) {
        Seller seller = sellerRepository.findById(sellerId).orElse(null);
        if (seller == null) {
            return false; // Seller row not yet committed — caller should schedule async retry
        }
        
        if (seller.getWhatsAppStatus() == AuthDTOs.WhatsAppProvisioningStatus.READY) {
            return true;
        }

        AuthDTOs.WhatsAppProvisioningStatus previousStatus = seller.getWhatsAppStatus();
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        seller.setWhatsAppSetupAt(java.time.Instant.now());
        sellerRepository.saveAndFlush(seller);
        log.info("Seller WhatsApp onboarding activated sellerId={} previousStatus={}", sellerId, previousStatus);
        return true;
    }

    /**
     * Resets a seller's WhatsApp onboarding state back to PENDING_ONBOARDING.
     * Used when a seller re-attempts registration after a browser crash or network loss
     * during the QR scan phase.
     */
    @Transactional
    public void resetOnboarding(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId).orElse(null);
        if (seller == null) {
            return;
        }
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
        seller.setWhatsAppSetupAt(null);
        sellerRepository.saveAndFlush(seller);
    }
}