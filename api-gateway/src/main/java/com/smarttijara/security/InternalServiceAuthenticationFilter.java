package com.smarttijara.security;

import com.smarttijara.common.LogSanitizer;
import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.exception.ApiErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates service-to-service endpoints that deliberately do not carry a
 * merchant JWT. Network placement alone is not an authorization boundary.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InternalServiceAuthenticationFilter extends OncePerRequestFilter {

    private static final String INTERNAL_PATH_PREFIX = "/api/internal/";
    private static final String NOTIFY_SELLER_PATH = "/api/webhook/notify-seller";

    private final GatewaySecurityProperties securityProperties;
    private final ApiProblemResponseWriter problemWriter;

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
        String suppliedSecret = request.getHeader(internalApi.headerName());
        if (!matches(suppliedSecret, internalApi.secret())) {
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
