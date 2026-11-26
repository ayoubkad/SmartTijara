package com.smarttijara.auth;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.JwtUtils;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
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
    private static final String WHATSAPP_PROVISIONING_FAILED_MESSAGE =
            "We couldn't set up WhatsApp right now. Please try again.";
    private static final String QR_EXPIRED_MESSAGE =
            "Le code QR a expiré. Veuillez en générer un nouveau pour poursuivre la connexion.";
    private static final String REGISTRATION_ACCEPTED_MESSAGE =
            "Registration completed successfully. The QR code will be generated later.";
    private static final String LOGIN_BAD_CREDENTIALS_MESSAGE = "Invalid email or password.";
    private static final String DASHBOARD_REDIRECT = "/dashboard";
    private static final String ONBOARDING_REDIRECT = "/auth/onboarding";
    private static final String PHONE_COMPLETION_REDIRECT = "/auth/phone";
    private static final String EMAIL_ALREADY_EXISTS_REASON = "EMAIL_ALREADY_EXISTS";
    private static final java.time.Duration ABANDONED_ONBOARDING_TTL = java.time.Duration.ofDays(7);
    private final SellerRepository sellerRepository;
    private final SellerPersistenceService sellerPersistenceService;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;
    private final WhatsAppProvisioningService whatsAppProvisioningService;
    private final EvolutionOnboardingClient evolutionOnboardingClient;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    private final StringRedisTemplate redisTemplate;
    private final RateLimitProperties rateLimitProperties;

    public AuthDTOs.RegisterResponse register(AuthDTOs.RegisterRequest request) {
        String normalizedEmail = normalizeEmail(request.email());

        UUID sellerId = UUID.randomUUID();
        String instanceName = INSTANCE_PREFIX + sellerId;
        String name = request.name().trim();
        String statusKey = WHATSAPP_STATUS_KEY_PREFIX + sellerId;
        String qrKey = WHATSAPP_QR_KEY_PREFIX + sellerId;
        String errorKey = WHATSAPP_ERROR_KEY_PREFIX + sellerId;

        Seller seller;
        try {
            seller = sellerPersistenceService.createOrUpdateOnboardingState(
                    sellerId, name, normalizedEmail, request.password(), request.personalPhone(), instanceName);
        } catch (org.springframework.web.server.ResponseStatusException ex) {
            throw ex;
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

        return new AuthDTOs.RegisterResponse(
                token,
                seller.getId(),
                seller.getName(),
                null,
                AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING,
                REGISTRATION_ACCEPTED_MESSAGE
        );
    }

    public AuthDTOs.AuthResponse login(AuthDTOs.LoginRequest request) {
        String email = normalizeEmail(request.email());
        Seller seller = sellerRepository.findByEmail(email)
                .orElseThrow(() -> new BadCredentialsException(LOGIN_BAD_CREDENTIALS_MESSAGE));

        if (!StringUtils.hasText(seller.getPassword())
                || !passwordEncoder.matches(request.password(), seller.getPassword())) {
            throw new BadCredentialsException(LOGIN_BAD_CREDENTIALS_MESSAGE);
        }

        return authenticateSeller(seller);
    }

    /** Password login and validated Google identity both issue the same SmartTijara JWT. */
    public AuthDTOs.AuthResponse authenticateSeller(Seller seller) {
        String token = jwtUtils.generateToken(seller.getId(), seller.getName(), Set.of(DEFAULT_ROLE));
        return authenticatedResponse(seller, token);
    }

    private AuthDTOs.AuthResponse authenticatedResponse(Seller seller, String token) {
        if (seller.getGoogleSubject() != null) {
            // Registration normally fills these keys. Google creation uses the
            // same seller/event path and retains its domain values on sign-in.
            redisTemplate.opsForValue().set(SELLER_NAME_KEY_PREFIX + seller.getId(), seller.getName());
            if (StringUtils.hasText(seller.getWhatsAppInstanceName())) {
                redisTemplate.opsForValue().set("smarttijara:wa:instance:" + seller.getId(), seller.getWhatsAppInstanceName());
            }
        }
        if (seller.isPhoneCompletionRequired()) {
            return AuthDTOs.AuthResponse.afterLogin(token, seller, PHONE_COMPLETION_REDIRECT);
        }

        if (seller.getWhatsAppStatus() != AuthDTOs.WhatsAppProvisioningStatus.READY) {
            AuthDTOs.WhatsAppProvisioningStatus status = seller.getWhatsAppStatus();
            if (status != null) {
                redisTemplate.opsForValue().set(WHATSAPP_STATUS_KEY_PREFIX + seller.getId(), status.name());
            }
            boolean integrationUnavailable = status == AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED
                    || status == AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL
                    || seller.getWhatsAppSetupAt() != null
                    || seller.getOnboardingDismissedAt() != null;
            return AuthDTOs.AuthResponse.afterLogin(token, seller,
                    integrationUnavailable ? DASHBOARD_REDIRECT : ONBOARDING_REDIRECT);
        }

        return AuthDTOs.AuthResponse.afterLogin(token, seller, DASHBOARD_REDIRECT);
    }

    /** Revokes an active JWT on logout so captured tokens cannot be replayed for their remaining TTL. */
    public void revokeSessionToken(String currentToken) {
        if (StringUtils.hasText(currentToken)) {
            jwtUtils.revokeToken(currentToken);
        }
    }

    /** Reads authenticated state without extending the validated JWT's original lifetime. */
    public AuthDTOs.AuthResponse getSession(UUID sellerId, String currentToken) {
        if (!StringUtils.hasText(currentToken)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required."));
        return authenticatedResponse(seller, currentToken);
    }

    public AuthDTOs.ProfileResponse getProfile(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        return AuthDTOs.ProfileResponse.fromEntity(seller);
    }

    @Transactional
    public AuthDTOs.ProfileResponse completePersonalPhone(UUID sellerId, String submittedPhone) {
        String normalizedPhone = PhoneNumberUtils.normalize(submittedPhone);
        if (!PhoneNumberUtils.isValid(normalizedPhone)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_PERSONAL_PHONE");
        }

        Seller seller = sellerRepository.findByIdForUpdate(sellerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required."));
        if (seller.getGoogleSubject() == null) {
            // Legacy profile changes retain their existing current-password policy.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "PROFILE_COMPLETION_NOT_REQUIRED");
        }
        if (PhoneNumberUtils.isValid(PhoneNumberUtils.normalize(seller.getPersonalPhone()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "PERSONAL_PHONE_ALREADY_COMPLETED");
        }

        seller.setPersonalPhone(normalizedPhone);
        Seller saved = sellerRepository.saveAndFlush(seller);
        return AuthDTOs.ProfileResponse.fromEntity(saved);
    }

    public void dismissOnboarding(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Seller not found."));
        seller.setOnboardingDismissedAt(java.time.Instant.now());
        sellerRepository.save(seller);
    }

    public AuthDTOs.ProfileResponse updateProfile(UUID sellerId, AuthDTOs.UpdateProfileRequest request) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));

        String newNormalizedPhone = PhoneNumberUtils.normalize(request.personalPhone());
        String currentPhone = seller.getPersonalPhone();
        // A missing value is still a modification when a number already exists.
        // Otherwise an attacker with a stolen session could clear the phone number
        // without supplying the current password.
        boolean isPhoneModified = !Objects.equals(newNormalizedPhone, currentPhone);

        boolean hasPassword = StringUtils.hasText(seller.getPassword());
        if (isPhoneModified) {
            if (hasPassword) {
                if (!StringUtils.hasText(request.currentPassword())
                        || !passwordEncoder.matches(request.currentPassword(), seller.getPassword())) {
                    throw new InvalidLoginPasswordException();
                }
            } else if (seller.getGoogleSubject() != null) {
                // Google-only accounts have no local password, but must never clear a completed phone.
                if (!PhoneNumberUtils.isValid(newNormalizedPhone)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_PERSONAL_PHONE");
                }
            } else {
                throw new InvalidLoginPasswordException();
            }
        } else if (StringUtils.hasText(request.currentPassword())
                && (!hasPassword || !passwordEncoder.matches(request.currentPassword(), seller.getPassword()))) {
            throw new InvalidLoginPasswordException();
        }

        seller.setName(request.name().trim());
        seller.setPersonalPhone(newNormalizedPhone);

        Seller saved = sellerRepository.save(seller);

        // Consistency: Invalidate cache rather than overwrite (safer)
        redisTemplate.delete(SELLER_NAME_KEY_PREFIX + sellerId);

        return AuthDTOs.ProfileResponse.fromEntity(saved);
    }

    @Transactional
    public AuthDTOs.ProfileResponse toggleChannelAi(UUID sellerId, String channel, boolean enabled) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Seller not found"));
        if ("WHATSAPP".equalsIgnoreCase(channel)) {
            seller.setWhatsappAiEnabled(enabled);
            log.info("event=CHANNEL_AI_TOGGLED channel=WHATSAPP seller_id={} enabled={}", sellerId, enabled);
        } else if ("INSTAGRAM".equalsIgnoreCase(channel)) {
            seller.setInstagramAiEnabled(enabled);
            log.info("event=CHANNEL_AI_TOGGLED channel=INSTAGRAM seller_id={} enabled={}", sellerId, enabled);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported channel: " + channel);
        }
        Seller saved = sellerRepository.save(seller);
        return AuthDTOs.ProfileResponse.fromEntity(saved);
    }

    public AuthDTOs.WhatsAppConnectionResponse disconnectWhatsApp(UUID sellerId) {
        // This separate service transaction commits intention before provider I/O/webhooks.
        Seller seller = sellerPersistenceService.markSellerManuallyDisconnected(sellerId);
        String instanceName = StringUtils.hasText(seller.getWhatsAppInstanceName())
                ? seller.getWhatsAppInstanceName() : INSTANCE_PREFIX + sellerId;
        boolean providerDisconnected = evolutionOnboardingClient.logoutInstance(instanceName);
        return new AuthDTOs.WhatsAppConnectionResponse(
                AuthDTOs.WhatsAppProvisioningStatus.DISCONNECTED_MANUAL,
                seller.getWhatsAppSetupAt(),
                providerDisconnected,
                providerDisconnected ? null
                        : "Votre choix a été enregistré, mais WhatsApp n’a pas confirmé la déconnexion. Réessayez."
        );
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
        if (isOnboardingAwaitingScan(status) && isOnboardingTimedOut(sellerId, status, qrCodeBase64)) {
            // The persistence service only expires non-connected rows. This is
            // important when a connection.update webhook wins the race at the
            // same instant as the timeout check.
            if (sellerPersistenceService.markOnboardingExpired(sellerId)) {
                status = AuthDTOs.WhatsAppProvisioningStatus.EXPIRED;
                qrCodeBase64 = null;
            } else {
                status = sellerRepository.findById(sellerId)
                        .map(Seller::getWhatsAppStatus)
                        .orElse(status);
                if (status == AuthDTOs.WhatsAppProvisioningStatus.READY) {
                    qrCodeBase64 = null;
                }
            }
        }

        String errorMessage = null;
        if (status == AuthDTOs.WhatsAppProvisioningStatus.READY) {
            qrCodeBase64 = null;
        } else if (status == AuthDTOs.WhatsAppProvisioningStatus.EXPIRED) {
            qrCodeBase64 = null;
            errorMessage = QR_EXPIRED_MESSAGE;
        } else if (status == AuthDTOs.WhatsAppProvisioningStatus.FAILED) {
            // Do not surface provider / transport values retained by older Redis
            // entries. The public contract only ever receives this safe text.
            errorMessage = WHATSAPP_PROVISIONING_FAILED_MESSAGE;
        }

        return new AuthDTOs.WhatsAppOnboardingResponse(
                toPublicOnboardingStatus(status),
                toDataUri(qrCodeBase64),
                errorMessage
        );
    }

    public AuthDTOs.WhatsAppOnboardingResponse retryWhatsAppProvisioning(UUID sellerId) {
        // ── 1. Check DB onboarding status first ──
        Seller seller = sellerRepository.findById(sellerId).orElse(null);
        if (seller != null && seller.getWhatsAppStatus() == AuthDTOs.WhatsAppProvisioningStatus.READY) {
            log.info("Seller is already CONNECTED/READY in DB, returning CONNECTED for retry sellerId={}", sellerId);
            return new AuthDTOs.WhatsAppOnboardingResponse(
                    AuthDTOs.WhatsAppOnboardingStatus.CONNECTED,
                    null,
                    null
            );
        }

        // An explicit retry is the only operation allowed to clear persisted manual intention.
        sellerPersistenceService.reconnectDisconnectedSeller(sellerId);

        // ── 2. Fallback: Query Evolution API directly ──
        String instanceName = INSTANCE_PREFIX + sellerId;
        if (evolutionOnboardingClient.isInstanceConnected(instanceName)) {
            log.info("Evolution API reports instance is CONNECTED. Syncing DB to READY sellerId={}", sellerId);
            if (sellerPersistenceService.activateSellerOnboarding(sellerId, instanceName)) {
                whatsAppRedisStatePublisher.markConnected(sellerId);
            }
            return new AuthDTOs.WhatsAppOnboardingResponse(
                    AuthDTOs.WhatsAppOnboardingStatus.CONNECTED,
                    null,
                    null
            );
        }

        // A newer logout during provider I/O must win over this already-started retry.
        if (sellerPersistenceService.isManuallyDisconnected(sellerId)) {
            return getWhatsAppOnboarding(sellerId);
        }

        if (!whatsAppRedisStatePublisher.resetForRetryUnlessReady(sellerId)) {
            return getWhatsAppOnboarding(sellerId);
        }

        try {
            sellerPersistenceService.resetOnboarding(sellerId);
            // A retry must return the new QR in this response when Evolution is
            // reachable. Running it synchronously avoids a stale-code race in
            // the browser while preserving the distributed provisioning lock.
            whatsAppProvisioningService.retrySellerInstance(sellerId, instanceName);
        } catch (RuntimeException provisioningStartError) {
            log.error("Could not start WhatsApp provisioning retry sellerId={}", sellerId, provisioningStartError);
            whatsAppRedisStatePublisher.markFailedUnlessReady(sellerId, WHATSAPP_PROVISIONING_FAILED_MESSAGE);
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
        return seller.getWhatsAppSetupAt() == null
                && (status == AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING
                    || status == AuthDTOs.WhatsAppProvisioningStatus.PENDING
                    || status == AuthDTOs.WhatsAppProvisioningStatus.PROVISIONING
                    || status == AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN
                    || status == AuthDTOs.WhatsAppProvisioningStatus.EXPIRED
                    || status == AuthDTOs.WhatsAppProvisioningStatus.FAILED);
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

    private boolean isOnboardingTimedOut(
            UUID sellerId,
            AuthDTOs.WhatsAppProvisioningStatus status,
            String qrCodeBase64
    ) {
        java.util.Optional<java.time.Instant> startedAt = whatsAppRedisStatePublisher.getOnboardingStartedAt(sellerId);
        if (startedAt.isPresent()) {
            return java.time.Duration.between(startedAt.get(), java.time.Instant.now()).compareTo(java.time.Duration.ofSeconds(60)) >= 0;
        }

        // A QR-ready state without its payload cannot be scanned. Treat it as
        // expired so the merchant gets a single explicit recovery action rather
        // than an infinite loading spinner after Redis eviction/restart.
        return status == AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN
                && !StringUtils.hasText(qrCodeBase64);
    }

    private static boolean isOnboardingAwaitingScan(AuthDTOs.WhatsAppProvisioningStatus status) {
        return status == AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING
                || status == AuthDTOs.WhatsAppProvisioningStatus.PENDING
                || status == AuthDTOs.WhatsAppProvisioningStatus.PROVISIONING
                || status == AuthDTOs.WhatsAppProvisioningStatus.AWAITING_SCAN;
    }

    private static AuthDTOs.WhatsAppOnboardingStatus toPublicOnboardingStatus(
            AuthDTOs.WhatsAppProvisioningStatus status
    ) {
        if (status == null) {
            return AuthDTOs.WhatsAppOnboardingStatus.INITIALIZING;
        }
        return switch (status) {
            case READY -> AuthDTOs.WhatsAppOnboardingStatus.CONNECTED;
            case AWAITING_SCAN -> AuthDTOs.WhatsAppOnboardingStatus.QR_READY;
            case EXPIRED, DISCONNECTED, DISCONNECTED_MANUAL -> AuthDTOs.WhatsAppOnboardingStatus.EXPIRED;
            case FAILED -> AuthDTOs.WhatsAppOnboardingStatus.FAILED;
            case PENDING_ONBOARDING, PENDING, PROVISIONING -> AuthDTOs.WhatsAppOnboardingStatus.INITIALIZING;
        };
    }

    private static String toDataUri(String qrCodeBase64) {
        if (!StringUtils.hasText(qrCodeBase64)) {
            return null;
        }
        String trimmed = qrCodeBase64.trim();
        return trimmed.startsWith("data:image/") ? trimmed : "data:image/png;base64," + trimmed;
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
