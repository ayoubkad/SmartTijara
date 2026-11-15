"""WhatsApp connectivity state resolution, QR/SSE event streams, and Evolution instance refresh."""
from __future__ import annotations

import asyncio
from datetime import datetime, timezone
import logging
import os
import sys
from typing import Any, Optional
import uuid

from fastapi import HTTPException
from fastapi.responses import StreamingResponse
import httpx
from pydantic import BaseModel

from app.dashboard_metrics import WhatsAppConnectivityState
from app.db import postgres_db

log = logging.getLogger("app.main")

WHATSAPP_STATUS_KEY_PREFIX = "smarttijara:wa:status:"
WHATSAPP_QR_KEY_PREFIX = "smarttijara:wa:qr:"
WHATSAPP_LEGACY_QR_KEY_PREFIX = "smarttijara:whatsapp:qrcode:"
WHATSAPP_REVISION_KEY_PREFIX = "smarttijara:wa:revision:"
WHATSAPP_QR_UPDATED_AT_KEY_PREFIX = "smarttijara:wa:qr:updated_at:"
WHATSAPP_EVENTS_CHANNEL_PREFIX = "smarttijara:wa:events:"
WHATSAPP_REFRESH_LOCK_KEY_PREFIX = "lock:whatsapp:refresh:"
WHATSAPP_REFRESH_LOCK_TTL_SEC = 10
EVOLUTION_HTTP_TIMEOUT_SEC = 30.0
EVOLUTION_CONNECTED_STATES = frozenset({"open", "connected"})
EVOLUTION_DISCONNECTED_STATES = frozenset(
    {
        "close", "closed", "disconnected", "disconnect", "refused",
        "logout", "logged_out", "unpaired", "not_found", "destroyed", "conflict",
    }
)
WA_STATUS_READY = "READY"
WA_STATUS_DISCONNECTED = "DISCONNECTED"
WA_STATUS_AWAITING_SCAN = "AWAITING_SCAN"
QR_STALE_AFTER_SECONDS = 130

WHATSAPP_REFRESH_FINALIZE_LUA = """
local current = redis.call('GET', KEYS[1]) or ''
local revision = redis.call('GET', KEYS[4]) or '0'
if current == 'DISCONNECTED_MANUAL' or current ~= ARGV[1] or revision ~= ARGV[2] then return 0 end
redis.call('SET', KEYS[1], 'DISCONNECTED')
redis.call('DEL', KEYS[2], KEYS[3])
redis.call('INCR', KEYS[4])
redis.call('PUBLISH', KEYS[5], 'instance.refresh')
return 1
"""

_CONNECTIVITY_STATE_MAP: dict[str, WhatsAppConnectivityState] = {
    WA_STATUS_READY: "CONNECTED",
    WA_STATUS_AWAITING_SCAN: "AWAITING_SCAN",
    "DISCONNECTED_MANUAL": "DISCONNECTED_MANUAL",
    "PENDING": "CONNECTING",
    "PENDING_ONBOARDING": "CONNECTING",
    "PROVISIONING": "CONNECTING",
    "FAILED": "ERROR",
}
_EVOLUTION_FAILURE_MARKERS = (
    "not connected", "disconnected", "not open", "session closed", "connection closed",
    "logged out", "logout", "unpaired", "not initialized", "not initialise",
    "unable to restart", "cannot restart", "baileys", "error", "failed", "failure",
)
_EVOLUTION_FAILED_STATUS_TEXTS = frozenset({"error", "failed", "failure", "disconnected", "close", "closed"})


class WhatsAppStatusResponse(BaseModel):
    whatsapp_connected: bool
    whatsapp_qrcode: Optional[str] = None
    connectivity_state: WhatsAppConnectivityState = "DISCONNECTED"
    state_revision: int = 0
    qr_updated_at: Optional[str] = None
    qr_stale: bool = False


def _sanitize(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and hasattr(main_mod, name):
        return getattr(main_mod, name)
    return default


def _strip_optional_str(value: Any) -> Optional[str]:
    return (value.strip() or None) if isinstance(value, str) else None


async def read_whatsapp_qrcode(redis: Any, merchant_id: str) -> Optional[str]:
    for prefix in (WHATSAPP_QR_KEY_PREFIX, WHATSAPP_LEGACY_QR_KEY_PREFIX):
        qr_value = _strip_optional_str(await redis.get(f"{prefix}{merchant_id}"))
        if qr_value:
            return qr_value
    return None


async def read_whatsapp_state_revision(redis: Any, merchant_id: str) -> int:
    if redis is None:
        return 0
    try:
        raw = await redis.get(f"{WHATSAPP_REVISION_KEY_PREFIX}{merchant_id}")
        return int(raw) if raw is not None else 0
    except Exception as exc:
        log.warning(f"Failed to fetch WhatsApp state revision: {exc}")
        return 0


async def read_qr_updated_at(redis: Any, merchant_id: str) -> Optional[str]:
    if redis is None:
        return None
    try:
        return _strip_optional_str(await redis.get(f"{WHATSAPP_QR_UPDATED_AT_KEY_PREFIX}{merchant_id}"))
    except Exception as exc:
        log.warning(f"Failed to fetch WhatsApp QR updated timestamp: {exc}")
        return None


def is_qr_expired(qr_updated_at: Optional[str]) -> bool:
    if not qr_updated_at:
        return False
    try:
        updated_at = datetime.fromisoformat(qr_updated_at.replace("Z", "+00:00"))
        if updated_at.tzinfo is None:
            updated_at = updated_at.replace(tzinfo=timezone.utc)
        return (datetime.now(timezone.utc) - updated_at).total_seconds() > QR_STALE_AFTER_SECONDS
    except Exception:
        return False


def map_connectivity_state(wa_status_raw: Optional[str]) -> WhatsAppConnectivityState:
    return _CONNECTIVITY_STATE_MAP.get(wa_status_raw or "", "DISCONNECTED")


async def read_redis_wa_status_raw(redis: Any, merchant_id: str) -> Optional[str]:
    if redis is None:
        return None
    try:
        return _strip_optional_str(await redis.get(f"{WHATSAPP_STATUS_KEY_PREFIX}{merchant_id}"))
    except Exception as exc:
        log.warning("Failed to read WhatsApp status from Redis merchant=%s: %s", _sanitize(merchant_id), _sanitize(exc))
        return None


def whatsapp_refresh_should_connect_first(wa_status_raw: Optional[str]) -> bool:
    """Disconnected / awaiting scan (or unknown) must use connect, not restart."""
    if not wa_status_raw or not wa_status_raw.strip():
        return True
    return wa_status_raw.strip().upper() in (WA_STATUS_DISCONNECTED, WA_STATUS_AWAITING_SCAN)


def whatsapp_refresh_lock_key(merchant_id: str) -> str:
    return f"{WHATSAPP_REFRESH_LOCK_KEY_PREFIX}{merchant_id}"


def _normalize_evolution_state(value: Any) -> Optional[str]:
    if value is None or isinstance(value, bool):
        return None
    return str(value).strip().lower() or None


def _first_normalized_state(mapping: dict[str, Any], keys: tuple[str, ...]) -> Optional[str]:
    for key in keys:
        normalized = _normalize_evolution_state(mapping.get(key))
        if normalized:
            return normalized
    return None


def _extract_evolution_connection_state(payload: dict) -> Optional[str]:
    top = _first_normalized_state(payload, ("state", "connectionStatus", "connection_state"))
    if top:
        return top
    instance = payload.get("instance")
    if isinstance(instance, dict):
        return _first_normalized_state(instance, ("state", "connectionStatus", "status"))
    return None


def _evolution_message_indicates_failure(message: str) -> bool:
    lower = message.lower()
    if "restarted" in lower and "error" not in lower:
        if "fail" not in lower:
            return False
    return any(marker in lower for marker in _EVOLUTION_FAILURE_MARKERS)


def _evolution_status_indicates_failure(status: Any) -> bool:
    if isinstance(status, bool):
        return status is False
    if not isinstance(status, (int, str)):
        return False
    status_text = str(status).strip().lower()
    if status_text in _EVOLUTION_FAILED_STATUS_TEXTS:
        return True
    return status_text.isdigit() and int(status_text) >= 400


def _evolution_message_field_indicates_failure(message: Any) -> bool:
    if isinstance(message, str):
        return _evolution_message_indicates_failure(message)
    if isinstance(message, list):
        return any(isinstance(item, str) and _evolution_message_indicates_failure(item) for item in message)
    return False


def _evolution_flags_indicate_failure(payload: dict[str, Any]) -> bool:
    if payload.get("error") is True or payload.get("success") is False:
        return True
    return _evolution_status_indicates_failure(payload.get("status"))


def _dict_restart_response_indicates_failure(payload: dict[str, Any]) -> bool:
    if _evolution_flags_indicate_failure(payload):
        return True
    connection_state = _extract_evolution_connection_state(payload)
    if connection_state and connection_state in EVOLUTION_DISCONNECTED_STATES:
        return True
    if _evolution_message_field_indicates_failure(payload.get("message")):
        return True
    nested = payload.get("response")
    return isinstance(nested, dict) and evolution_restart_response_indicates_failure(nested)


def evolution_restart_response_indicates_failure(payload: Any) -> bool:
    """Treat Evolution HTTP 200 error flags or non-open Baileys states as restart failures."""
    if payload is None:
        return False
    if isinstance(payload, list):
        return any(evolution_restart_response_indicates_failure(item) for item in payload)
    if not isinstance(payload, dict):
        return False
    return _dict_restart_response_indicates_failure(payload)


async def evolution_instance_connect(client: httpx.AsyncClient, connect_url: str, headers: dict) -> None:
    response = await client.get(connect_url, headers=headers, timeout=EVOLUTION_HTTP_TIMEOUT_SEC)
    response.raise_for_status()


def _safe_response_json(response: httpx.Response) -> Any:
    try:
        return response.json()
    except Exception:
        return None


async def evolution_instance_restart(
    client: httpx.AsyncClient,
    restart_url: str,
    connect_url: str,
    headers: dict,
) -> str:
    """Returns 'restart', 'connect_fallback', or 'connect_fallback_false_positive'."""
    connect_fn = _collab("evolution_instance_connect", evolution_instance_connect)
    try:
        response = await client.put(restart_url, headers=headers, timeout=EVOLUTION_HTTP_TIMEOUT_SEC)
        if response.status_code == 404:
            response = await client.post(restart_url, headers=headers, timeout=EVOLUTION_HTTP_TIMEOUT_SEC)
        response.raise_for_status()
        if evolution_restart_response_indicates_failure(_safe_response_json(response)):
            log.warning("Evolution restart HTTP 200 with anomalous body for %s — connect fallback", _sanitize(restart_url))
            await connect_fn(client, connect_url, headers)
            return "connect_fallback_false_positive"
        return "restart"
    except httpx.HTTPStatusError as error:
        if error.response is not None and error.response.status_code == 400:
            log.warning("Evolution restart returned 400 for %s — falling back to connect", _sanitize(restart_url))
            await connect_fn(client, connect_url, headers)
            return "connect_fallback"
        raise


async def finalize_whatsapp_refresh_redis(
    redis: Any, merchant_id: str, prior_status: Optional[str], prior_revision: int
) -> None:
    if redis is None:
        return
    try:
        await redis.eval(
            WHATSAPP_REFRESH_FINALIZE_LUA,
            5,
            f"{WHATSAPP_STATUS_KEY_PREFIX}{merchant_id}",
            f"{WHATSAPP_QR_KEY_PREFIX}{merchant_id}",
            f"{WHATSAPP_LEGACY_QR_KEY_PREFIX}{merchant_id}",
            f"{WHATSAPP_REVISION_KEY_PREFIX}{merchant_id}",
            f"{WHATSAPP_EVENTS_CHANNEL_PREFIX}{merchant_id}",
            prior_status or "",
            str(prior_revision),
        )
    except Exception as exc:
        log.warning("Failed to finalize Redis state after WhatsApp refresh merchant=%s: %s", _sanitize(merchant_id), _sanitize(exc))


async def _read_redis_whatsapp_fields(redis: Any, merchant_id: str) -> tuple[Optional[str], Optional[str], int, Optional[str]]:
    if redis is None:
        return None, None, 0, None
    wa_status_raw = await read_redis_wa_status_raw(redis, merchant_id)
    try:
        whatsapp_qrcode = await read_whatsapp_qrcode(redis, merchant_id)
    except Exception as exc:
        log.warning(f"Failed to fetch WhatsApp QR code from Redis: {exc}")
        whatsapp_qrcode = None
    state_revision = await read_whatsapp_state_revision(redis, merchant_id)
    qr_updated_at = await read_qr_updated_at(redis, merchant_id)
    return wa_status_raw, whatsapp_qrcode, state_revision, qr_updated_at


async def resolve_whatsapp_status(merchant_id: str, redis: Any) -> WhatsAppStatusResponse:
    wa_status_raw, whatsapp_qrcode, state_revision, qr_updated_at = await _read_redis_whatsapp_fields(redis, merchant_id)
    connectivity_state = map_connectivity_state(wa_status_raw)
    whatsapp_connected = connectivity_state == "CONNECTED"
    if whatsapp_connected or connectivity_state == "DISCONNECTED_MANUAL":
        whatsapp_qrcode = None
    qr_stale = not whatsapp_connected and not whatsapp_qrcode and is_qr_expired(qr_updated_at)
    return WhatsAppStatusResponse(
        whatsapp_connected=whatsapp_connected,
        whatsapp_qrcode=whatsapp_qrcode,
        connectivity_state=connectivity_state,
        state_revision=state_revision,
        qr_updated_at=qr_updated_at,
        qr_stale=qr_stale,
    )


async def read_canonical_whatsapp_status_for_refresh(merchant_id: str) -> Optional[str]:
    try:
        seller_id = uuid.UUID(merchant_id)
    except ValueError as error:
        raise HTTPException(status_code=400, detail="Identifiant marchand invalide.") from error
    pg = _collab("postgres_db", postgres_db)
    try:
        await asyncio.wait_for(pg.ensure_pool(), timeout=3.0)
        if pg.pool is None:
            raise RuntimeError("pool unavailable")
        async with pg.pool.acquire() as connection:
            return await connection.fetchval("SELECT whatsapp_status FROM sellers WHERE id = $1", seller_id)
    except Exception as error:
        log.warning("Canonical WhatsApp status unavailable error=%s", type(error).__name__)
        raise HTTPException(status_code=503, detail="État WhatsApp indisponible. Réessayez dans quelques instants.") from error


async def _run_evolution_refresh_call(client: httpx.AsyncClient, ctx: dict[str, Any]) -> str:
    if ctx["connect_first"]:
        await _collab("evolution_instance_connect", evolution_instance_connect)(client, ctx["connect_url"], ctx["headers"])
        return "connect"
    return await _collab("evolution_instance_restart", evolution_instance_restart)(
        client, ctx["restart_url"], ctx["connect_url"], ctx["headers"]
    )


async def _dispatch_evolution_http(ctx: dict[str, Any]) -> str:
    shared_client_fn = _collab("_http_client_or_none")
    shared_client = shared_client_fn() if shared_client_fn is not None else None
    if shared_client is not None:
        return await _run_evolution_refresh_call(shared_client, ctx)
    async with httpx.AsyncClient() as client:
        return await _run_evolution_refresh_call(client, ctx)


def _map_evolution_http_exception(merchant_id: str, error: Exception) -> HTTPException:
    if isinstance(error, httpx.TimeoutException):
        log.error("Evolution API timeout during WhatsApp refresh merchant=%s: %s", _sanitize(merchant_id), type(error).__name__)
        return HTTPException(status_code=504, detail="Evolution API : délai d'attente dépassé (connexion Baileys lente).")
    if isinstance(error, httpx.HTTPStatusError):
        status_code = error.response.status_code if error.response is not None else 502
        log.error("Evolution API HTTP error during WhatsApp refresh merchant=%s status=%s", _sanitize(merchant_id), status_code)
        return HTTPException(status_code=status_code, detail="Erreur de communication avec Evolution API.")
    if isinstance(error, httpx.RequestError):
        log.error("Evolution API network error during WhatsApp refresh merchant=%s: %s", _sanitize(merchant_id), type(error).__name__)
        return HTTPException(status_code=503, detail="Evolution API injoignable.")
    log.exception("Unexpected error during WhatsApp refresh merchant=%s: %s", _sanitize(merchant_id), _sanitize(error))
    return HTTPException(status_code=500, detail="Erreur interne lors de la communication avec l'instance WhatsApp.")


async def _execute_evolution_refresh(ctx: dict[str, Any]) -> str:
    try:
        return await _dispatch_evolution_http(ctx)
    except HTTPException:
        raise
    except Exception as error:
        raise _map_evolution_http_exception(ctx["merchant_id"], error) from error


def _format_sse_message_data(data: Any) -> str:
    if isinstance(data, bytes):
        return data.decode("utf-8")
    return str(data) if data is not None else ""


def build_whatsapp_events_stream(merchant_id: str, redis: Any) -> StreamingResponse:
    channel = f"{WHATSAPP_EVENTS_CHANNEL_PREFIX}{merchant_id}"

    async def event_stream():
        pubsub = redis.pubsub()
        await pubsub.subscribe(channel)
        try:
            yield "event: ready\ndata: subscribed\n\n"
            while True:
                message = await pubsub.get_message(ignore_subscribe_messages=True, timeout=25.0)
                if message is None:
                    yield ": heartbeat\n\n"
                elif message.get("type") == "message":
                    yield f"event: state-change\ndata: {_format_sse_message_data(message.get('data'))}\n\n"
        finally:
            await pubsub.unsubscribe(channel)
            await pubsub.aclose()

    return StreamingResponse(
        event_stream(),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "Connection": "keep-alive", "X-Accel-Buffering": "no"},
    )


async def _ensure_not_manually_disconnected(redis: Any, merchant_id: str) -> Optional[str]:
    wa_status_raw = await read_redis_wa_status_raw(redis, merchant_id)
    if wa_status_raw == "DISCONNECTED_MANUAL":
        raise HTTPException(status_code=409, detail="WhatsApp a été déconnecté volontairement. Utilisez l’action Reconnecter dans SmartTijara.")
    canonical_reader = _collab("read_canonical_whatsapp_status_for_refresh", read_canonical_whatsapp_status_for_refresh)
    if await canonical_reader(merchant_id) == "DISCONNECTED_MANUAL":
        raise HTTPException(status_code=409, detail="WhatsApp a été déconnecté volontairement. Utilisez l’action Reconnecter dans SmartTijara.")
    return wa_status_raw


def _build_evolution_refresh_ctx(merchant_id: str, wa_status_raw: Optional[str]) -> dict[str, Any]:
    evo_url = os.getenv("EVOLUTION_API_URL", "http://evolution:8080").rstrip("/")
    evo_key = os.getenv("EVOLUTION_API_KEY", "")
    instance_name = f"smarttijara-{merchant_id}"
    headers = {"Content-Type": "application/json"}
    if evo_key:
        headers["apikey"] = evo_key
    connect_first = _collab("whatsapp_refresh_should_connect_first", whatsapp_refresh_should_connect_first)(wa_status_raw)
    log.info(
        "WhatsApp refresh merchant=%s instance=%s redis_status=%s strategy=%s",
        _sanitize(merchant_id), _sanitize(instance_name), _sanitize(wa_status_raw or "MISSING"),
        "connect" if connect_first else "restart",
    )
    return {
        "merchant_id": merchant_id,
        "connect_first": connect_first,
        "connect_url": f"{evo_url}/instance/connect/{instance_name}",
        "restart_url": f"{evo_url}/instance/restart/{instance_name}",
        "headers": headers,
    }


async def _release_refresh_lock(redis: Any, lock_key: str, merchant_id: str) -> None:
    try:
        await redis.delete(lock_key)
    except Exception as error:
        log.warning("Failed to release WhatsApp refresh lock merchant=%s: %s", _sanitize(merchant_id), _sanitize(error))


async def perform_whatsapp_refresh(merchant_id: str, redis: Any) -> dict[str, Any]:
    if redis is None:
        raise HTTPException(status_code=503, detail="Redis indisponible pour l'opération de rafraîchissement WhatsApp.")
    lock_key = _collab("whatsapp_refresh_lock_key", whatsapp_refresh_lock_key)(merchant_id)
    lock_acquired = False
    try:
        lock_acquired = await redis.set(lock_key, "true", nx=True, ex=WHATSAPP_REFRESH_LOCK_TTL_SEC)
        if not lock_acquired:
            raise HTTPException(status_code=429, detail="Une opération de rafraîchissement est déjà en cours pour cette instance. Veuillez patienter.")
        wa_status_raw = await _ensure_not_manually_disconnected(redis, merchant_id)
        prior_revision = await read_whatsapp_state_revision(redis, merchant_id)
        evolution_action = await _execute_evolution_refresh(_build_evolution_refresh_ctx(merchant_id, wa_status_raw))
        await _collab("finalize_whatsapp_refresh_redis", finalize_whatsapp_refresh_redis)(redis, merchant_id, wa_status_raw, prior_revision)
        return {
            "status": "success",
            "message": f"WhatsApp refresh completed via {evolution_action} (prior_state={wa_status_raw or 'MISSING'}).",
            "evolution_action": evolution_action,
            "prior_whatsapp_status": wa_status_raw,
        }
    finally:
        if lock_acquired:
            await _release_refresh_lock(redis, lock_key, merchant_id)
