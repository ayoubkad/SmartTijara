package com.smarttijara.security;

import java.net.IDN;
import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import org.springframework.util.StringUtils;

final class OriginNormalizer {

    private OriginNormalizer() {
    }

    static Optional<String> normalize(String rawOrigin) {
        if (!StringUtils.hasText(rawOrigin)) {
            return Optional.empty();
        }

        try {
            URI origin = URI.create(rawOrigin.trim());
            String scheme = normalizeScheme(origin.getScheme());
            String host = normalizeHost(origin.getHost());
            if (scheme == null || host == null || origin.getUserInfo() != null || origin.getQuery() != null
                    || origin.getFragment() != null) {
                return Optional.empty();
            }

            String path = origin.getPath();
            if (StringUtils.hasText(path) && !"/".equals(path)) {
                return Optional.empty();
            }

            int port = normalizePort(scheme, origin.getPort());
            String portSection = port == -1 ? "" : ":" + port;
            return Optional.of("%s://%s%s".formatted(scheme, host, portSection));
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    private static String normalizeScheme(String scheme) {
        if (!StringUtils.hasText(scheme)) {
            return null;
        }
        String normalized = scheme.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "http", "https" -> normalized;
            default -> null;
        };
    }

    private static String normalizeHost(String host) {
        if (!StringUtils.hasText(host)) {
            return null;
        }
        return IDN.toASCII(host.trim()).toLowerCase(Locale.ROOT);
    }

    private static int normalizePort(String scheme, int port) {
        return switch (scheme) {
            case "http" -> port == 80 ? -1 : port;
            case "https" -> port == 443 ? -1 : port;
            default -> port;
        };
    }
}
