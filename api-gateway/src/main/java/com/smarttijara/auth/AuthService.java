package com.smarttijara.auth;

import com.smarttijara.config.RateLimitProperties;
import com.smarttijara.security.JwtUtils;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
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
    private final PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;
    private final EvolutionOnboardingClient evolutionClient;
    private final StringRedisTemplate redisTemplate;
    private final RateLimitProperties rateLimitProperties;

    public AuthDTOs.RegisterResponse register(AuthDTOs.RegisterRequest request) {
        String email = normalizeEmail(request.email());
        if (sellerRepository.existsByEmail(email)) {
            throw new SellerAlreadyExistsException(email);
        }

        UUID newSellerId = UUID.randomUUID();
        String instanceName = INSTANCE_PREFIX + newSellerId;

        Seller seller = new Seller();
        seller.setId(newSellerId);
        seller.setName(request.name().trim());
        seller.setEmail(email);
        seller.setPassword(passwordEncoder.encode(request.password()));
        try {
            seller = saveSeller(seller);
        } catch (DataAccessException exception) {
            throw new RegistrationFailedException("Registration failed while saving seller.", exception);
        }

        redisTemplate.opsForValue().set(
                PLAN_KEY_PREFIX + newSellerId,
                "FREE",
                rateLimitProperties.planCacheTtl()
        );

        String qrCode;
        try {
            qrCode = evolutionClient.createInstanceAndGetQr(instanceName);
        } catch (RuntimeException exception) {
            log.error("WhatsApp provisioning failed sellerId={}", newSellerId, exception);
            throw new RegistrationFailedException("WhatsApp provisioning failed.", exception);
        }

        redisTemplate.opsForValue().set(INSTANCE_KEY_PREFIX + newSellerId, instanceName);
        redisTemplate.opsForValue().set(SELLER_NAME_KEY_PREFIX + newSellerId, seller.getName());

        String token = jwtUtils.generateToken(seller.getId(), seller.getName(), Set.of(DEFAULT_ROLE));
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

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    private Seller saveSeller(Seller seller) {
        return sellerRepository.saveAndFlush(seller);
    }

    private static String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return email;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
