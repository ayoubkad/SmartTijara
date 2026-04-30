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
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final String SELLER_NAME_KEY_PREFIX = "smarttijara:seller:name:";
    private static final String PLAN_KEY_PREFIX = "smarttijara:ratelimit:plan:";
    private static final String INSTANCE_PREFIX = "smarttijara-";
    private static final String DEFAULT_ROLE = "SELLER";
    private static final String INVALID_CREDENTIALS_MESSAGE = "Invalid email or password.";

    private final SellerRepository sellerRepository;
    private final SellerPersistenceService sellerPersistenceService;
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;
    private final EvolutionOnboardingClient evolutionClient;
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

        // Step 1: persist seller in its own transaction
        Seller seller;
        try {
            seller = sellerPersistenceService.createSeller(sellerId, name, email, request.password());
        } catch (DataIntegrityViolationException uniqueViolation) {
            // TOCTOU race with existsByEmail check
            throw new SellerAlreadyExistsException(email);
        } catch (DataAccessException dbError) {
            throw new RegistrationFailedException("Registration failed while saving seller.", dbError);
        }

        // Step 2: provision WhatsApp instance (external, slow). Compensate on failure.
        String qrCode;
        try {
            qrCode = evolutionClient.createInstanceAndGetQr(instanceName);
        } catch (RuntimeException waError) {
            log.error("WhatsApp provisioning failed sellerId={}, rolling back seller", sellerId, waError);
            compensateSellerOnly(sellerId, instanceName);
            throw new RegistrationFailedException("WhatsApp provisioning failed.", waError);
        }

        // Step 3: persist Redis state. If any of these fail, compensate WA + DB.
        String token;
        try {
            redisTemplate.opsForValue().set(
                    PLAN_KEY_PREFIX + sellerId, "FREE", rateLimitProperties.planCacheTtl());
            redisTemplate.opsForValue().set(INSTANCE_KEY_PREFIX + sellerId, instanceName);
            redisTemplate.opsForValue().set(SELLER_NAME_KEY_PREFIX + sellerId, name);

            token = jwtUtils.generateToken(seller.getId(), seller.getName(), Set.of(DEFAULT_ROLE));
        } catch (RuntimeException postWaError) {
            log.error("Post-WA provisioning failed sellerId={}, rolling back fully", sellerId, postWaError);
            compensateFully(sellerId, instanceName);
            throw new RegistrationFailedException("Failed to complete registration.", postWaError);
        }

        return new AuthDTOs.RegisterResponse(token, seller.getId(), seller.getName(), qrCode);
    }

    public AuthDTOs.AuthResponse login(AuthDTOs.LoginRequest request) {
        String email = normalizeEmail(request.email());
        Seller seller = sellerRepository.findByEmail(email)
                .orElseThrow(() -> new BadCredentialsException(INVALID_CREDENTIALS_MESSAGE));

        if (!passwordEncoder.matches(request.password(), seller.getPassword())) {
            throw new BadCredentialsException(INVALID_CREDENTIALS_MESSAGE);
        }

        String token = jwtUtils.generateToken(seller.getId(), seller.getName(), Set.of(DEFAULT_ROLE));
        return new AuthDTOs.AuthResponse(token, seller.getId(), seller.getName());
    }

    /**
     * Compensate when WA provisioning failed. We don't know whether the WA instance was actually
     * created (network error after creation), so we attempt deletion best-effort, then delete the seller.
     */
    private void compensateSellerOnly(UUID sellerId, String instanceName) {
        // Best-effort delete WA instance — may not exist; @Recover in EvolutionOnboardingClient swallows failures
        try {
            evolutionClient.deleteInstance(instanceName);
        } catch (Exception ex) {
            log.error("Compensation: WA instance deletion failed instance={}", instanceName, ex);
        }
        try {
            sellerPersistenceService.deleteSeller(sellerId);
        } catch (Exception ex) {
            log.error("CRITICAL: compensation failed to delete seller={} — manual cleanup required", sellerId, ex);
        }
    }

    /**
     * Full compensation: WA instance + DB row + any partial Redis keys.
     */
    private void compensateFully(UUID sellerId, String instanceName) {
        compensateSellerOnly(sellerId, instanceName);
        try {
            redisTemplate.delete(List.of(
                    PLAN_KEY_PREFIX + sellerId,
                    INSTANCE_KEY_PREFIX + sellerId,
                    SELLER_NAME_KEY_PREFIX + sellerId
            ));
        } catch (Exception ex) {
            log.error("Compensation: Redis cleanup failed sellerId={}", sellerId, ex);
        }
    }

    private static String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return email;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
