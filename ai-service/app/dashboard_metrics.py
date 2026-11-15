"""Dashboard overview metrics aggregation, PostgreSQL queries, and Redis cache management."""
from __future__ import annotations

import asyncio
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
import json
import logging
import sys
from typing import Any, List, Literal, Optional
import uuid
from zoneinfo import ZoneInfo

from fastapi import HTTPException
from pydantic import BaseModel, Field

log = logging.getLogger("app.main")

DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:"
DASHBOARD_CACHE_TTL_CONNECTED_SEC = 1800
DASHBOARD_CACHE_TTL_DISCONNECTED_SEC = 1800
DASHBOARD_CACHE_FRESH_TTL_SEC = max(
    DASHBOARD_CACHE_TTL_CONNECTED_SEC,
    DASHBOARD_CACHE_TTL_DISCONNECTED_SEC,
)
DASHBOARD_CACHE_STALE_RETENTION_SEC = DASHBOARD_CACHE_FRESH_TTL_SEC * 12

DASHBOARD_OVERVIEW_POSTGRES_QUERY = """
WITH conv_metrics AS (
    SELECT
        COUNT(*) FILTER (WHERE status = 'REQUIRES_ATTENTION') AS requires_attention_count,
        COUNT(*) FILTER (WHERE status = 'HOT_LEAD') AS hot_leads_count,
        COUNT(*) FILTER (WHERE status = 'AI_HANDLING') AS ai_handling_count,
        COUNT(*) FILTER (WHERE status = 'RESOLVED' AND updated_at >= $2) AS resolved_today_count,
        COUNT(*) FILTER (
            WHERE last_message_id IS NOT NULL OR last_message IS NOT NULL
        ) AS whatsapp_conversations_count,
        COUNT(*) FILTER (
            WHERE (last_message_id IS NOT NULL OR last_message IS NOT NULL)
              AND EXISTS (
                SELECT 1
                FROM orders converted_order
                WHERE converted_order.seller_id = conversations.seller_id
                  AND converted_order.status != 'CANCELLED'
                  AND converted_order.conversation_id = conversations.id
            )
        ) AS converted_customers_count,
        COUNT(*) FILTER (
            WHERE (last_message_id IS NOT NULL OR last_message IS NOT NULL)
              AND created_at >= $3 AND created_at <= $4
        ) AS weekly_conversations_count,
        COUNT(*) FILTER (WHERE status = 'HOT_LEAD' AND updated_at >= $3 AND updated_at <= $4) AS weekly_hot_leads_count,
        COUNT(*) FILTER (WHERE status = 'RESOLVED' AND updated_at >= $3 AND updated_at <= $4) AS weekly_resolved_count,
        COUNT(*) AS customers_count,
        MAX(last_activity) AS last_message_at
    FROM conversations
    WHERE seller_id = $1::uuid
),
order_metrics AS (
    SELECT
        COUNT(*) AS confirmed_orders_count,
        COALESCE(SUM(total_amount), 0.00) AS confirmed_revenue,
        COUNT(*) FILTER (WHERE created_at >= $2) AS orders_today_count,
        COALESCE(SUM(total_amount) FILTER (WHERE created_at >= $2), 0.00) AS revenue_today,
        COUNT(*) FILTER (WHERE created_at >= $3 AND created_at <= $4) AS weekly_orders_count,
        COALESCE(SUM(total_amount) FILTER (WHERE created_at >= $3 AND created_at <= $4), 0.00) AS weekly_revenue,
        COUNT(*) FILTER (WHERE created_at >= $5 AND created_at < $3) AS prev_weekly_orders_count,
        COALESCE(SUM(total_amount) FILTER (WHERE created_at >= $5 AND created_at < $3), 0.00) AS prev_weekly_revenue
    FROM orders
    WHERE seller_id = $1::uuid
      AND status != 'CANCELLED'
),
urgent_conversations AS (
    SELECT COALESCE (
        jsonb_agg(
            jsonb_build_object(
                'id', id, 'customer_name', customer_name, 'phone', customer_phone,
                'channel', channel, 'provider_external_id', provider_external_id,
                'last_message_content', last_message, 'classification', status, 'updated_at', updated_at
            )
            ORDER BY updated_at DESC
        ), '[]'::jsonb
    ) AS rows
    FROM (
        SELECT id, customer_name, customer_phone, channel, provider_external_id, last_message, status, updated_at
        FROM conversations
        WHERE seller_id = $1::uuid
          AND status = 'REQUIRES_ATTENTION'
        ORDER BY updated_at DESC
        LIMIT 5
    ) urgent
)
SELECT
    conv_metrics.requires_attention_count,
    conv_metrics.hot_leads_count,
    conv_metrics.ai_handling_count,
    conv_metrics.resolved_today_count,
    conv_metrics.converted_customers_count,
    conv_metrics.whatsapp_conversations_count,
    conv_metrics.weekly_conversations_count,
    conv_metrics.weekly_hot_leads_count,
    conv_metrics.weekly_resolved_count,
    conv_metrics.customers_count,
    conv_metrics.last_message_at,
    order_metrics.confirmed_orders_count,
    order_metrics.confirmed_revenue,
    order_metrics.orders_today_count,
    order_metrics.revenue_today,
    order_metrics.weekly_orders_count,
    order_metrics.weekly_revenue,
    order_metrics.prev_weekly_orders_count,
    order_metrics.prev_weekly_revenue,
    urgent_conversations.rows::text AS urgent_conversations
FROM conv_metrics
CROSS JOIN order_metrics
CROSS JOIN urgent_conversations;
"""

DASHBOARD_DAILY_ORDERS_QUERY = """
SELECT
    (created_at AT TIME ZONE 'Africa/Casablanca')::date AS order_date,
    COUNT(*) AS orders_count,
    COALESCE(SUM(total_amount), 0.00) AS daily_revenue
FROM orders
WHERE seller_id = $1::uuid
  AND status != 'CANCELLED'
  AND created_at >= $2
GROUP BY 1;
"""

dashboard_locks: dict[str, asyncio.Lock] = {}
dashboard_locks_lock = asyncio.Lock()
dashboard_refresh_tasks: dict[str, asyncio.Task[Any]] = {}
dashboard_refresh_tasks_lock = asyncio.Lock()


def _sanitize(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and hasattr(main_mod, name):
        return getattr(main_mod, name)
    return default


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


class MetricSummary(BaseModel):
    requires_attention_count: int
    hot_leads_count: int
    ai_handling_count: int
    resolved_today_count: int
    converted_customers_count: int = 0
    whatsapp_conversations_count: int = 0
    confirmed_orders_count: int = 0
    orders_today_count: int = 0
    confirmed_revenue: float = 0.0
    revenue_today: float = 0.0
    average_order_value: Optional[float] = None
    trend_percentage: Optional[float] = None


class DailyPoint(BaseModel):
    day: str
    orders: int
    revenue: float


class UrgentConversationOut(BaseModel):
    id: uuid.UUID
    customer_name: Optional[str]
    phone: Optional[str] = None
    channel: Literal["WHATSAPP", "INSTAGRAM"] = "WHATSAPP"
    provider_external_id: Optional[str] = None
    last_message_content: Optional[str]
    classification: str
    updated_at: datetime


class PerformanceWeeklySummary(BaseModel):
    conversations_count: int
    hot_leads_count: int
    resolved_count: int
    orders_count: int = 0
    revenue: float = 0.0


class DashboardMetricsCachePayload(BaseModel):
    """Postgres-backed dashboard slice. WhatsApp/agent flags are never cached."""

    cache_version: int = 6
    cached_at: str = Field(default_factory=utc_now_iso)
    last_message_at: Optional[str] = None
    metrics: MetricSummary
    urgent_conversations: List[UrgentConversationOut]
    performance_weekly: PerformanceWeeklySummary
    orders_daily: List[DailyPoint] = Field(default_factory=list)
    customers_count: int = 0


WhatsAppConnectivityState = Literal[
    "CONNECTED", "AWAITING_SCAN", "CONNECTING", "DISCONNECTED", "DISCONNECTED_MANUAL", "ERROR"
]


class DashboardOverviewResponse(BaseModel):
    agent_online: bool
    whatsapp_connected: bool
    whatsapp_qrcode: Optional[str] = None
    connectivity_state: WhatsAppConnectivityState = "DISCONNECTED"
    state_revision: int = 0
    qr_updated_at: Optional[str] = None
    qr_stale: bool = False
    last_message_at: Optional[str]
    metrics: MetricSummary
    urgent_conversations: List[UrgentConversationOut]
    performance_weekly: PerformanceWeeklySummary
    orders_daily: List[DailyPoint] = Field(default_factory=list)
    customers_count: int = 0


@dataclass(frozen=True)
class DashboardOverviewParams:
    agent_online: bool
    wa_status: Any
    last_message_at: Optional[str]
    metrics: MetricSummary
    urgent_conversations: List[UrgentConversationOut]
    performance_weekly: PerformanceWeeklySummary
    orders_daily: Optional[List[DailyPoint]] = None
    customers_count: int = 0


def parse_utc_datetime(value: Any) -> Optional[datetime]:
    if isinstance(value, datetime):
        parsed = value
    elif isinstance(value, str):
        try:
            parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        except ValueError:
            return None
    else:
        return None
    if parsed.tzinfo is None:
        return parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


def datetime_to_utc_iso(value: Any) -> Optional[str]:
    parsed = parse_utc_datetime(value)
    return parsed.isoformat().replace("+00:00", "Z") if parsed is not None else None


def _is_legacy_cache_payload(payload: dict[str, Any]) -> bool:
    if payload.get("cache_version") != 6:
        return True
    if "whatsapp_connected" in payload or "whatsapp_qrcode" in payload:
        return True
    cached_metrics = payload.get("metrics")
    if not isinstance(cached_metrics, dict):
        return True
    return "converted_customers_count" not in cached_metrics or "whatsapp_conversations_count" not in cached_metrics


def load_dashboard_metrics_cache(cached_data: str, merchant_id: str) -> Optional[DashboardMetricsCachePayload]:
    if not cached_data:
        return None
    try:
        payload = json.loads(cached_data)
    except Exception as exc:
        log.warning("Corrupted dashboard metrics cache for merchant %s: %s", _sanitize(merchant_id), _sanitize(exc))
        return None
    if not isinstance(payload, dict) or "performance_weekly" not in payload:
        log.info("Dashboard overview cache payload is stale for merchant %s; refreshing from Postgres.", merchant_id)
        return None
    if _is_legacy_cache_payload(payload):
        log.info("Dashboard overview cache payload is legacy for merchant %s; refreshing from Postgres.", merchant_id)
        return None
    try:
        return DashboardMetricsCachePayload.model_validate(payload)
    except Exception:
        log.info("Dashboard overview cache payload is invalid for merchant %s; refreshing from Postgres.", merchant_id)
        return None


def dashboard_metrics_cache_age_seconds(metrics_cache: DashboardMetricsCachePayload) -> Optional[float]:
    cached_at = parse_utc_datetime(metrics_cache.cached_at)
    if cached_at is None:
        return None
    return (datetime.now(timezone.utc) - cached_at).total_seconds()


def dashboard_metrics_cache_is_fresh(metrics_cache: DashboardMetricsCachePayload) -> bool:
    age_seconds = dashboard_metrics_cache_age_seconds(metrics_cache)
    return age_seconds is not None and age_seconds <= DASHBOARD_CACHE_FRESH_TTL_SEC


async def get_dashboard_merchant_lock(merchant_id: str) -> asyncio.Lock:
    async with dashboard_locks_lock:
        if merchant_id not in dashboard_locks:
            dashboard_locks[merchant_id] = asyncio.Lock()
        return dashboard_locks[merchant_id]


async def resolve_live_agent_online(redis: Any, merchant_id: str) -> bool:
    if redis is None:
        return True
    try:
        agent_status = await redis.get(f"smarttijara:agent:status:{merchant_id}")
        return agent_status != "offline"
    except Exception as exc:
        log.warning(f"Failed to fetch agent status from Redis: {exc}")
        return True


def build_dashboard_overview_response(params: Optional[DashboardOverviewParams] = None, **kwargs: Any) -> DashboardOverviewResponse:
    p = params if isinstance(params, DashboardOverviewParams) else DashboardOverviewParams(**kwargs)
    return DashboardOverviewResponse(
        agent_online=p.agent_online,
        whatsapp_connected=p.wa_status.whatsapp_connected,
        whatsapp_qrcode=p.wa_status.whatsapp_qrcode,
        connectivity_state=p.wa_status.connectivity_state,
        state_revision=p.wa_status.state_revision,
        qr_updated_at=p.wa_status.qr_updated_at,
        qr_stale=p.wa_status.qr_stale,
        last_message_at=p.last_message_at,
        metrics=p.metrics,
        urgent_conversations=p.urgent_conversations,
        performance_weekly=p.performance_weekly,
        orders_daily=p.orders_daily or [],
        customers_count=p.customers_count,
    )


async def merge_dashboard_with_live_connectivity(
    redis: Any,
    merchant_id: str,
    metrics_cache: DashboardMetricsCachePayload,
) -> DashboardOverviewResponse:
    agent_online = await resolve_live_agent_online(redis, merchant_id)
    wa_status = await _collab("resolve_whatsapp_status")(merchant_id, redis)
    return build_dashboard_overview_response(
        DashboardOverviewParams(
            agent_online=agent_online,
            wa_status=wa_status,
            last_message_at=metrics_cache.last_message_at,
            metrics=metrics_cache.metrics,
            urgent_conversations=metrics_cache.urgent_conversations,
            performance_weekly=metrics_cache.performance_weekly,
            orders_daily=metrics_cache.orders_daily,
            customers_count=metrics_cache.customers_count,
        )
    )


def _decode_urgent_row(row: Any) -> UrgentConversationOut:
    row_data = dict(row)
    updated_at = parse_utc_datetime(row_data.get("updated_at"))
    if updated_at is None:
        raise ValueError("Dashboard urgent conversation row is missing updated_at")
    return UrgentConversationOut(
        id=row_data["id"],
        customer_name=row_data.get("customer_name"),
        phone=row_data.get("phone"),
        channel=row_data.get("channel", "WHATSAPP"),
        provider_external_id=row_data.get("provider_external_id"),
        last_message_content=row_data.get("last_message_content"),
        classification=row_data["classification"],
        updated_at=updated_at,
    )


def decode_dashboard_urgent_conversations(raw_urgent_rows: Any) -> List[UrgentConversationOut]:
    if raw_urgent_rows is None:
        return []
    urgent_rows = json.loads(raw_urgent_rows) if isinstance(raw_urgent_rows, str) else raw_urgent_rows
    return [_decode_urgent_row(row) for row in (urgent_rows or [])]


def _coerce_row_dict(row: Any) -> dict[str, Any]:
    if hasattr(row, "keys"):
        return dict(row)
    return row if isinstance(row, dict) else {}


def _int_metric(row_dict: dict[str, Any], key: str, fallback: int = 0) -> int:
    val = row_dict.get(key)
    return int(val if val is not None else fallback)


def _float_metric(row_dict: dict[str, Any], key: str, fallback: float = 0.0) -> float:
    val = row_dict.get(key)
    return float(val if val is not None else fallback)


def _compute_weekly_trend(weekly_orders: int, prev_weekly_orders: Any) -> Optional[float]:
    if prev_weekly_orders is None:
        return None
    prev_cnt = int(prev_weekly_orders)
    if prev_cnt <= 0:
        return None
    return round(((weekly_orders - prev_cnt) / prev_cnt) * 100.0, 1)


def _build_metric_summary(row_dict: dict[str, Any]) -> MetricSummary:
    orders_today = _int_metric(row_dict, "orders_today_count")
    rev_today = _float_metric(row_dict, "revenue_today")
    confirmed_orders = int(row_dict.get("confirmed_orders_count") or orders_today)
    confirmed_rev = float(row_dict.get("confirmed_revenue") or rev_today)
    aov = round(confirmed_rev / confirmed_orders, 2) if confirmed_orders > 0 else None
    weekly_orders = int(row_dict.get("weekly_orders_count") or orders_today)
    trend = _compute_weekly_trend(weekly_orders, row_dict.get("prev_weekly_orders_count"))

    return MetricSummary(
        requires_attention_count=_int_metric(row_dict, "requires_attention_count"),
        hot_leads_count=_int_metric(row_dict, "hot_leads_count"),
        ai_handling_count=_int_metric(row_dict, "ai_handling_count"),
        resolved_today_count=_int_metric(row_dict, "resolved_today_count"),
        converted_customers_count=_int_metric(row_dict, "converted_customers_count"),
        whatsapp_conversations_count=_int_metric(row_dict, "whatsapp_conversations_count"),
        confirmed_orders_count=confirmed_orders,
        orders_today_count=orders_today,
        confirmed_revenue=confirmed_rev,
        revenue_today=rev_today,
        average_order_value=aov,
        trend_percentage=trend,
    )


def _build_weekly_summary(row_dict: dict[str, Any]) -> PerformanceWeeklySummary:
    orders_today = _int_metric(row_dict, "orders_today_count")
    rev_today = _float_metric(row_dict, "revenue_today")
    return PerformanceWeeklySummary(
        conversations_count=_int_metric(row_dict, "weekly_conversations_count"),
        hot_leads_count=_int_metric(row_dict, "weekly_hot_leads_count"),
        resolved_count=_int_metric(row_dict, "weekly_resolved_count"),
        orders_count=int(row_dict.get("weekly_orders_count") or orders_today),
        revenue=float(row_dict.get("weekly_revenue") or rev_today),
    )


def _build_daily_points(daily_rows: Any, today_start_casa: Any) -> List[DailyPoint]:
    daily_map: dict[str, tuple[int, float]] = {}
    for entry in daily_rows or []:
        row_data = _coerce_row_dict(entry)
        daily_map[str(row_data.get("order_date"))] = (
            _int_metric(row_data, "orders_count"),
            _float_metric(row_data, "daily_revenue"),
        )
    base_casa = today_start_casa if today_start_casa is not None else datetime.now(timezone.utc)
    points: list[DailyPoint] = []
    for offset in range(6, -1, -1):
        day_str = (base_casa - timedelta(days=offset)).strftime("%Y-%m-%d")
        cnt, rev = daily_map.get(day_str, (0, 0.0))
        points.append(DailyPoint(day=day_str, orders=cnt, revenue=rev))
    return points


def build_dashboard_metrics_cache_payload(
    row: Any,
    daily_rows: Any = None,
    today_start_casa: Any = None,
) -> DashboardMetricsCachePayload:
    if row is None:
        raise ValueError("Dashboard overview aggregate query returned no row")
    row_dict = _coerce_row_dict(row)
    return DashboardMetricsCachePayload(
        cache_version=6,
        cached_at=utc_now_iso(),
        last_message_at=datetime_to_utc_iso(row_dict.get("last_message_at")),
        metrics=_build_metric_summary(row_dict),
        urgent_conversations=decode_dashboard_urgent_conversations(row_dict.get("urgent_conversations")),
        performance_weekly=_build_weekly_summary(row_dict),
        orders_daily=_build_daily_points(daily_rows, today_start_casa),
        customers_count=_int_metric(row_dict, "customers_count"),
    )


async def fetch_dashboard_metrics_cache_payload(merchant_id: str, db: Any) -> DashboardMetricsCachePayload:
    if db is None:
        raise HTTPException(status_code=503, detail="Database service temporarily unavailable")

    now_casa = datetime.now(ZoneInfo("Africa/Casablanca"))
    now_utc = datetime.now(timezone.utc)
    today_start_casa = now_casa.replace(hour=0, minute=0, second=0, microsecond=0)
    today_start = today_start_casa.astimezone(timezone.utc)
    current_start = now_utc - timedelta(days=7)

    async with db.acquire() as conn:
        row = await conn.fetchrow(
            DASHBOARD_OVERVIEW_POSTGRES_QUERY,
            merchant_id,
            today_start,
            current_start,
            now_utc,
            current_start - timedelta(days=7),
        )
        try:
            daily_rows = await conn.fetch(DASHBOARD_DAILY_ORDERS_QUERY, merchant_id, today_start - timedelta(days=6))
        except Exception as exc:
            log.warning("Could not fetch daily orders for merchant %s: %s", merchant_id, exc)
            daily_rows = []
    return build_dashboard_metrics_cache_payload(row, daily_rows=daily_rows, today_start_casa=today_start_casa)


async def store_dashboard_metrics_cache(
    redis: Any,
    cache_key: str,
    merchant_id: str,
    metrics_cache_payload: DashboardMetricsCachePayload,
) -> None:
    if redis is None:
        return
    try:
        await redis.setex(cache_key, DASHBOARD_CACHE_STALE_RETENTION_SEC, metrics_cache_payload.model_dump_json())
    except Exception as redis_err:
        log.warning("Redis write failure for dashboard metrics cache merchant=%s: %s", _sanitize(merchant_id), _sanitize(redis_err))


async def _is_cached_metrics_fresh_in_redis(redis: Any, cache_key: str, merchant_id: str) -> bool:
    if redis is None:
        return False
    try:
        cached_data = await redis.get(cache_key)
        metrics_cache = load_dashboard_metrics_cache(cached_data, merchant_id) if cached_data else None
        return metrics_cache is not None and dashboard_metrics_cache_is_fresh(metrics_cache)
    except Exception as redis_err:
        log.warning("Redis read failure before dashboard background refresh merchant=%s: %s", _sanitize(merchant_id), _sanitize(redis_err))
        return False


async def refresh_dashboard_metrics_cache(merchant_id: str, db: Any, redis: Any, cache_key: str) -> None:
    merchant_lock = await get_dashboard_merchant_lock(merchant_id)
    async with merchant_lock:
        if await _is_cached_metrics_fresh_in_redis(redis, cache_key, merchant_id):
            return
        log.info("Refreshing dashboard overview metrics cache in background for merchant %s", merchant_id)
        metrics_cache_payload = await fetch_dashboard_metrics_cache_payload(merchant_id, db)
        await store_dashboard_metrics_cache(redis, cache_key, merchant_id, metrics_cache_payload)


def _attach_refresh_cleanup(task: asyncio.Task[Any], merchant_id: str) -> None:
    def _cleanup_refresh_task(done_task: asyncio.Task) -> None:
        if dashboard_refresh_tasks.get(merchant_id) is done_task:
            dashboard_refresh_tasks.pop(merchant_id, None)
        try:
            done_task.result()
        except Exception as refresh_err:
            log.warning("Dashboard overview background refresh failed merchant=%s: %s", _sanitize(merchant_id), _sanitize(refresh_err))

    task.add_done_callback(_cleanup_refresh_task)


async def schedule_dashboard_metrics_refresh(merchant_id: str, db: Any, redis: Any, cache_key: str) -> None:
    if redis is None:
        return
    async with dashboard_refresh_tasks_lock:
        existing_task = dashboard_refresh_tasks.get(merchant_id)
        if existing_task is not None and not existing_task.done():
            return
        task = asyncio.create_task(refresh_dashboard_metrics_cache(merchant_id, db, redis, cache_key))
        dashboard_refresh_tasks[merchant_id] = task
    _attach_refresh_cleanup(task, merchant_id)


async def cached_dashboard_metrics_payload_or_none(ctx: Optional[dict[str, Any]] = None, **kwargs: Any) -> Optional[DashboardMetricsCachePayload]:
    params = ctx if isinstance(ctx, dict) else kwargs
    cached_data = params.get("cached_data")
    if not cached_data:
        return None
    merchant_id = params["merchant_id"]
    metrics_cache = load_dashboard_metrics_cache(cached_data, merchant_id)
    if metrics_cache is None:
        return None
    cache_source = params["cache_source"]
    if dashboard_metrics_cache_is_fresh(metrics_cache):
        log.info("Dashboard overview metrics cache hit (%s) for merchant %s", cache_source, merchant_id)
        return metrics_cache
    log.info("Dashboard overview metrics cache stale hit (%s) for merchant %s; serving stale and refreshing asynchronously", cache_source, merchant_id)
    await schedule_dashboard_metrics_refresh(merchant_id, params["db"], params["redis"], params["cache_key"])
    return metrics_cache


async def try_read_cached_dashboard_metrics(ctx: dict[str, Any]) -> Optional[DashboardMetricsCachePayload]:
    redis = ctx["redis"]
    if redis is None:
        return None
    try:
        cached_data = await redis.get(ctx["cache_key"])
        return await cached_dashboard_metrics_payload_or_none({**ctx, "cached_data": cached_data})
    except Exception as redis_err:
        log.warning(f"Redis read failure ({ctx['cache_source']}, fallback to DB): {redis_err}")
        return None
