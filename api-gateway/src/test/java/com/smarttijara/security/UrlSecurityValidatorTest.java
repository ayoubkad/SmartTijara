package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class UrlSecurityValidatorTest {

    @Test
    void acceptsValidPublicHttpsUrls() throws Exception {
        InetAddress publicAddress = InetAddress.getByAddress(new byte[]{8, 8, 8, 8});
        try (MockedStatic<InetAddress> dns = mockStatic(InetAddress.class)) {
            dns.when(() -> InetAddress.getAllByName("images.unsplash.com"))
                    .thenReturn(new InetAddress[]{publicAddress});
            dns.when(() -> InetAddress.getAllByName("cdn.shopify.com"))
                    .thenReturn(new InetAddress[]{publicAddress});
            dns.when(() -> InetAddress.getAllByName("res.cloudinary.com"))
                    .thenReturn(new InetAddress[]{publicAddress});

            assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://images.unsplash.com/photo-12345.jpg")).isTrue();
            assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://cdn.shopify.com/s/files/1/0001/products/image.png?v=123")).isTrue();
            assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://res.cloudinary.com/demo/image/upload/sample.jpg")).isTrue();
        }
    }

    @Test
    void rejectsHostnameWhenDnsResolutionFails() {
        try (MockedStatic<InetAddress> dns = mockStatic(InetAddress.class)) {
            dns.when(() -> InetAddress.getAllByName("unresolved.example.com"))
                    .thenThrow(new UnknownHostException("simulated DNS failure"));

            assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://unresolved.example.com/image.png")).isFalse();
        }
    }

    @Test
    void rejectsHostnameIfAnyResolvedAddressIsPrivate() throws Exception {
        InetAddress publicAddress = InetAddress.getByAddress(new byte[]{8, 8, 8, 8});
        InetAddress privateAddress = InetAddress.getByAddress(new byte[]{10, 0, 0, 1});
        try (MockedStatic<InetAddress> dns = mockStatic(InetAddress.class)) {
            dns.when(() -> InetAddress.getAllByName("mixed-addresses.example.com"))
                    .thenReturn(new InetAddress[]{publicAddress, privateAddress});

            assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://mixed-addresses.example.com/image.png")).isFalse();
        }
    }

    @Test
    void rejectsNonHttpsUrls() {
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("http://images.unsplash.com/photo-12345.jpg")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("ftp://example.com/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("javascript:alert(1)")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("file:///etc/passwd")).isFalse();
    }

    @Test
    void rejectsLocalhostAndLoopback() {
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://localhost/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://localhost:8080/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://127.0.0.1/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://127.0.0.2:3000/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://[::1]/image.png")).isFalse();
    }

    @Test
    void rejectsPrivateRfc1918Ips() {
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://10.0.0.1/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://10.255.255.255/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://172.16.0.1/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://172.31.255.255/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://192.168.1.1/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://169.254.169.254/latest/meta-data")).isFalse();
    }

    @Test
    void rejectsInternalHostnames() {
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://api-gateway:8080/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://ai-service:8001/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://postgres:5432/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://redis:6379/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://evolution-api:8080/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://host.docker.internal/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://service.local/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://service.internal/image.png")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://service.lan/image.png")).isFalse();
    }

    @Test
    void rejectsNullOrEmptyUrls() {
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl(null)).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("")).isFalse();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("   ")).isFalse();
    }
}
