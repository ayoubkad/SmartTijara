package com.smarttijara.security;

import com.smarttijara.config.GatewaySecurityProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.cors.CorsUtils;

@Slf4j
@Component
public class PublicRouteMatcher {

    private final List<RequestMatcher> matchers;

    public PublicRouteMatcher(GatewaySecurityProperties securityProperties) {
        Assert.notEmpty(securityProperties.publicRoutes(),
                "smarttijara.security.public-routes must not be empty");
        this.matchers = securityProperties.publicRoutes().stream()
                .map(this::toRequestMatcher)
                .toList();
        log.info("Loaded {} public gateway routes", matchers.size());
    }

    public RequestMatcher[] asArray() {
        return matchers.toArray(RequestMatcher[]::new);
    }

    public boolean matches(HttpServletRequest request) {
        return CorsUtils.isPreFlightRequest(request) || matchers.stream().anyMatch(matcher -> matcher.matches(request));
    }

    private RequestMatcher toRequestMatcher(String routeDefinition) {
        String[] parts = routeDefinition.split(":", 2);
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            throw new IllegalStateException(
                    "Invalid public-route entry: '%s'. Expected METHOD:/path".formatted(routeDefinition));
        }

        HttpMethod method;
        try {
            method = HttpMethod.valueOf(parts[0].trim().toUpperCase());
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(
                    "Unknown HTTP method in public-route: '%s'".formatted(parts[0].trim()),
                    exception
            );
        }

        String pattern = parts[1].trim();
        log.debug("Public route registered: {} {}", method, pattern);
        return new AntPathRequestMatcher(pattern, method.name());
    }
}
