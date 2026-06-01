import pytest

from app.main import (
    WA_STATUS_AWAITING_SCAN,
    WA_STATUS_DISCONNECTED,
    WA_STATUS_READY,
    whatsapp_refresh_should_connect_first,
)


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
