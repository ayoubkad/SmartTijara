package com.smarttijara.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Slf4j
@Component
@RequiredArgsConstructor
public class OnboardingStatusFilter extends OncePerRequestFilter {

    private final SellerRepository sellerRepository;
    private final ObjectMapper objectMapper;


    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String path = request.getRequestURI();

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedSeller authenticatedSeller) {
            Optional<Seller> seller = sellerRepository.findById(authenticatedSeller.sellerId());
            if (seller.isEmpty() && !("POST".equals(request.getMethod()) && "/api/auth/logout".equals(path))) {
                writeGate(response, HttpStatus.UNAUTHORIZED, new OnboardingGateResponse("AUTH_REQUIRED", "/auth/login"));
                return;
            }
            if (seller.isPresent() && seller.get().isPhoneCompletionRequired() && !isPhoneCompletionPath(request)) {
                writeGate(response, OnboardingGateResponse.phoneRequired());
                return;
            }
        }

        // WhatsApp connectivity controls live capabilities, never authentication or stored business data.
        filterChain.doFilter(request, response);
    }

    private void writeGate(HttpServletResponse response, OnboardingGateResponse gate) throws IOException {
        writeGate(response, HttpStatus.FORBIDDEN, gate);
    }

    private void writeGate(HttpServletResponse response, HttpStatus status, OnboardingGateResponse gate) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        objectMapper.writeValue(response.getWriter(), gate);
    }

    private boolean isPhoneCompletionPath(HttpServletRequest request) {
        String path = request.getRequestURI();
        return ("GET".equals(request.getMethod())
                && ("/api/auth/profile".equals(path) || "/api/auth/session".equals(path)))
                || ("POST".equals(request.getMethod())
                && ("/api/auth/profile/phone".equals(path) || "/api/auth/logout".equals(path)))
                || "/error".equals(path);
    }

}
