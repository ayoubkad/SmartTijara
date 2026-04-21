package com.smarttijara.auth;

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
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final String SELLER_NAME_KEY_PREFIX = "smarttijara:seller:name:";
    private static final String INSTANCE_PREFIX = "smarttijara-";
    private static final String DEFAULT_ROLE = "SELLER";
    private static final String INVALID_CREDENTIALS_MESSAGE = "Invalid email or password.";

    private final SellerRepository sellerRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;
    private final EvolutionOnboardingClient evolutionClient;
    private final StringRedisTemplate redisTemplate;

    public AuthDTOs.RegisterResponse register(AuthDTOs.RegisterRequest request) {
        String email = normalizeEmail(request.email());
        if (sellerRepository.existsByEmail(email)) {
            throw new SellerAlreadyExistsException(email);
        }

        UUID newSellerId = UUID.randomUUID();
        String instanceName = INSTANCE_PREFIX + newSellerId;
        String qrCode = evolutionClient.createInstanceAndGetQr(instanceName);

        Seller seller = new Seller();
        seller.setId(newSellerId);
        seller.setName(request.name().trim());
        seller.setEmail(email);
        seller.setPassword(passwordEncoder.encode(request.password()));

        try {
            sellerRepository.saveAndFlush(seller);
        } catch (DataAccessException exception) {
            compensateEvolutionInstance(instanceName, newSellerId, exception);
            throw new RegistrationFailedException("Registration failed while saving seller.", exception);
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

    private void compensateEvolutionInstance(String instanceName, UUID sellerId, Exception originalException) {
        try {
            evolutionClient.deleteInstance(instanceName);
            log.warn("Compensated Evolution instance after DB registration failure sellerId={}", sellerId);
        } catch (RuntimeException cleanupException) {
            originalException.addSuppressed(cleanupException);
            log.error(
                    "Failed to compensate Evolution instance after DB registration failure sellerId={} instanceName={}",
                    sellerId,
                    instanceName,
                    cleanupException
            );
        }
    }

    private static String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return email;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
