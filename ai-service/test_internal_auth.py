import pytest

from app.config import get_gateway_internal_headers, is_gateway_internal_url


@pytest.mark.parametrize("secret", [None, "", "short-private-value", "a" * 40,
    "smarttijara-internal-service-secret-at-least-32-chars-2026!"])
def test_missing_weak_and_public_internal_secrets_are_rejected_without_disclosure(monkeypatch, secret):
    for key in ("SMARTTIJARA_INTERNAL_API_SECRET", "INTERNAL_SERVICE_SECRET", "INTERNAL_API_SECRET"):
        monkeypatch.delenv(key, raising=False)
    if secret is not None:
        monkeypatch.setenv("SMARTTIJARA_INTERNAL_API_SECRET", secret)
    with pytest.raises(RuntimeError) as error:
        get_gateway_internal_headers()
    assert str(error.value) == (
        "SMARTTIJARA_INTERNAL_API_SECRET must be an explicit, non-default secret of at least 32 bytes")


def test_explicit_secret_uses_shared_configured_header(monkeypatch):
    monkeypatch.setenv("SMARTTIJARA_INTERNAL_API_SECRET", "test-only-internal-service-secret-32-bytes")
    monkeypatch.setenv("SMARTTIJARA_INTERNAL_API_HEADER", "X-Test-Internal-Secret")
    assert get_gateway_internal_headers() == {
        "X-Test-Internal-Secret": "test-only-internal-service-secret-32-bytes"}


@pytest.mark.parametrize("destination", [
    "http://external.example/api/internal/chat/log-message",
    "http://api-gateway:8080.evil.example/api/internal/chat/log-message",
    "http://external.example/api/webhook/notify-seller",
    "http://api-gateway:8080/api/products",
])
def test_credentials_only_go_to_configured_gateway_internal_paths(destination):
    assert not is_gateway_internal_url(destination, "http://api-gateway:8080")


def test_configured_gateway_internal_url_is_allowed():
    assert is_gateway_internal_url("http://api-gateway:8080/api/internal/chat/log-message",
                                   "http://api-gateway:8080")


@pytest.mark.asyncio
async def test_service_startup_rejects_missing_secret_before_opening_pool(monkeypatch):
    from app.main import app, lifespan
    for key in ("SMARTTIJARA_INTERNAL_API_SECRET", "INTERNAL_SERVICE_SECRET", "INTERNAL_API_SECRET"):
        monkeypatch.delenv(key, raising=False)
    with pytest.raises(RuntimeError, match="SMARTTIJARA_INTERNAL_API_SECRET must be"):
        async with lifespan(app):
            pytest.fail("Service must not start without an explicit internal secret")
