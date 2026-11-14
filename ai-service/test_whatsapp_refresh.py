import os
import pytest
from unittest.mock import AsyncMock, MagicMock, patch

import httpx
from httpx import ASGITransport, AsyncClient

from app.main import (
    WA_STATUS_AWAITING_SCAN,
    WA_STATUS_DISCONNECTED,
    WA_STATUS_READY,
    WHATSAPP_REFRESH_LOCK_KEY_PREFIX,
    WHATSAPP_STATUS_KEY_PREFIX,
    app,
    evolution_restart_response_indicates_failure,
    whatsapp_refresh_lock_key,
    whatsapp_refresh_should_connect_first,
)

MERCHANT_ID = "a75fb482-5acc-4c21-9086-e093666814d1"
INTERNAL_HEADERS = {
    os.getenv("SMARTTIJARA_INTERNAL_API_HEADER", "X-SmartTijara-Internal-Secret"): os.getenv(
        "SMARTTIJARA_INTERNAL_API_SECRET", "pytest-internal-secret-at-least-32-chars-ok"
    )
}


@pytest.fixture(autouse=True)
def canonical_status_boundary():
    with patch("app.main.read_canonical_whatsapp_status_for_refresh", new_callable=AsyncMock) as status:
        status.return_value = WA_STATUS_DISCONNECTED
        yield status


@pytest.mark.parametrize(
    "wa_status,expected",
    [
        (None, True),
        ("", True),
        ("   ", True),
        (WA_STATUS_DISCONNECTED, True),
        (WA_STATUS_AWAITING_SCAN, True),
        ("disconnected", True),
        ("awaiting_scan", True),
        (WA_STATUS_READY, False),
        ("READY", False),
        ("PROVISIONING", False),
    ],
)
def test_whatsapp_refresh_should_connect_first(wa_status, expected):
    assert whatsapp_refresh_should_connect_first(wa_status) is expected


@pytest.mark.parametrize(
    "payload,expected",
    [
        (None, False),
        ({"error": False, "message": "Instance restarted"}, False),
        ({"error": True, "message": "Session not open"}, True),
        ({"success": False, "message": "Unable to restart"}, True),
        ({"instance": {"instanceName": "x", "state": "open"}}, False),
        ({"instance": {"instanceName": "x", "state": "close"}}, True),
        ({"state": "refused"}, True),
        ({"message": "Connection closed"}, True),
        ({"message": "Instance restarted"}, False),
        ({"status": 404, "response": {"message": ["Not Found"]}}, True),
    ],
)
def test_evolution_restart_response_indicates_failure(payload, expected):
    assert evolution_restart_response_indicates_failure(payload) is expected


@pytest.mark.asyncio
async def test_whatsapp_refresh_returns_429_when_lock_not_acquired():
    mock_redis = AsyncMock()
    mock_redis.set.return_value = None

    with patch("app.main.dashboard_redis", mock_redis):
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as unauthenticated:
            unauth_resp = await unauthenticated.post(f"/api/v1/whatsapp/refresh?merchant_id={MERCHANT_ID}")
            assert unauth_resp.status_code == 401
        async with AsyncClient(transport=transport, base_url="http://test", headers=INTERNAL_HEADERS) as client:
            response = await client.post(
                f"/api/v1/whatsapp/refresh?merchant_id={MERCHANT_ID}",
            )

    assert response.status_code == 429
    assert "déjà en cours" in response.json()["detail"]
    mock_redis.set.assert_awaited_once_with(
        whatsapp_refresh_lock_key(MERCHANT_ID),
        "true",
        nx=True,
        ex=10,
    )
    mock_redis.delete.assert_not_awaited()


@pytest.mark.asyncio
async def test_whatsapp_refresh_releases_lock_on_evolution_timeout():
    mock_redis = AsyncMock()
    mock_redis.set.return_value = True
    mock_redis.get.return_value = WA_STATUS_DISCONNECTED

    with patch("app.main.dashboard_redis", mock_redis):
        with patch("httpx.AsyncClient") as mock_client_cls:
            mock_client = AsyncMock()
            mock_client.__aenter__.return_value = mock_client
            mock_client.__aexit__.return_value = None
            mock_client.get.side_effect = httpx.TimeoutException("timed out")
            mock_client_cls.return_value = mock_client

            transport = ASGITransport(app=app)
            async with AsyncClient(transport=transport, base_url="http://test", headers=INTERNAL_HEADERS) as client:
                response = await client.post(
                    f"/api/v1/whatsapp/refresh?merchant_id={MERCHANT_ID}",
                )

    assert response.status_code == 504
    mock_redis.delete.assert_awaited_once_with(
        f"{WHATSAPP_REFRESH_LOCK_KEY_PREFIX}{MERCHANT_ID}",
    )
    finalize_status_calls = [
        call
        for call in mock_redis.set.await_args_list
        if call.args[0] == f"{WHATSAPP_STATUS_KEY_PREFIX}{MERCHANT_ID}"
    ]
    assert not finalize_status_calls


@pytest.mark.asyncio
async def test_whatsapp_refresh_false_positive_restart_falls_back_to_connect():
    mock_redis = AsyncMock()
    mock_redis.set.return_value = True
    mock_redis.get.return_value = WA_STATUS_READY

    restart_response = MagicMock()
    restart_response.status_code = 200
    restart_response.raise_for_status = MagicMock()
    restart_response.json.return_value = {"error": True, "message": "Session closed"}

    connect_response = MagicMock()
    connect_response.raise_for_status = MagicMock()

    with patch("app.main.dashboard_redis", mock_redis):
        with patch("httpx.AsyncClient") as mock_client_cls:
            mock_client = AsyncMock()
            mock_client.__aenter__.return_value = mock_client
            mock_client.__aexit__.return_value = None
            mock_client.put.return_value = restart_response
            mock_client.get.return_value = connect_response
            mock_client_cls.return_value = mock_client

            transport = ASGITransport(app=app)
            async with AsyncClient(transport=transport, base_url="http://test", headers=INTERNAL_HEADERS) as client:
                response = await client.post(
                    f"/api/v1/whatsapp/refresh?merchant_id={MERCHANT_ID}",
                )

    assert response.status_code == 200
    assert response.json()["evolution_action"] == "connect_fallback_false_positive"
    mock_client.get.assert_awaited_once()
    mock_redis.delete.assert_any_await(
        f"{WHATSAPP_REFRESH_LOCK_KEY_PREFIX}{MERCHANT_ID}",
    )
