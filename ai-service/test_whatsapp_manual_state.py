import pytest
from unittest.mock import AsyncMock, patch
from fastapi import HTTPException
from app.main import map_connectivity_state, resolve_whatsapp_status, refresh_whatsapp_instance, finalize_whatsapp_refresh_redis

@pytest.mark.parametrize('state,expected', [('READY','CONNECTED'),('DISCONNECTED','DISCONNECTED'),('DISCONNECTED_MANUAL','DISCONNECTED_MANUAL'),('PENDING_ONBOARDING','CONNECTING'),('PROVISIONING','CONNECTING'),('FAILED','ERROR')])
def test_state_distinguishes_intention(state, expected):
    assert map_connectivity_state(state) == expected

@pytest.mark.asyncio
async def test_manual_disconnection_hides_old_qr():
    redis=AsyncMock()
    redis.get.side_effect=lambda key: 'DISCONNECTED_MANUAL' if ':wa:status:' in key else 'stale-qr' if ':qr:' in key else None
    status=await resolve_whatsapp_status('merchant',redis)
    assert status.connectivity_state == 'DISCONNECTED_MANUAL'
    assert not status.whatsapp_connected
    assert status.whatsapp_qrcode is None

@pytest.mark.asyncio
async def test_legacy_refresh_respects_manual_intention():
    redis=AsyncMock();redis.set.return_value=True;redis.get.return_value='DISCONNECTED_MANUAL'
    with patch('app.main.dashboard_redis',redis), patch('app.main.evolution_instance_connect',new_callable=AsyncMock) as connect, patch('app.main.evolution_instance_restart',new_callable=AsyncMock) as restart:
        with pytest.raises(HTTPException) as error:
            await refresh_whatsapp_instance('merchant')
    assert error.value.status_code == 409
    connect.assert_not_awaited();restart.assert_not_awaited()
    redis.eval.assert_not_awaited()
    redis.delete.assert_awaited_once()

@pytest.mark.asyncio
async def test_refresh_finalize_uses_atomic_state_and_revision_guard():
    redis=AsyncMock()
    await finalize_whatsapp_refresh_redis(redis,'merchant','DISCONNECTED',12)
    args=redis.eval.await_args.args
    assert args[1] == 5
    assert args[-2:] == ('DISCONNECTED','12')
    assert 'DISCONNECTED_MANUAL' in args[0]
    redis.set.assert_not_awaited()

@pytest.mark.asyncio
async def test_missing_redis_cache_cannot_override_persisted_manual_intention():
    redis=AsyncMock();redis.set.return_value=True;redis.get.return_value=None
    with patch('app.main.dashboard_redis',redis), patch('app.main.read_canonical_whatsapp_status_for_refresh',new_callable=AsyncMock,return_value='DISCONNECTED_MANUAL'), patch('app.main.evolution_instance_connect',new_callable=AsyncMock) as connect:
        with pytest.raises(HTTPException) as error:
            await refresh_whatsapp_instance('a75fb482-5acc-4c21-9086-e093666814d1')
    assert error.value.status_code == 409
    connect.assert_not_awaited();redis.eval.assert_not_awaited()
