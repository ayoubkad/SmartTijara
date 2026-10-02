from __future__ import annotations
import ipaddress
import logging
import socket
import urllib.parse
from typing import Optional, Union

log = logging.getLogger(__name__)

# Hostnames strictly rejected for SSRF protection
BLOCKED_HOSTNAMES = frozenset({
    "localhost",
    "host.docker.internal",
    "api-gateway",
    "ai-service",
    "postgres",
    "redis",
    "evolution-api",
    "evolution",
    "vector-index",
    "nginx",
})

BLOCKED_DOMAIN_SUFFIXES = (
    ".local",
    ".internal",
    ".lan",
    ".localhost",
    ".arpa",
)


def is_safe_public_https_url(url: Optional[str]) -> bool:
    """
    Validates that a URL is a safe, publicly reachable HTTPS URL to prevent SSRF.
    Enforces:
    1. Scheme must be 'https'.
    2. Hostname must be present and not on internal blocklist or end with internal suffixes.
    3. Hostname DNS resolution must resolve only to public IP addresses (rejecting loopback,
       private RFC 1918, link-local, multicast, CGNAT, and reserved IPs).
    """
    if not url or not isinstance(url, str):
        return False

    trimmed = url.strip()
    if len(trimmed) > 2048 or not trimmed.lower().startswith("https://"):
        return False

    try:
        parsed = urllib.parse.urlparse(trimmed)
        if parsed.scheme.lower() != "https":
            return False

        hostname = parsed.hostname
        if not hostname:
            return False

        hostname_lower = hostname.lower()

        # Reject loopback / internal hostnames
        if hostname_lower in BLOCKED_HOSTNAMES:
            log.warning("SSRF check rejected blocked hostname: %s", hostname_lower)
            return False

        if any(hostname_lower.endswith(suffix) for suffix in BLOCKED_DOMAIN_SUFFIXES):
            log.warning("SSRF check rejected internal domain suffix: %s", hostname_lower)
            return False

        # Attempt to parse directly as an IP address
        try:
            ip = ipaddress.ip_address(hostname_lower)
            if _is_disallowed_ip(ip):
                log.warning("SSRF check rejected private/reserved IP: %s", ip)
                return False
            return True
        except ValueError:
            # It's a domain name; proceed to DNS resolution
            pass

        # Resolve host to IP addresses (IPv4 and IPv6)
        try:
            addr_info = socket.getaddrinfo(hostname_lower, 443, proto=socket.IPPROTO_TCP)
        except (socket.gaierror, socket.herror, Exception) as dns_err:
            log.warning("SSRF check DNS resolution failed for %s: %s", hostname_lower, type(dns_err).__name__)
            return False

        if not addr_info:
            return False

        for item in addr_info:
            sockaddr = item[4]
            ip_str = sockaddr[0]
            try:
                ip = ipaddress.ip_address(ip_str)
                if _is_disallowed_ip(ip):
                    log.warning("SSRF check rejected resolved private/reserved IP %s for %s", ip_str, hostname_lower)
                    return False
            except ValueError:
                return False

        return True

    except Exception as exc:
        log.warning("SSRF validation unexpected error: %s", type(exc).__name__)
        return False


def _is_disallowed_ip(ip: ipaddress.IPv4Address | ipaddress.IPv6Address) -> bool:
    """Checks if an IP is private, loopback, link-local, multicast, or reserved."""
    return (
        ip.is_private
        or ip.is_loopback
        or ip.is_link_local
        or ip.is_multicast
        or ip.is_reserved
        or ip.is_unspecified
    )
