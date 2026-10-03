package com.smarttijara.webhook;

import com.smarttijara.conversation.RealtimeDiagnostics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RealtimeTimingFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (RealtimeDiagnostics.enabled() && request.getRequestURI().startsWith("/api/chat/webhook/")) {
            request.setAttribute(RealtimeDiagnostics.RECEIVED_AT_ATTRIBUTE, System.currentTimeMillis());
        }
        chain.doFilter(request, response);
    }
}
