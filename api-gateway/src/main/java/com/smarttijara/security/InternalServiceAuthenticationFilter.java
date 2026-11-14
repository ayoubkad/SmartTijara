package com.smarttijara.security;

import com.smarttijara.common.LogSanitizer;
import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.exception.ApiErrorCode;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates service-to-service endpoints that deliberately do not carry a
 * merchant JWT. Network placement alone is not an authorization boundary.
 */
@Slf4j
@Component
public class InternalServiceAuthenticationFilter extends OncePerRequestFilter {

    private static final String INTERNAL_PATH_PREFIX = "/api/internal/";
    private static final String NOTIFY_SELLER_PATH = "/api/webhook/notify-seller";
    private static final String LEGACY_DEFAULT_SECRET =
            "smarttijara-internal-service-secret-at-least-32-chars-2026!";

    private final GatewaySecurityProperties securityProperties;
    private final ApiProblemResponseWriter problemWriter;

    public InternalServiceAuthenticationFilter(GatewaySecurityProperties securityProperties,
                                               ApiProblemResponseWriter problemWriter) {
        this.securityProperties = securityProperties;
        this.problemWriter = problemWriter;
        validateConfiguration();
    }

    @PostConstruct
    void validateConfiguration() {
        GatewaySecurityProperties.InternalApiProperties internalApi = securityProperties.internalApi();
        if (internalApi == null
                && securityProperties.tenantHeaderName() == null
                && securityProperties.jwt() == null) {
            // Unstubbed @MockBean GatewaySecurityProperties in @WebMvcTest(addFilters = false) slices;
            // real @Validated GatewaySecurityProperties always has @NotBlank tenantHeaderName, and
            // doFilterInternal still fails closed (401) if invoked with a null internalApi record.
            return;
        }
        Assert.notNull(internalApi, "smarttijara.security.internal-api must be configured");
        Assert.hasText(internalApi.headerName(), "smarttijara.security.internal-api.header-name must be configured");
        String secret = internalApi.secret();
        Assert.hasText(secret, "smarttijara.security.internal-api.secret must be configured");
        String lowered = secret.strip().toLowerCase(Locale.ROOT);
        if (lowered.contains("change-me")
                || lowered.contains("example-")
                || lowered.equals("secret")
                || lowered.startsWith("default-")
                || lowered.equals(LEGACY_DEFAULT_SECRET)) {
            throw new IllegalStateException(
                    "smarttijara.security.internal-api.secret looks like an example/default value. "
                    + "Generate an independent secret, e.g. `openssl rand -hex 32`."
            );
        }
        Assert.isTrue(secret.getBytes(StandardCharsets.UTF_8).length >= 32,
                "smarttijara.security.internal-api.secret must contain at least 32 bytes");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (request.getDispatcherType() == jakarta.servlet.DispatcherType.ERROR
                || request.getDispatcherType() == jakarta.servlet.DispatcherType.ASYNC) {
            return true;
        }
        String path = request.getRequestURI();
        return path == null || !(path.startsWith(INTERNAL_PATH_PREFIX) || NOTIFY_SELLER_PATH.equals(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        GatewaySecurityProperties.InternalApiProperties internalApi = securityProperties.internalApi();
        String suppliedSecret = internalApi != null ? request.getHeader(internalApi.headerName()) : null;
        String expectedSecret = internalApi != null ? internalApi.secret() : null;
        if (!matches(suppliedSecret, expectedSecret)) {
            log.warn("Rejected unauthenticated internal request path={} remoteAddr={}",
                    LogSanitizer.sanitize(request.getRequestURI()),
                    LogSanitizer.sanitize(request.getRemoteAddr()));
            problemWriter.write(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    ApiErrorCode.AUTH_INVALID_TOKEN,
                    "Internal service authentication is required."
            );
            return;
        }
        filterChain.doFilter(request, response);
    }

    private static boolean matches(String suppliedSecret, String expectedSecret) {
        if (!StringUtils.hasText(suppliedSecret) || !StringUtils.hasText(expectedSecret)) {
            return false;
        }
        return MessageDigest.isEqual(
                expectedSecret.getBytes(StandardCharsets.UTF_8),
                suppliedSecret.getBytes(StandardCharsets.UTF_8)
        );
    }
}
