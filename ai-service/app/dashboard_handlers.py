"""Dashboard overview, WhatsApp connectivity/refresh, SSE, and DLQ FastAPI router and re-exports."""
from __future__ import annotations

import logging
import sys
from typing import Any, Optional

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel

from app.dashboard_metrics import (
    DASHBOARD_CACHE_FRESH_TTL_SEC, DASHBOARD_CACHE_STALE_RETENTION_SEC,
    DASHBOARD_CACHE_TTL_CONNECTED_SEC, DASHBOARD_CACHE_TTL_DISCONNECTED_SEC,
    DASHBOARD_DAILY_ORDERS_QUERY, DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX,
    DASHBOARD_OVERVIEW_POSTGRES_QUERY, DailyPoint, DashboardMetricsCachePayload,
    DashboardOverviewParams, DashboardOverviewResponse, MetricSummary,
    PerformanceWeeklySummary, UrgentConversationOut, WhatsAppConnectivityState,
    build_dashboard_metrics_cache_payload, build_dashboard_overview_response,
    cached_dashboard_metrics_payload_or_none, dashboard_locks, dashboard_locks_lock,
    dashboard_metrics_cache_age_seconds, dashboard_metrics_cache_is_fresh,
    dashboard_refresh_tasks, dashboard_refresh_tasks_lock, datetime_to_utc_iso,
    decode_dashboard_urgent_conversations, fetch_dashboard_metrics_cache_payload,
    get_dashboard_merchant_lock, load_dashboard_metrics_cache,
    merge_dashboard_with_live_connectivity, parse_utc_datetime,
    refresh_dashboard_metrics_cache, resolve_live_agent_online,
    schedule_dashboard_metrics_refresh, store_dashboard_metrics_cache,
    try_read_cached_dashboard_metrics, utc_now_iso,
)
from app.db import postgres_db
from app.internal_security import require_internal_service_secret
from app.metrics import CHAT_DEAD_LETTER_LENGTH
from app.whatsapp_status_handlers import (
    EVOLUTION_CONNECTED_STATES, EVOLUTION_DISCONNECTED_STATES, EVOLUTION_HTTP_TIMEOUT_SEC,
    QR_STALE_AFTER_SECONDS, WA_STATUS_AWAITING_SCAN, WA_STATUS_DISCONNECTED, WA_STATUS_READY,
    WHATSAPP_EVENTS_CHANNEL_PREFIX, WHATSAPP_LEGACY_QR_KEY_PREFIX, WHATSAPP_QR_KEY_PREFIX,
    WHATSAPP_QR_UPDATED_AT_KEY_PREFIX, WHATSAPP_REFRESH_FINALIZE_LUA,
    WHATSAPP_REFRESH_LOCK_KEY_PREFIX, WHATSAPP_REFRESH_LOCK_TTL_SEC,
    WHATSAPP_REVISION_KEY_PREFIX, WHATSAPP_STATUS_KEY_PREFIX, WhatsAppStatusResponse,
    _evolution_message_indicates_failure, _extract_evolution_connection_state,
    _normalize_evolution_state, build_whatsapp_events_stream, evolution_instance_connect,
    evolution_instance_restart, evolution_restart_response_indicates_failure,
    finalize_whatsapp_refresh_redis, is_qr_expired, map_connectivity_state,
    perform_whatsapp_refresh, read_canonical_whatsapp_status_for_refresh,
    read_qr_updated_at, read_redis_wa_status_raw, read_whatsapp_qrcode,
    read_whatsapp_state_revision, resolve_whatsapp_status, whatsapp_refresh_lock_key,
    whatsapp_refresh_should_connect_first,
)

log = logging.getLogger("app.main")


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and hasattr(main_mod, name):
        return getattr(main_mod, name)
    return default


class DlqReplayRequest(BaseModel):
    entry_id: Optional[str] = None
    filter_term: Optional[str] = None
    batch_size: int = 5
    dry_run: bool = False
    force: bool = False


async def get_db():
    pg = _collab("postgres_db", postgres_db)
    await pg.ensure_pool()
    return pg.pool


async def get_redis():
    return _collab("dashboard_redis")


router = APIRouter()


async def _refill_dashboard_metrics_cache(merchant_id: str, db: Any, redis: Any, cache_key: str) -> DashboardMetricsCachePayload:
    merchant_lock = await get_dashboard_merchant_lock(merchant_id)
    async with merchant_lock:
        cached = await try_read_cached_dashboard_metrics({
            "redis": redis, "cache_key": cache_key, "merchant_id": merchant_id, "db": db, "cache_source": "Double-Checked",
        })
        if cached is not None:
            return cached
        log.info(f"Dashboard overview cache miss/failure for merchant {merchant_id}. Querying Postgres.")
        try:
            payload = await fetch_dashboard_metrics_cache_payload(merchant_id, db)
        except Exception as db_err:
            log.exception(f"Failed to query database for dashboard overview: {db_err}")
            raise HTTPException(status_code=500, detail="Database query failure")
        await store_dashboard_metrics_cache(redis, cache_key, merchant_id, payload)
        return payload


@router.get("/api/v1/dashboard/overview", response_model=DashboardOverviewResponse)
async def get_dashboard_overview(merchant_id: str, db=Depends(get_db), redis=Depends(get_redis)):
    cache_key = f"{DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX}{merchant_id}"
    payload = await try_read_cached_dashboard_metrics({
        "redis": redis, "cache_key": cache_key, "merchant_id": merchant_id, "db": db, "cache_source": "Fast Path",
    })
    if payload is None:
        payload = await _refill_dashboard_metrics_cache(merchant_id, db, redis, cache_key)
    return await merge_dashboard_with_live_connectivity(redis, merchant_id, payload)


@router.get("/api/v1/settings/whatsapp-status", response_model=WhatsAppStatusResponse)
async def get_whatsapp_status(merchant_id: str, redis=Depends(get_redis)):
    return await _collab("resolve_whatsapp_status", resolve_whatsapp_status)(merchant_id, redis)


@router.get("/api/v1/settings/whatsapp-events")
async def stream_whatsapp_events(merchant_id: str):
    """SSE stream: pushes Redis pub/sub events when WhatsApp connectivity changes."""
    return build_whatsapp_events_stream(merchant_id, _collab("dashboard_redis"))


@router.post("/api/v1/whatsapp/refresh", dependencies=[Depends(require_internal_service_secret)])
async def refresh_whatsapp_instance(merchant_id: str):
    """State-driven WhatsApp refresh with distributed Redis lock and Evolution connect fallback."""
    return await perform_whatsapp_refresh(merchant_id, _collab("dashboard_redis"))


async def _build_dlq_item(entry_id: str, data: dict[str, Any], filter_term: Optional[str], helpers: dict[str, Any]) -> Optional[dict[str, Any]]:
    err = data.get("final_error", "")
    corr = data.get("correlation_id", "")
    phone = data.get("sender_phone", "")
    seller = data.get("seller_id", "")
    raw_msgs = helpers["parse_raw_messages"](data.get("raw_messages"))
    first_msg = raw_msgs[0] if raw_msgs else {}
    content_snippet = (first_msg.get("content") or "")[:80].replace("\n", " ")
    if filter_term:
        corpus = f"{err} {corr} {phone} {seller} {content_snippet}".lower()
        if filter_term.lower() not in corpus:
            return None
    verdict, row = await helpers["check_conversation_drift"](helpers["pool"], seller, phone, first_msg.get("timestamp") or 0.0)
    return {
        "entry_id": entry_id,
        "correlation_id": corr,
        "sender_phone": phone,
        "seller_id": seller,
        "final_error": err,
        "content_snippet": content_snippet,
        "verdict": verdict,
        "is_eligible": verdict in ("ELIGIBLE", "NO_DB_RECORD"),
        "conversation_status": row.get("status") if row else None,
        "last_activity": str(row.get("last_activity")) if row else None,
    }


@router.get("/api/admin/dlq/list", dependencies=[Depends(require_internal_service_secret)])
async def list_dlq_entries(filter_term: Optional[str] = None):
    from scripts.replay_dlq import DEAD_LETTER_KEY, check_conversation_drift, parse_raw_messages

    redis = _collab("dashboard_redis")
    pg = _collab("postgres_db", postgres_db)
    entries = await redis.xrange(DEAD_LETTER_KEY, "-", "+")
    CHAT_DEAD_LETTER_LENGTH.set(float(len(entries)))
    helpers = {"check_conversation_drift": check_conversation_drift, "parse_raw_messages": parse_raw_messages, "pool": pg.pool}
    items = [item for item in [await _build_dlq_item(eid, data, filter_term, helpers) for eid, data in entries] if item is not None]
    return {"total_in_dlq": len(entries), "matching_count": len(items), "entries": items}


@router.post("/api/admin/dlq/replay", dependencies=[Depends(require_internal_service_secret)])
async def replay_dlq_entries(req: DlqReplayRequest):
    from scripts.replay_dlq import run_replay

    redis = _collab("dashboard_redis")
    pg = _collab("postgres_db", postgres_db)
    return await run_replay(
        redis=redis, pool=pg.pool, entry_id=req.entry_id, filter_term=req.filter_term,
        batch_size=req.batch_size, dry_run=req.dry_run, force=req.force,
    )
