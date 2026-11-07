package com.smarttijara.instagram;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** HTTP delivery metadata only; no tenant, signature, provider ID or body labels. */
@Component
@RequiredArgsConstructor
public class InstagramWebhookMetricsFilter extends OncePerRequestFilter {
    private final MeterRegistry metrics;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) return true;
        String uri = request.getRequestURI();
        return !"/api/integrations/instagram/webhook".equals(uri)
                && !"/api/integrations/instagram/webhook/unified".equals(uri);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Timer.Sample timer = Timer.start(metrics);
        metrics.counter("instagram.webhook.requests").increment();
        boolean failed = true;
        try {
            chain.doFilter(request, response);
            failed = false;
        } finally {
            String outcome = failed ? "exception" : switch (response.getStatus()) {
                case 200 -> "acknowledged";
                case 403 -> "signature_rejected";
                case 413 -> "payload_rejected";
                case 400 -> "invalid_payload";
                default -> "unavailable";
            };
            metrics.counter("instagram.webhook.delivery", "outcome", outcome).increment();
            timer.stop(Timer.builder("instagram.webhook.duration").register(metrics));
        }
    }
}
