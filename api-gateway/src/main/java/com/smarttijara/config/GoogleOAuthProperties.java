package com.smarttijara.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "smarttijara.oauth.google")
public record GoogleOAuthProperties(String clientId, String clientSecret, URI frontendUrl) {
    public String frontend(String path) {
        if (frontendUrl == null || frontendUrl.getHost() == null
                || !("http".equals(frontendUrl.getScheme()) || "https".equals(frontendUrl.getScheme()))
                || frontendUrl.getUserInfo() != null || frontendUrl.getQuery() != null
                || frontendUrl.getFragment() != null) {
            throw new IllegalStateException("A valid OAuth frontend origin is required.");
        }
        return frontendUrl.resolve(path).toString();
    }
}
