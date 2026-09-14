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
        raw = '{"reply_text": "مرحبا بك! ها هي صورة المنتج المطلوبة", "product_id": "123e4567-e89b-12d3-a456-426614174000", "media_url": "https://images.unsplash.com/photo.jpg", "media_type": "image"}'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "مرحبا بك! ها هي صورة المنتج المطلوبة"
        assert p_id == "123e4567-e89b-12d3-a456-426614174000"
        assert url == "https://images.unsplash.com/photo.jpg"
        assert m_type == "image"

    def test_parse_json_in_markdown_code_fence(self):
        raw = """```json
{
  "reply_text": "هاهو السروال اللي طلبتي خويا",
  "product_id": "p-pant-1",
  "media_url": "https://cdn.shopify.com/products/pants.jpg",
  "media_type": "image"
}
```"""
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "هاهو السروال اللي طلبتي خويا"
        assert p_id == "p-pant-1"
        assert url == "https://cdn.shopify.com/products/pants.jpg"
        assert m_type == "image"

    def test_parse_null_media(self):
        raw = '{"reply_text": "السلام عليكم، مرحبا بك!", "media_url": null, "media_type": null}'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "السلام عليكم، مرحبا بك!"
        assert p_id is None
        assert url is None
        assert m_type is None

    def test_parse_plain_text_fallback(self):
        raw = "السلام عليكم، واش كاين شي مساعدة؟"
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "السلام عليكم، واش كاين شي مساعدة؟"
        assert p_id is None
        assert url is None
        assert m_type is None

    def test_parse_malformed_json_fallback(self):
        raw = '{"reply_text": "مرحبا", "media_url": broken_json'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert "مرحبا" in text
        assert p_id is None
        assert url is None
        assert m_type is None

    def test_parse_ssrf_unsafe_media_url_suppression(self):
        raw = '{"reply_text": "هاهي الصورة", "media_url": "http://localhost:8080/internal.png", "media_type": "image"}'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "هاهي الصورة"
        assert p_id is None
        assert url is None
        assert m_type is None

    def test_parse_truncated_without_opening_brace(self):
        # Scenario from Turn 3 screenshot
        raw = '"reply_text": "سمح لينا، ما عندناش تصويرة متوفرة حالياً لـ Lenovo IdeaPad 3.", "product_id": "a01f5e56-73a1-4200-a000-000000000000"'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "سمح لينا، ما عندناش تصويرة متوفرة حالياً لـ Lenovo IdeaPad 3."
        assert p_id == "a01f5e56-73a1-4200-a000-000000000000"
        assert "reply_text" not in text
        assert "product_id" not in text

    def test_parse_truncated_without_closing_brace(self):
        # Scenario from Turn 4 screenshot
        raw = '{\n"reply_text": "تفضل، هادي هي تصويرة ديال MacBook Air M4:",\n"product_id": "dfc1efb4-28b9-42b0-804d-9971f96ec441"'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "تفضل، هادي هي تصويرة ديال MacBook Air M4:"
        assert p_id == "dfc1efb4-28b9-42b0-804d-9971f96ec441"
        assert "reply_text" not in text
        assert "{" not in text

    def test_parse_hard_fallback_on_complete_corruption(self):
        from app.main import DEFAULT_HARD_FALLBACK_REPLY
        # Completely corrupted or truncated in first 5 characters
        for bad_input in ["{", '{"', '":', "", None, "  ", '{"reply_text": ""}']:
            text, p_id, url, m_type = parse_agent_reply(bad_input)
            assert text == DEFAULT_HARD_FALLBACK_REPLY
            assert p_id is None
            assert url is None

    def test_regex_extraction_handles_unescaped_inner_quote(self):
        """Simulate Gemini output with an unescaped inch-mark quote inside the value."""
        raw = '{"reply_text": "الشاشة ديالو 15.6" بوصة و RAM قوي", "product_id": "p1"}'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert "بوصة و RAM قوي" in text
        assert "15.6" in text
        assert p_id == "p1"
        assert "reply_text" not in text

    def test_parse_media_type_string_literal_null_is_normalized(self):
        raw = '{"reply_text": "هاهي الصورة", "media_url": "https://example.com/p.jpg", "media_type": "null"}'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "هاهي الصورة"
        assert url == "https://example.com/p.jpg"
        assert m_type == "image"

    def test_parse_media_type_when_media_url_is_none(self):
        raw = '{"reply_text": "ما كايناش صورة", "media_url": null, "media_type": "image"}'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert text == "ما كايناش صورة"
        assert url is None
        assert m_type is None

    def test_regex_extraction_extra_keys_with_unescaped_quote(self):
        raw = '{"reply_text": "شاشة ديال 15.6" بوصة", "confidence": 0.9, "product_id": "p1"}'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert '"confidence"' not in text and 'product_id' not in text
        assert "15.6" in text
        assert "بوصة" in text
        assert p_id == "p1"

    def test_parse_media_type_whitelist_and_synonyms(self):
        raw = '{"reply_text": "هاهو", "media_url": "https://example.com/p.jpg", "media_type": "image/jpeg", "product_id": "undefined"}'
        text, p_id, url, m_type = parse_agent_reply(raw)
        assert p_id is None
        assert url == "https://example.com/p.jpg"
        assert m_type == "image"

        raw_na = '{"reply_text": "هاهو", "media_url": "N/A", "media_type": "photo", "product_id": "n/a"}'
        text_na, p_id_na, url_na, m_type_na = parse_agent_reply(raw_na)
        assert p_id_na is None
        assert url_na is None
        assert m_type_na is None





