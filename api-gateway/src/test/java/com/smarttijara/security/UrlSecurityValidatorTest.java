package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UrlSecurityValidatorTest {

    @Test
    void acceptsValidPublicHttpsUrls() {
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://images.unsplash.com/photo-12345.jpg")).isTrue();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://cdn.shopify.com/s/files/1/0001/products/image.png?v=123")).isTrue();
        assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://res.cloudinary.com/demo/image/upload/sample.jpg")).isTrue();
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
