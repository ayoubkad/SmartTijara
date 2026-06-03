package com.smarttijara.security;

import com.smarttijara.common.LogSanitizer;
import com.smarttijara.exception.ApiErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPattern.PathMatchInfo;
import org.springframework.web.util.pattern.PathPatternParser;

@Slf4j
@Component
@RequiredArgsConstructor
public class EvolutionWebhookSecurityFilter extends OncePerRequestFilter {

    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";

    private static final PathPatternParser PATH_PATTERN_PARSER = PathPatternParser.defaultInstance;
    private static final PathPattern WEBHOOK_WILDCARD_PATTERN = PATH_PATTERN_PARSER.parse("/api/chat/webhook/*");
    private static final PathPattern WEBHOOK_TEMPLATE_PATTERN = PATH_PATTERN_PARSER.parse("/api/chat/webhook/{sellerId}");

    private final StringRedisTemplate redisTemplate;
    private final ApiProblemResponseWriter problemWriter;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (request.getDispatcherType() == jakarta.servlet.DispatcherType.ERROR
                || request.getDispatcherType() == jakarta.servlet.DispatcherType.ASYNC) {
            return true;
        }
        PathContainer path = PathContainer.parsePath(request.getRequestURI());
        return !WEBHOOK_WILDCARD_PATTERN.matches(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // Validate path & extract sellerId
        PathContainer path = PathContainer.parsePath(request.getRequestURI());
        PathMatchInfo pathMatchInfo = WEBHOOK_TEMPLATE_PATTERN.matchAndExtract(path);
        if (pathMatchInfo == null) {
            problemWriter.write(request, response, HttpStatus.BAD_REQUEST,
                    ApiErrorCode.VALIDATION_ERROR, "Invalid webhook path.");
            return;
        }

        Map<String, String> uriVariables = pathMatchInfo.getUriVariables();
        UUID sellerId;
        try {
            sellerId = UUID.fromString(uriVariables.get("sellerId"));
        } catch (IllegalArgumentException e) {
            problemWriter.write(request, response, HttpStatus.BAD_REQUEST,
                    ApiErrorCode.VALIDATION_ERROR, "Invalid sellerId format.");
            return;
        }

        // Verify the seller is provisioned
        if (!Boolean.TRUE.equals(redisTemplate.hasKey(INSTANCE_KEY_PREFIX + sellerId))) {
            log.warn("Webhook rejected — unknown sellerId={} remoteAddr={}", sellerId, LogSanitizer.sanitize(request.getRemoteAddr()));
            problemWriter.write(request, response, HttpStatus.NOT_FOUND,
                    ApiErrorCode.SELLER_NOT_FOUND,
                    "Seller not found or WhatsApp instance not provisioned.");
            return;
        }

        // Evolution credentials are validated on the webhook controller (payload apikey/header,
        // X-Smarttijara-Webhook-Secret, or Bearer JWT aligned with webhook secret / jwt_key).

        filterChain.doFilter(request, response);
    }
}
