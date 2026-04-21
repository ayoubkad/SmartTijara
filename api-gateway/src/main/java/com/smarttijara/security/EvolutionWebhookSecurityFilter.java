package com.smarttijara.security;

import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.exception.ApiErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPattern.PathMatchInfo;
import org.springframework.web.util.pattern.PathPatternParser;

@Slf4j
@Component
@RequiredArgsConstructor
public class EvolutionWebhookSecurityFilter extends OncePerRequestFilter {

    private static final String SIGNATURE_HEADER = "X-Evolution-Signature";
    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";

    private static final PathPatternParser PATH_PATTERN_PARSER = PathPatternParser.defaultInstance;
    private static final PathPattern WEBHOOK_WILDCARD_PATTERN = PATH_PATTERN_PARSER.parse("/api/chat/webhook/*");
    private static final PathPattern WEBHOOK_TEMPLATE_PATTERN = PATH_PATTERN_PARSER.parse("/api/chat/webhook/{sellerId}");

    private final StringRedisTemplate redisTemplate;
    private final ApiProblemResponseWriter problemWriter;
    private final EvolutionApiProperties evolutionProperties;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        PathContainer path = PathContainer.parsePath(request.getRequestURI());
        return !WEBHOOK_WILDCARD_PATTERN.matches(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        PathContainer path = PathContainer.parsePath(request.getRequestURI());
        PathMatchInfo pathMatchInfo = WEBHOOK_TEMPLATE_PATTERN.matchAndExtract(path);
        if (pathMatchInfo == null) {
            problemWriter.write(
                    request,
                    response,
                    HttpStatus.BAD_REQUEST,
                    ApiErrorCode.VALIDATION_ERROR,
                    "Invalid webhook path."
            );
            return;
        }

        Map<String, String> uriVariables = pathMatchInfo.getUriVariables();
        String rawSellerId = uriVariables.get("sellerId");

        UUID sellerId;
        try {
            sellerId = UUID.fromString(rawSellerId);
        } catch (IllegalArgumentException exception) {
            problemWriter.write(
                    request,
                    response,
                    HttpStatus.BAD_REQUEST,
                    ApiErrorCode.VALIDATION_ERROR,
                    "Invalid sellerId format."
            );
            return;
        }

        String sellerInstanceKey = INSTANCE_KEY_PREFIX + sellerId;
        Boolean sellerExists = redisTemplate.hasKey(sellerInstanceKey);
        if (!Boolean.TRUE.equals(sellerExists)) {
            log.warn("Webhook rejected — unknown sellerId={} remoteAddr={}", sellerId, request.getRemoteAddr());
            problemWriter.write(
                    request,
                    response,
                    HttpStatus.NOT_FOUND,
                    ApiErrorCode.SELLER_NOT_FOUND,
                    "Seller not found or WhatsApp instance not provisioned."
            );
            return;
        }

        String signatureHeader = request.getHeader(SIGNATURE_HEADER);
        if (!StringUtils.hasText(signatureHeader)) {
            problemWriter.write(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_INVALID_TOKEN,
                    "Missing Evolution webhook signature."
            );
            return;
        }

        boolean signatureMatches = MessageDigest.isEqual(
                evolutionProperties.webhookSecret().getBytes(StandardCharsets.UTF_8),
                signatureHeader.getBytes(StandardCharsets.UTF_8)
        );

        if (!signatureMatches) {
            log.warn("Webhook rejected — invalid signature sellerId={} remoteAddr={}", sellerId, request.getRemoteAddr());
            problemWriter.write(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_INVALID_TOKEN,
                    "Invalid Evolution webhook signature."
            );
            return;
        }

        filterChain.doFilter(request, response);
    }
}
