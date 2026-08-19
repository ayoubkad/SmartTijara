import pytest
from app.url_validator import is_safe_public_https_url
from app.main import parse_agent_reply


class TestUrlValidator:
    def test_safe_public_https_urls(self):
        assert is_safe_public_https_url("https://images.unsplash.com/photo-1234.jpg") is True
        assert is_safe_public_https_url("https://cdn.shopify.com/s/files/1/0001/products/image.png?v=123") is True
        assert is_safe_public_https_url("https://res.cloudinary.com/demo/image/upload/sample.jpg") is True

    def test_reject_http(self):
        assert is_safe_public_https_url("http://images.unsplash.com/photo-1234.jpg") is False

    def test_reject_localhost_and_loopback(self):
        assert is_safe_public_https_url("https://localhost/image.png") is False
        assert is_safe_public_https_url("https://localhost:8080/image.png") is False
        assert is_safe_public_https_url("https://127.0.0.1/image.png") is False
        assert is_safe_public_https_url("https://127.0.0.2:3000/image.png") is False
        assert is_safe_public_https_url("https://[::1]/image.png") is False

    def test_reject_private_rfc1918_ips(self):
        assert is_safe_public_https_url("https://10.0.0.1/image.png") is False
        assert is_safe_public_https_url("https://172.16.0.1/image.png") is False
        assert is_safe_public_https_url("https://172.20.0.5:8000/image.png") is False
        assert is_safe_public_https_url("https://192.168.1.100/image.png") is False
        assert is_safe_public_https_url("https://169.254.169.254/latest/meta-data") is False

    def test_reject_internal_docker_hostnames(self):
        assert is_safe_public_https_url("https://api-gateway:8080/secret") is False
        assert is_safe_public_https_url("https://ai-service:8001/secret") is False
        assert is_safe_public_https_url("https://postgres:5432/secret") is False
        assert is_safe_public_https_url("https://redis:6379/secret") is False
        assert is_safe_public_https_url("https://evolution-api:8080/secret") is False
        assert is_safe_public_https_url("https://host.docker.internal/secret") is False
        assert is_safe_public_https_url("https://service.local/image.png") is False
        assert is_safe_public_https_url("https://service.internal/image.png") is False

    def test_reject_none_empty_or_invalid(self):
        assert is_safe_public_https_url(None) is False
        assert is_safe_public_https_url("") is False
        assert is_safe_public_https_url("   ") is False
        assert is_safe_public_https_url("ftp://example.com/image.png") is False
        assert is_safe_public_https_url("javascript:alert(1)") is False


class TestParseAgentReply:
    def test_parse_pure_json(self):
        raw = '{"reply_text": "مرحبا بك! ها هي صورة المنتج المطلوبة", "media_url": "https://images.unsplash.com/photo.jpg", "media_type": "image"}'
        text, url, m_type = parse_agent_reply(raw)
        assert text == "مرحبا بك! ها هي صورة المنتج المطلوبة"
        assert url == "https://images.unsplash.com/photo.jpg"
        assert m_type == "image"

    def test_parse_json_in_markdown_code_fence(self):
        raw = """```json
{
  "reply_text": "هاهو السروال اللي طلبتي خويا",
  "media_url": "https://cdn.shopify.com/products/pants.jpg",
  "media_type": "image"
}
```"""
        text, url, m_type = parse_agent_reply(raw)
        assert text == "هاهو السروال اللي طلبتي خويا"
        assert url == "https://cdn.shopify.com/products/pants.jpg"
        assert m_type == "image"

    def test_parse_null_media(self):
        raw = '{"reply_text": "السلام عليكم، مرحبا بك!", "media_url": null, "media_type": null}'
        text, url, m_type = parse_agent_reply(raw)
        assert text == "السلام عليكم، مرحبا بك!"
        assert url is None
        assert m_type is None

    def test_parse_plain_text_fallback(self):
        raw = "السلام عليكم، واش كاين شي مساعدة؟"
        text, url, m_type = parse_agent_reply(raw)
        assert text == "السلام عليكم، واش كاين شي مساعدة؟"
        assert url is None
        assert m_type is None

    def test_parse_malformed_json_fallback(self):
        raw = '{"reply_text": "مرحبا", "media_url": broken_json'
        text, url, m_type = parse_agent_reply(raw)
        assert "مرحبا" in text
        assert url is None
        assert m_type is None

    def test_parse_ssrf_unsafe_media_url_suppression(self):
        raw = '{"reply_text": "هاهي الصورة", "media_url": "http://localhost:8080/internal.png", "media_type": "image"}'
        text, url, m_type = parse_agent_reply(raw)
        assert text == "هاهي الصورة"
        assert url is None
        assert m_type is None
