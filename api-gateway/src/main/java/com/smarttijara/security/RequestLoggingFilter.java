package com.smarttijara.security;

import com.smarttijara.common.LogSanitizer;
import com.smarttijara.config.GatewaySecurityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

@Slf4j
@Component
public class RequestLoggingFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID_ATTRIBUTE = RequestLoggingFilter.class.getName() + ".requestId";

    private static final String ANONYMOUS = "ANONYMOUS";

    /**
     * Only allow safe characters in client-supplied request IDs to prevent log injection.
     * Permits alphanumerics, hyphens, underscores, and dots.
     */
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("[a-zA-Z0-9._-]+");

    private final GatewaySecurityProperties securityProperties;
    private final Clock clock;

    public RequestLoggingFilter(GatewaySecurityProperties securityProperties, Clock clock) {
        this.securityProperties = securityProperties;
        this.clock = clock;
    }

    public static String getRequestId(HttpServletRequest request) {
        Object requestId = request.getAttribute(REQUEST_ID_ATTRIBUTE);
        return requestId instanceof String value && StringUtils.hasText(value) ? value : null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String requestId = resolveRequestId(request);
        request.setAttribute(REQUEST_ID_ATTRIBUTE, requestId);
        response.setHeader(securityProperties.requestIdHeaderName(), requestId);

        long startNanos = System.nanoTime();
        Exception thrown = null;

        try (MDC.MDCCloseable ignored = MDC.putCloseable("requestId", requestId)) {
            try {
                filterChain.doFilter(request, response);
            } catch (ServletException | IOException | RuntimeException exception) {
                thrown = exception;
                throw exception;
            } finally {
                long responseTimeMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
                int status = response.getStatus();
                if (thrown != null && status < HttpServletResponse.SC_BAD_REQUEST) {
                    status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
                }

                log.info(
                        "logged_at={} request_id={} seller_id={} method={} path={} status={} response_time_ms={} remote_addr={}",
                        Instant.now(clock),
                        LogSanitizer.sanitize(requestId),
                        resolveSellerId(),
                        LogSanitizer.sanitize(request.getMethod()),
                        LogSanitizer.sanitize(request.getRequestURI()),
                        status,
                        responseTimeMs,
                        LogSanitizer.sanitize(request.getRemoteAddr())
                );
            }
        }
    }

    private String resolveRequestId(HttpServletRequest request) {
        String clientRequestId = request.getHeader(securityProperties.requestIdHeaderName());
        if (StringUtils.hasText(clientRequestId)
                && clientRequestId.length() <= 128
                && SAFE_REQUEST_ID.matcher(clientRequestId.trim()).matches()) {
            return clientRequestId.trim();
        }
        return UUID.randomUUID().toString();
    }

    private String resolveSellerId() {
        return AuthenticatedSellerResolver.currentSeller()
                .map(AuthenticatedSeller::sellerId)
                .map(UUID::toString)
                .orElse(ANONYMOUS);
    }
}
