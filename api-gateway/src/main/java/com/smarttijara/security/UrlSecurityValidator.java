package com.smarttijara.security;

import com.smarttijara.common.LogSanitizer;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

/**
 * SSRF security validator to ensure all outbound media URLs are safe, public HTTPS endpoints.
 * Strictly prevents requests to internal Docker services, localhost, loopback, and RFC 1918 private subnets.
 */
@Slf4j
public final class UrlSecurityValidator {

    private static final int MAX_URL_LENGTH = 2048;

    private static final Set<String> BLOCKED_HOSTNAMES = Set.of(
            "localhost",
            "host.docker.internal",
            "api-gateway",
            "ai-service",
            "postgres",
            "redis",
            "evolution-api",
            "evolution",
            "vector-index",
            "nginx"
    );

    private static final String[] BLOCKED_DOMAIN_SUFFIXES = {
            ".local",
            ".internal",
            ".lan",
            ".localhost",
            ".arpa"
    };

    private UrlSecurityValidator() {
    }

    /**
     * Validates that the provided URL is a safe, publicly reachable HTTPS URL.
     *
     * @param url the URL to validate
     * @return true if safe to fetch by external or internal clients; false otherwise
     */
    public static boolean isSafePublicHttpsUrl(String url) {
        if (!StringUtils.hasText(url)) {
            return false;
        }

        String trimmed = url.trim();
        if (trimmed.length() > MAX_URL_LENGTH || !trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
            return false;
        }

        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
                return false;
            }

            String host = uri.getHost();
            if (!StringUtils.hasText(host)) {
                return false;
            }

            String hostLower = host.toLowerCase(Locale.ROOT);

            // Block explicit internal names
            if (BLOCKED_HOSTNAMES.contains(hostLower)) {
                log.warn("SSRF Guard: Rejected blocked hostname: {}", LogSanitizer.sanitize(hostLower));
                return false;
            }

            for (String suffix : BLOCKED_DOMAIN_SUFFIXES) {
                if (hostLower.endsWith(suffix)) {
                    log.warn("SSRF Guard: Rejected internal domain suffix: {}", LogSanitizer.sanitize(hostLower));
                    return false;
                }
            }

            // Resolve DNS and check all resolved IP addresses
            InetAddress[] addresses = InetAddress.getAllByName(hostLower);
            if (addresses == null || addresses.length == 0) {
                return false;
            }

            for (InetAddress address : addresses) {
                if (isDisallowedIp(address)) {
                    log.warn("SSRF Guard: Host {} resolved to private/reserved IP: {}",
                            LogSanitizer.sanitize(hostLower), address.getHostAddress());
                    return false;
                }
            }

            return true;
        } catch (UnknownHostException uhe) {
            log.warn("SSRF Guard: DNS resolution failed for host in URL {}: {}",
                    LogSanitizer.sanitize(trimmed), uhe.getMessage());
            return false;
        } catch (Exception ex) {
            log.warn("SSRF Guard: Failed to validate URL {}: {}",
                    LogSanitizer.sanitize(trimmed), ex.getMessage());
            return false;
        }
    }

    /**
     * Checks if an IP address is loopback, private (RFC 1918), link-local, multicast, or reserved.
     */
    private static boolean isDisallowedIp(InetAddress address) {
        if (address.isLoopbackAddress()
                || address.isSiteLocalAddress()
                || address.isLinkLocalAddress()
                || address.isAnyLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }

        byte[] raw = address.getAddress();
        if (address instanceof Inet4Address) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;

            // 0.0.0.0/8 (Current network)
            if (b0 == 0) {
                return true;
            }
            // 10.0.0.0/8 (RFC 1918)
            if (b0 == 10) {
                return true;
            }
            // 100.64.0.0/10 (Shared Address Space / CGNAT)
            if (b0 == 100 && (b1 >= 64 && b1 <= 127)) {
                return true;
            }
            // 127.0.0.0/8 (Loopback)
            if (b0 == 127) {
                return true;
            }
            // 169.254.0.0/16 (Link Local)
            if (b0 == 169 && b1 == 254) {
                return true;
            }
            // 172.16.0.0/12 (RFC 1918)
            if (b0 == 172 && (b1 >= 16 && b1 <= 31)) {
                return true;
            }
            // 192.168.0.0/16 (RFC 1918)
            if (b0 == 192 && b1 == 168) {
                return true;
            }
            // 198.18.0.0/15 (Benchmarking)
            if (b0 == 198 && (b1 == 18 || b1 == 19)) {
                return true;
            }
            // 224.0.0.0/4 (Multicast) or 240.0.0.0/4 (Reserved)
            if (b0 >= 224) {
                return true;
            }
        } else if (address instanceof Inet6Address) {
            int b0 = raw[0] & 0xFF;
            // fc00::/7 (Unique Local Address)
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
            // fe80::/10 (Link-Local Unicast)
            if (b0 == 0xFE && (raw[1] & 0xC0) == 0x80) {
                return true;
            }
        }

        return false;
    }
}
