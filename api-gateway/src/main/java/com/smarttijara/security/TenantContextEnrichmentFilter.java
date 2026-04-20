package com.smarttijara.security;

import com.smarttijara.config.GatewaySecurityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@RequiredArgsConstructor
public class TenantContextEnrichmentFilter extends OncePerRequestFilter {

    public static final String AUTHENTICATED_SELLER_ATTRIBUTE =
            TenantContextEnrichmentFilter.class.getName() + ".seller";

    private final GatewaySecurityProperties securityProperties;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        MutableHeaderRequest wrappedRequest = new MutableHeaderRequest(request);
        wrappedRequest.removeHeader(securityProperties.tenantHeaderName());
        wrappedRequest.removeHeader(securityProperties.sellerHeaderName());
        wrappedRequest.removeHeader(securityProperties.requestIdHeaderName());

        Optional.ofNullable(RequestLoggingFilter.getRequestId(request))
                .ifPresent(requestId -> {
                    wrappedRequest.putHeader(securityProperties.requestIdHeaderName(), requestId);
                    response.setHeader(securityProperties.requestIdHeaderName(), requestId);
                });

        AuthenticatedSellerResolver.currentSeller().ifPresent(seller -> {
            String sellerId = seller.sellerId().toString();
            wrappedRequest.putHeader(securityProperties.tenantHeaderName(), sellerId);
            wrappedRequest.putHeader(securityProperties.sellerHeaderName(), sellerId);
            wrappedRequest.setAttribute(AUTHENTICATED_SELLER_ATTRIBUTE, seller);
        });

        filterChain.doFilter(wrappedRequest, response);
    }

    /**
     * Wraps the original request to allow adding/removing headers.
     * Uses a case-insensitive TreeMap for custom headers, consistent with HTTP/1.1
     * which treats header names as case-insensitive (RFC 7230 §3.2).
     */
    private static final class MutableHeaderRequest extends HttpServletRequestWrapper {

        private final Map<String, List<String>> customHeaders =
                new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        private final Set<String> removedHeaders = new LinkedHashSet<>();

        private MutableHeaderRequest(HttpServletRequest request) {
            super(request);
        }

        private void putHeader(String name, String value) {
            removedHeaders.remove(name.toLowerCase());
            customHeaders.put(name, List.of(value));
        }

        private void removeHeader(String name) {
            customHeaders.remove(name);
            removedHeaders.add(name.toLowerCase());
        }

        @Override
        public String getHeader(String name) {
            List<String> values = customHeaders.get(name);
            if (values != null && !values.isEmpty()) {
                return values.getFirst();
            }
            if (removedHeaders.contains(name.toLowerCase())) {
                return null;
            }
            return super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            List<String> values = customHeaders.get(name);
            if (values != null) {
                return Collections.enumeration(values);
            }
            if (removedHeaders.contains(name.toLowerCase())) {
                return Collections.emptyEnumeration();
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>(customHeaders.keySet());
            Enumeration<String> sourceNames = super.getHeaderNames();
            while (sourceNames.hasMoreElements()) {
                String headerName = sourceNames.nextElement();
                if (!removedHeaders.contains(headerName.toLowerCase())
                        && !customHeaders.containsKey(headerName)) {
                    names.add(headerName);
                }
            }
            return Collections.enumeration(names);
        }
    }
}
