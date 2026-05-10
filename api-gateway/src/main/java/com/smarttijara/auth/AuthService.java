package com.smarttijara.auth;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.JwtUtils;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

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
    private static final String REGISTRATION_ACCEPTED_MESSAGE =
            "Registration completed successfully. The QR code will be generated later.";
    private final SellerRepository sellerRepository;
    private final SellerPersistenceService sellerPersistenceService;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;
    private final WhatsAppProvisioningService whatsAppProvisioningService;
    private final StringRedisTemplate redisTemplate;
    private final RateLimitProperties rateLimitProperties;

    public AuthDTOs.RegisterResponse register(AuthDTOs.RegisterRequest request) {
        String email = normalizeEmail(request.email());
        if (sellerRepository.existsByEmail(email)) {
            throw new SellerAlreadyExistsException(email);
        }

        UUID sellerId = UUID.randomUUID();
        String instanceName = INSTANCE_PREFIX + sellerId;
        String name = request.name().trim();
        String statusKey = WHATSAPP_STATUS_KEY_PREFIX + sellerId;
        String qrKey = WHATSAPP_QR_KEY_PREFIX + sellerId;
        String errorKey = WHATSAPP_ERROR_KEY_PREFIX + sellerId;

        Seller seller;
        try {
            seller = sellerPersistenceService.createSeller(sellerId, name, email, request.password(), request.personalPhone());
        } catch (DataIntegrityViolationException uniqueViolation) {
            throw new SellerAlreadyExistsException(email);
        } catch (DataAccessException dbError) {
            throw new RegistrationFailedException("Registration failed while saving seller.", dbError);
        }

        String token;
        try {
            redisTemplate.opsForValue().set(
                    PLAN_KEY_PREFIX + sellerId, "FREE", rateLimitProperties.planCacheTtl());
            redisTemplate.opsForValue().set(SELLER_NAME_KEY_PREFIX + sellerId, name);
            redisTemplate.opsForValue().set(statusKey, AuthDTOs.WhatsAppProvisioningStatus.PENDING.name());
            redisTemplate.delete(List.of(qrKey, errorKey));

            token = jwtUtils.generateToken(seller.getId(), seller.getName(), Set.of(DEFAULT_ROLE));
        } catch (RuntimeException registrationStateError) {
            log.error("Registration setup failed sellerId={}, rolling back seller", sellerId, registrationStateError);
            compensateRegistrationSetup(sellerId);
            throw new RegistrationFailedException("Failed to complete registration.", registrationStateError);
        }

        AuthDTOs.WhatsAppProvisioningStatus provisioningStatus = AuthDTOs.WhatsAppProvisioningStatus.PENDING;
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
                .orElseThrow(UnknownLoginAccountException::new);

        if (!passwordEncoder.matches(request.password(), seller.getPassword())) {
            throw new InvalidLoginPasswordException();
        }

        String token = jwtUtils.generateToken(seller.getId(), seller.getName(), Set.of(DEFAULT_ROLE));
        return new AuthDTOs.AuthResponse(token, seller.getId(), seller.getName());
    }

    public AuthDTOs.ProfileResponse getProfile(UUID sellerId) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));
        return AuthDTOs.ProfileResponse.fromEntity(seller);
    }

    public AuthDTOs.ProfileResponse updateProfile(UUID sellerId, AuthDTOs.UpdateProfileRequest request) {
        Seller seller = sellerRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller not found"));

        // Security: Verify current password for critical changes
        if (StringUtils.hasText(request.currentPassword())) {
            if (!passwordEncoder.matches(request.currentPassword(), seller.getPassword())) {
                throw new InvalidLoginPasswordException(); // Reusing existing exception
            }
        } else if (StringUtils.hasText(request.personalPhone()) && !request.personalPhone().equals(seller.getPersonalPhone())) {
            // For now, if they change the phone, we could force the password. 
            // Optional: throw new RuntimeException("Password required to change notification phone.");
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
        AuthDTOs.WhatsAppProvisioningStatus status = parseWhatsAppStatus(statusValue);

        String qrCodeBase64 = redisTemplate.opsForValue().get(WHATSAPP_QR_KEY_PREFIX + sellerId);
        if (status == AuthDTOs.WhatsAppProvisioningStatus.READY && !StringUtils.hasText(qrCodeBase64)) {
            status = AuthDTOs.WhatsAppProvisioningStatus.PROVISIONING;
        }

        String detail = null;
        if (status == AuthDTOs.WhatsAppProvisioningStatus.FAILED) {
            detail = redisTemplate.opsForValue().get(WHATSAPP_ERROR_KEY_PREFIX + sellerId);
        }

        return new AuthDTOs.WhatsAppOnboardingResponse(status, qrCodeBase64, detail);
    }

    public AuthDTOs.WhatsAppOnboardingResponse retryWhatsAppProvisioning(UUID sellerId) {
        String statusKey = WHATSAPP_STATUS_KEY_PREFIX + sellerId;
        redisTemplate.opsForValue().set(statusKey, AuthDTOs.WhatsAppProvisioningStatus.PENDING.name());
        redisTemplate.delete(List.of(
                WHATSAPP_QR_KEY_PREFIX + sellerId,
                WHATSAPP_ERROR_KEY_PREFIX + sellerId
        ));

        try {
            whatsAppProvisioningService.provisionSellerInstance(sellerId, INSTANCE_PREFIX + sellerId);
        } catch (RuntimeException provisioningStartError) {
            log.error("Could not start WhatsApp provisioning retry sellerId={}", sellerId, provisioningStartError);
            redisTemplate.opsForValue().set(statusKey, AuthDTOs.WhatsAppProvisioningStatus.FAILED.name());
            redisTemplate.opsForValue().set(WHATSAPP_ERROR_KEY_PREFIX + sellerId, PROVISIONING_START_FAILED_MESSAGE);
        }

        return getWhatsAppOnboarding(sellerId);
    }

    private void compensateRegistrationSetup(UUID sellerId) {
        try {
            sellerPersistenceService.deleteSeller(sellerId);
        } catch (Exception ex) {
            log.error("CRITICAL: compensation failed to delete seller={} — manual cleanup required", sellerId, ex);
        }
        try {
            redisTemplate.delete(List.of(
                    PLAN_KEY_PREFIX + sellerId,
                    SELLER_NAME_KEY_PREFIX + sellerId,
                    WHATSAPP_STATUS_KEY_PREFIX + sellerId,
                    WHATSAPP_QR_KEY_PREFIX + sellerId,
                    WHATSAPP_ERROR_KEY_PREFIX + sellerId
            ));
        } catch (Exception ex) {
            log.error("Compensation: Redis cleanup failed sellerId={}", sellerId, ex);
        }
    }

    private static AuthDTOs.WhatsAppProvisioningStatus parseWhatsAppStatus(String value) {
        if (!StringUtils.hasText(value)) {
            return AuthDTOs.WhatsAppProvisioningStatus.PENDING;
        }
        try {
            return AuthDTOs.WhatsAppProvisioningStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return AuthDTOs.WhatsAppProvisioningStatus.PENDING;
        }
    }

    private static String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return email;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
