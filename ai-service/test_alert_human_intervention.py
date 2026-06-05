import pytest
from unittest.mock import AsyncMock, MagicMock, patch

from app.main import alert_human_intervention, _parse_escalation_response


def test_parse_escalation_response_empty_body():
    resp = MagicMock()
    resp.content = b""
    assert _parse_escalation_response(resp) == {}


def test_parse_escalation_response_json():
    resp = MagicMock()
    resp.content = b'{"outcome":"IGNORED","reason":"SELLER_DELETED"}'
    resp.json.return_value = {"outcome": "IGNORED", "reason": "SELLER_DELETED"}
    assert _parse_escalation_response(resp)["reason"] == "SELLER_DELETED"


@pytest.mark.asyncio
async def test_alert_human_intervention_logs_ignored(caplog):
    import logging

    caplog.set_level(logging.INFO)
    mock_response = MagicMock()
    mock_response.content = (
        b'{"outcome":"IGNORED","reason":"SELLER_DELETED","conversationId":null}'
    )
    mock_response.json.return_value = {
        "outcome": "IGNORED",
        "reason": "SELLER_DELETED",
        "conversationId": None,
    }
    mock_response.raise_for_status = MagicMock()

    mock_client = AsyncMock()
    mock_client.post = AsyncMock(return_value=mock_response)
    mock_client.__aenter__ = AsyncMock(return_value=mock_client)
    mock_client.__aexit__ = AsyncMock(return_value=None)

    with patch("httpx.AsyncClient", return_value=mock_client):
        await alert_human_intervention("seller-1", "212600000000", "ERR-1", "quota exceeded")

    assert "acknowledged but not applied" in caplog.text
    assert "SELLER_DELETED" in caplog.text
    assert "escalation applied" not in caplog.text


@pytest.mark.asyncio
async def test_alert_human_intervention_logs_applied(caplog):
    import logging

    caplog.set_level(logging.INFO)
    mock_response = MagicMock()
    mock_response.content = (
        b'{"outcome":"APPLIED","reason":null,"conversationId":"abc-123"}'
    )
    mock_response.json.return_value = {
        "outcome": "APPLIED",
        "reason": None,
        "conversationId": "abc-123",
    }
    mock_response.raise_for_status = MagicMock()

    mock_client = AsyncMock()
    mock_client.post = AsyncMock(return_value=mock_response)
    mock_client.__aenter__ = AsyncMock(return_value=mock_client)
    mock_client.__aexit__ = AsyncMock(return_value=None)

    with patch("httpx.AsyncClient", return_value=mock_client):
        await alert_human_intervention("seller-1", "212600000000", "ERR-2", "timeout")

    assert "escalation applied" in caplog.text
    assert "abc-123" in caplog.text
