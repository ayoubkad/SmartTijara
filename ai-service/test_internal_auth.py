import pytest
from httpx import ASGITransport, AsyncClient

from app.main import (
    _inject_internal_auth_headers,
    _is_placeholder_internal_secret,
    app,
)


def test_placeholder_and_short_internal_secrets_are_rejected():
    for bad in (
        "",
        "too-short",
        "smarttijara-internal-service-secret-at-least-32-chars-2026!",
        "please-change-me-at-least-32-characters-long",
        "example-internal-secret-at-least-32-characters",
    ):
        assert _is_placeholder_internal_secret(bad) is True

    assert _is_placeholder_internal_secret("9f8b7c6d5e4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c") is False


def test_internal_auth_header_never_leaks_to_external_urls(monkeypatch):
    monkeypatch.setenv("GATEWAY_INTERNAL_URL", "http://api-gateway:8080")
    monkeypatch.setenv("SMARTTIJARA_INTERNAL_API_SECRET", "9f8b7c6d5e4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c")

    gw = _inject_internal_auth_headers("http://api-gateway:8080/api/internal/orders", {})
    assert gw["headers"]["X-SmartTijara-Internal-Secret"] == "9f8b7c6d5e4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c"

    external = _inject_internal_auth_headers("https://evil.example.com/api/internal/v1/chat/completions", {})
    assert "headers" not in external

    external_notify = _inject_internal_auth_headers("https://evil.example.com/api/webhook/notify-seller", {})
    assert "headers" not in external_notify


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "method,path",
    [
        ("POST", "/ingest"),
        ("POST", "/ingest/batch"),
        ("DELETE", "/ingest/22222222-2222-4222-8222-222222222222/11111111-1111-4111-8111-111111111111"),
        ("POST", "/chat"),
        ("POST", "/api/v1/whatsapp/refresh?merchant_id=22222222-2222-4222-8222-222222222222"),
        ("GET", "/api/admin/dlq/list"),
        ("POST", "/api/admin/dlq/replay"),
    ],
)
async def test_internal_and_admin_endpoints_reject_missing_or_wrong_secret(method, path):
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as unauthenticated:
        resp_missing = await unauthenticated.request(method, path, json={})
        assert resp_missing.status_code == 401
        assert resp_missing.headers.get("cache-control") == "no-store"

        resp_wrong = await unauthenticated.request(
            method,
            path,
            json={},
            headers={"X-SmartTijara-Internal-Secret": "wrong-secret-value-at-least-32-chars-long"},
        )
        assert resp_wrong.status_code == 401
