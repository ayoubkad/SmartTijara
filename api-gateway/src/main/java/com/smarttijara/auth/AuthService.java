package com.smarttijara.auth;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.JwtUtils;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AuthService.class);

    private static final String SELLER_NAME_KEY_PREFIX = "smarttijara:seller:name:";
    private static final String PLAN_KEY_PREFIX = "smarttijara:ratelimit:plan:";
    private static final String WHATSAPP_STATUS_KEY_PREFIX = "smarttijara:wa:status:";
    private static final String WHATSAPP_QR_KEY_PREFIX = "smarttijara:wa:qr:";
    private static final String WHATSAPP_ERROR_KEY_PREFIX = "smarttijara:wa:error:";
    private static final String INSTANCE_PREFIX = "smarttijara-";
    private static final String DEFAULT_ROLE = "SELLER";
    private static final String PROVISIONING_START_FAILED_MESSAGE = "Failed to start WhatsApp provisioning.";
    private static final String QR_EXPIRED_MESSAGE = "Your WhatsApp QR code has expired. Please retry.";
    private static final String WHATSAPP_DISCONNECTED_MESSAGE = "WhatsApp is disconnected. Please retry setup.";
    private static final String REGISTRATION_ACCEPTED_MESSAGE =
            "Registration completed successfully. The QR code will be generated later.";
    private static final String LOGIN_BAD_CREDENTIALS_MESSAGE = "Invalid email or password.";
    private static final String DASHBOARD_REDIRECT = "/dashboard";
    private static final String ONBOARDING_REDIRECT = "/auth/onboarding";
    private static final String EMAIL_ALREADY_EXISTS_REASON = "EMAIL_ALREADY_EXISTS";
    private static final java.time.Duration ABANDONED_ONBOARDING_TTL = java.time.Duration.ofDays(7);
    private final SellerRepository sellerRepository;
    private final SellerPersistenceService sellerPersistenceService;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;
    private final WhatsAppProvisioningService whatsAppProvisioningService;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    private final StringRedisTemplate redisTemplate;
    private final RateLimitProperties rateLimitProperties;

    @Transactional
    public AuthDTOs.RegisterResponse register(AuthDTOs.RegisterRequest request) {
        String normalizedEmail = normalizeEmail(request.email());

        if (sellerRepository.existsByEmail(normalizedEmail)) {
            var existingSeller = sellerRepository.findByEmailForUpdate(normalizedEmail).orElse(null);
            if (existingSeller != null
                    && isOnboardingIncomplete(existingSeller)
                    && isAbandoned(existingSeller)) {
                log.info("Cleaning up abandoned PENDING_ONBOARDING seller={} (created {})",
                        existingSeller.getId(), existingSeller.getCreatedAt());
                sellerPersistenceService.deleteSeller(existingSeller.getId());
                cleanupRedisForSeller(existingSeller.getId());
            } else {
                log.warn("Registration blocked: email already exists email={}", normalizedEmail);
                throw emailAlreadyExistsConflict();
            }
        }

        UUID sellerId = UUID.randomUUID();
        String instanceName = INSTANCE_PREFIX + sellerId;
        String name = request.name().trim();
        String statusKey = WHATSAPP_STATUS_KEY_PREFIX + sellerId;
        String qrKey = WHATSAPP_QR_KEY_PREFIX + sellerId;
        String errorKey = WHATSAPP_ERROR_KEY_PREFIX + sellerId;

        Seller seller;
        try {
            seller = sellerPersistenceService.createSeller(
                    sellerId, name, normalizedEmail, request.password(), request.personalPhone(), instanceName);
        } catch (DataIntegrityViolationException uniqueViolation) {
            throw emailAlreadyExistsConflict();
        } catch (DataAccessException dbError) {
            throw new RegistrationFailedException("Registration failed while saving seller.", dbError);
        }

        String token;
        try {
            redisTemplate.opsForValue().set(
                    PLAN_KEY_PREFIX + sellerId, "FREE", rateLimitProperties.planCacheTtl());
            redisTemplate.opsForValue().set(SELLER_NAME_KEY_PREFIX + sellerId, name);
            redisTemplate.opsForValue().set(statusKey, AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING.name());
            redisTemplate.opsForValue().set("smarttijara:wa:instance:" + sellerId, instanceName);
            redisTemplate.delete(List.of(qrKey, errorKey));

            token = jwtUtils.generateToken(seller.getId(), seller.getName(), Set.of(DEFAULT_ROLE));
        } catch (RuntimeException registrationStateError) {
            log.error("Registration setup failed sellerId={}, rolling back seller", sellerId, registrationStateError);
            compensateRegistrationSetup(sellerId);
            throw new RegistrationFailedException("Failed to complete registration.", registrationStateError);
        }

        AuthDTOs.WhatsAppProvisioningStatus provisioningStatus = AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING;
        try {
            whatsAppProvisioningService.provisionSellerInstance(sellerId, instanceName);
        } catch (RuntimeException provisioningStartError) {
            log.error("Could not start WhatsApp provisioning task sellerId={}", sellerId, provisioningStartError);
            redisTemplate.opsForValue().set(statusKey, AuthDTOs.WhatsAppProvisioningStatus.FAILED.name());
            redisTemplate.opsForValue().set(errorKey, PROVISIONING_START_FAILED_MESSAGE);
            provisioningStatus = AuthDTOs.WhatsAppProvisioningStatus.FAILED;
        }

        return new AuthDTOs.RegisterResponse(
                token,
                seller.getId(),
                seller.getName(),
                null,
                provisioningStatus,
                REGISTRATION_ACCEPTED_MESSAGE
        );
    }

    public AuthDTOs.AuthResponse login(AuthDTOs.LoginRequest request) {
        String email = normalizeEmail(request.email());
        Seller seller = sellerRepository.findByEmail(email)
                .orElseThrow(() -> new BadCredentialsException(LOGIN_BAD_CREDENTIALS_MESSAGE));

        if (!passwordEncoder.matches(request.password(), seller.getPassword())) {
            throw new BadCredentialsException(LOGIN_BAD_CREDENTIALS_MESSAGE);
        }

        String token = jwtUtils.generateToken(seller.getId(), seller.getName(), Set.of(DEFAULT_ROLE));

        if (seller.getWhatsAppStatus() != AuthDTOs.WhatsAppProvisioningStatus.READY) {
            AuthDTOs.WhatsAppProvisioningStatus status = seller.getWhatsAppStatus();
            if (status != null) {
                redisTemplate.opsForValue().set(WHATSAPP_STATUS_KEY_PREFIX + seller.getId(), status.name());
            }
            log.info("Login resume: seller={} status={} redirected to onboarding", seller.getId(), status);
            return AuthDTOs.AuthResponse.afterLogin(token, seller, ONBOARDING_REDIRECT);
        }

        return AuthDTOs.AuthResponse.afterLogin(token, seller, DASHBOARD_REDIRECT);
    }

    public AuthDTOs.ProfileResponse getProfile(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        return AuthDTOs.ProfileResponse.fromEntity(seller);
    }

    public AuthDTOs.ProfileResponse updateProfile(UUID sellerId, AuthDTOs.UpdateProfileRequest request) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));

        if (StringUtils.hasText(request.currentPassword())
                && !passwordEncoder.matches(request.currentPassword(), seller.getPassword())) {
            throw new InvalidLoginPasswordException();
        }

        seller.setName(request.name().trim());
        
        // Robustness: Normalize phone number before saving
        String normalizedPhone = PhoneNumberUtils.normalize(request.personalPhone());
        seller.setPersonalPhone(normalizedPhone);

        Seller saved = sellerRepository.save(seller);

        // Consistency: Invalidate cache rather than overwrite (safer)
        redisTemplate.delete(SELLER_NAME_KEY_PREFIX + sellerId);

        return AuthDTOs.ProfileResponse.fromEntity(saved);
    }

    public AuthDTOs.WhatsAppOnboardingResponse getWhatsAppOnboarding(UUID sellerId) {
        String statusValue = redisTemplate.opsForValue().get(WHATSAPP_STATUS_KEY_PREFIX + sellerId);
        AuthDTOs.WhatsAppProvisioningStatus status;
        if (StringUtils.hasText(statusValue)) {
            status = parseWhatsAppStatus(statusValue);
        } else {
            status = sellerRepository.findById(sellerId)
                    .map(Seller::getWhatsAppStatus)
                    .orElse(AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING);
            if (status == null) {
                status = AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING;
            }
            log.debug("Onboarding status cache miss sellerId={}, resolved from DB status={}", sellerId, status);
        }

        String qrCodeBase64 = redisTemplate.opsForValue().get(WHATSAPP_QR_KEY_PREFIX + sellerId);

        String detail = null;
        if (status == AuthDTOs.WhatsAppProvisioningStatus.READY) {
            qrCodeBase64 = null;
        } else if (status == AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN
                && !StringUtils.hasText(qrCodeBase64)) {
            // Fallback: if status is awaiting scan but QR expired in Redis,
            // we revert to PENDING_ONBOARDING to allow the next provisioning task or webhook to recover
            // without showing a terminal error to the user.
            status = AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING;
            detail = "Refreshing WhatsApp QR code...";
        } else if (status == AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED) {
            detail = WHATSAPP_DISCONNECTED_MESSAGE;
        } else if (status == AuthDTOs.WhatsAppProvisioningStatus.FAILED) {
            detail = redisTemplate.opsForValue().get(WHATSAPP_ERROR_KEY_PREFIX + sellerId);
        }

        return new AuthDTOs.WhatsAppOnboardingResponse(status, qrCodeBase64, detail);
    }

    public AuthDTOs.WhatsAppOnboardingResponse retryWhatsAppProvisioning(UUID sellerId) {
        if (!whatsAppRedisStatePublisher.resetForRetryUnlessReady(sellerId)) {
            return getWhatsAppOnboarding(sellerId);
        }

        try {
            whatsAppProvisioningService.provisionSellerInstance(sellerId, INSTANCE_PREFIX + sellerId);
        } catch (RuntimeException provisioningStartError) {
            log.error("Could not start WhatsApp provisioning retry sellerId={}", sellerId, provisioningStartError);
            whatsAppRedisStatePublisher.markFailedUnlessReady(sellerId, PROVISIONING_START_FAILED_MESSAGE);
        }

        return getWhatsAppOnboarding(sellerId);
    }

    private void compensateRegistrationSetup(UUID sellerId) {
        cleanupRedisForSeller(sellerId);
        try {
            sellerPersistenceService.deleteSeller(sellerId);
        } catch (Exception ex) {
            log.error("CRITICAL: compensation failed to delete seller={} — manual cleanup required", sellerId, ex);
        }
    }

    private void cleanupRedisForSeller(UUID sellerId) {
        try {
            redisTemplate.delete(List.of(
                    PLAN_KEY_PREFIX + sellerId,
                    SELLER_NAME_KEY_PREFIX + sellerId,
                    WHATSAPP_STATUS_KEY_PREFIX + sellerId,
                    WHATSAPP_QR_KEY_PREFIX + sellerId,
                    WHATSAPP_ERROR_KEY_PREFIX + sellerId,
                    "smarttijara:wa:instance:" + sellerId
            ));
        } catch (Exception ex) {
            log.error("Compensation: Redis cleanup failed sellerId={}", sellerId, ex);
        }
    }

    private static boolean isOnboardingIncomplete(Seller seller) {
        AuthDTOs.WhatsAppProvisioningStatus status = seller.getWhatsAppStatus();
        return status != null && status != AuthDTOs.WhatsAppProvisioningStatus.READY;
    }

    private static boolean isAbandoned(Seller seller) {
        if (seller.getCreatedAt() == null) {
            return false;
        }
        return java.time.Duration.between(seller.getCreatedAt(), java.time.Instant.now())
                .compareTo(ABANDONED_ONBOARDING_TTL) > 0;
    }

    private static AuthDTOs.WhatsAppProvisioningStatus parseWhatsAppStatus(String value) {
        if (!StringUtils.hasText(value)) {
            return AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING;
        }
        try {
            return AuthDTOs.WhatsAppProvisioningStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING;
        }
    }

    private static String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return email;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static ResponseStatusException emailAlreadyExistsConflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, EMAIL_ALREADY_EXISTS_REASON);
    }
}
