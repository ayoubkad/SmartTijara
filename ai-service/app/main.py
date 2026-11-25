"""FastAPI composition root, middleware wiring, top-level entrypoints, and backward-compatible re-exports."""
import asyncio
from contextlib import asynccontextmanager
import logging
import os
import random
import re
from types import SimpleNamespace
import time
from typing import Any, Dict, List, Optional
import uuid

from fastapi import Depends, FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
from google.genai import types
from prometheus_fastapi_instrumentator import Instrumentator
import httpx
import redis.asyncio as aioredis

from app.ai_fallback import SAFE_REPLIES
from app.chat_worker import chat_worker
from app.checkout_response_policy import review_cart_completeness, review_informational_reply
from app.conversation_intent import guard_tool, message_order_key
from app.dashboard_auth import DashboardAuthMiddleware
from app.db import get_seller_catalog_context, postgres_db, redis_store, vector_db
from app.langfuse_tracing import (
    enter_langfuse_observation,
    exit_langfuse_observation,
    gemini_usage_details,
    get_langfuse,
    init_langfuse,
    mark_langfuse_observation_error,
    safe_seller_id,
    safe_user_id,
    shutdown_langfuse,
    start_langfuse_observation,
    update_langfuse_observation,
)
from app.metrics import (
    AI_FALLBACK_CREATED_TOTAL,
    AI_GENERATION_DEGRADED_TOTAL,
    AI_GENERATION_FAILED_TOTAL,
    AI_GENERATION_SUCCESS_TOTAL,
    AI_INFERENCE_CONCURRENCY_WAIT,
    AI_INFERENCE_DURATION,
    AI_INFERENCE_IN_FLIGHT,
    AI_PROVIDER_429_TOTAL,
    AI_RETRY_TOTAL,
    InstrumentedRedis,
)
from app.pending_basket import PendingBasketStore
from app.url_validator import is_safe_public_https_url
from app.whatsapp_purchase import review_mutation
from app.worker import ingestion_worker
from app.worker_readiness import worker_is_ready

logging.basicConfig(level=logging.INFO)
if os.getenv("SMARTTIJARA_PRIVATE_LOGS", "false").lower() == "true":
    from app.private_logging import enable_private_logging
    enable_private_logging()
log = logging.getLogger(__name__)

from app.chat_orchestration import (  # noqa: E402
    TurnToolRunner, _PrivateChannelLogFilter, _ai_call_state, _chat_with_agent,
    _chat_with_agent_batch, _checked_model_response, _continue_chat_tools,
    _langfuse_span_for_batch, _private_channel_turn, _private_context_request,
    _private_history_count, _private_model_calls, _private_turn_request, _run_chat_generation,
)
from app.checkout_orchestration import (  # noqa: E402
    ORDER_TOOL_ALIASES, _validated_purchase_evidence, _validated_purchase_intent,
    invoke_order_tools_to_gateway, prepare_checkout_to_gateway, review_checkout_turn,
)
from app.conversation_context import (  # noqa: E402
    HYBRID_SEARCH_CACHE_KEY_PREFIX, HYBRID_SEARCH_CACHE_TTL_SEC, SELLER_UUID_REGEX,
    WHATSAPP_REGEX, BufferedMessage, ChatHistoryMessage, ChatMessageFragment, ChatRequest,
    _trace_instagram_context, cached_hybrid_search, hybrid_search_cache_key,
    normalize_moroccan_phone_py, normalize_phone, resolve_order_delivery_phone,
)
from app.dashboard_handlers import (  # noqa: E402
    DASHBOARD_CACHE_FRESH_TTL_SEC, DASHBOARD_CACHE_STALE_RETENTION_SEC,
    DASHBOARD_CACHE_TTL_CONNECTED_SEC, DASHBOARD_CACHE_TTL_DISCONNECTED_SEC,
    DASHBOARD_DAILY_ORDERS_QUERY, DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX,
    DASHBOARD_OVERVIEW_POSTGRES_QUERY, EVOLUTION_CONNECTED_STATES, EVOLUTION_DISCONNECTED_STATES,
    EVOLUTION_HTTP_TIMEOUT_SEC, QR_STALE_AFTER_SECONDS, WA_STATUS_AWAITING_SCAN,
    WA_STATUS_DISCONNECTED, WA_STATUS_READY, WHATSAPP_EVENTS_CHANNEL_PREFIX,
    WHATSAPP_LEGACY_QR_KEY_PREFIX, WHATSAPP_QR_KEY_PREFIX, WHATSAPP_QR_UPDATED_AT_KEY_PREFIX,
    WHATSAPP_REFRESH_FINALIZE_LUA, WHATSAPP_REFRESH_LOCK_KEY_PREFIX,
    WHATSAPP_REFRESH_LOCK_TTL_SEC, WHATSAPP_REVISION_KEY_PREFIX, WHATSAPP_STATUS_KEY_PREFIX,
    DailyPoint, DashboardMetricsCachePayload, DashboardOverviewResponse, DlqReplayRequest,
    MetricSummary, PerformanceWeeklySummary, UrgentConversationOut, WhatsAppConnectivityState,
    WhatsAppStatusResponse, _evolution_message_indicates_failure,
    _extract_evolution_connection_state, _normalize_evolution_state,
    build_dashboard_metrics_cache_payload, build_dashboard_overview_response,
    cached_dashboard_metrics_payload_or_none, dashboard_locks, dashboard_locks_lock,
    dashboard_metrics_cache_age_seconds, dashboard_metrics_cache_is_fresh,
    dashboard_refresh_tasks, dashboard_refresh_tasks_lock, datetime_to_utc_iso,
    decode_dashboard_urgent_conversations, evolution_instance_connect,
    evolution_instance_restart, evolution_restart_response_indicates_failure,
    fetch_dashboard_metrics_cache_payload, finalize_whatsapp_refresh_redis,
    get_dashboard_merchant_lock, get_dashboard_overview, get_db, get_redis,
    get_whatsapp_status, is_qr_expired, list_dlq_entries, load_dashboard_metrics_cache,
    map_connectivity_state, merge_dashboard_with_live_connectivity, parse_utc_datetime,
    read_canonical_whatsapp_status_for_refresh, read_qr_updated_at, read_redis_wa_status_raw,
    read_whatsapp_qrcode, read_whatsapp_state_revision, refresh_dashboard_metrics_cache,
    refresh_whatsapp_instance, replay_dlq_entries, resolve_live_agent_online,
    resolve_whatsapp_status, router as dashboard_router, schedule_dashboard_metrics_refresh,
    store_dashboard_metrics_cache, stream_whatsapp_events, utc_now_iso,
    whatsapp_refresh_lock_key, whatsapp_refresh_should_connect_first,
)
from app.ingestion_handlers import (  # noqa: E402
    BatchIngestItem, BatchIngestRequest, BatchIngestResponse, IngestRequest,
    delete_product, ingest_batch, ingest_product, router as ingestion_router,
)
from app.internal_security import (  # noqa: E402
    _LEGACY_DEFAULT_INTERNAL_SECRET, _inject_internal_auth_headers,
    _is_placeholder_internal_secret, get_gateway_internal_base_url,
    get_gateway_internal_headers, require_internal_service_secret,
)
from app.llm_clients import (  # noqa: E402
    AI_PROVIDER_ACQUIRE_LUA, AI_PROVIDER_CONCURRENCY, AI_PROVIDER_LIMIT_MODE,
    AI_PROVIDER_MAX_RPD, AI_PROVIDER_SLOT_TTL_SECONDS, AI_PROVIDER_WAIT_POLL_SECONDS,
    GEMINI_DEFAULT_DEADLINE_SECONDS, GEMINI_MODEL, GEMINI_SINGLE_CALL_TIMEOUT_SECONDS,
    HTTP_MAX_CONNECTIONS, HTTP_MAX_KEEPALIVE_CONNECTIONS, MAX_CHAT_MODEL_CALLS,
    MAX_CHAT_SEARCHES, MAX_CHAT_TOOL_CALLS_PER_RESPONSE, _acquire_distributed_provider_slot,
    _call_gemini_with_retry, _http_request, _invoke_gemini, _metric_channel,
    _model_failure_diagnostic, _provider_retry_wait, _safe_context_uuid,
    _sdk_failure_family, _timed_ai_step, _trace_model_call, _trace_pipeline,
    ai_provider_slot, build_gemini_client, build_http_client, call_gemini_with_retry,
    check_and_increment_daily_quota, gemini_response_output_summary,
    gemini_response_text_or_none, http_get, http_post, http_put,
)
from app.order_gateway_client import (  # noqa: E402
    GatewayOrderSubmission, _parse_escalation_response, alert_human_intervention,
    amend_order_to_gateway, download_audio_from_evolution, download_media_from_evolution,
    get_active_orders_context, items_signature_match, submit_gateway_order,
)
from app.prompt_builder import (  # noqa: E402
    amend_order_tool, extract_max_discount_percent, get_system_prompt,
    prepare_checkout_tool, search_store_tool, submit_order_tool,
    update_basket_tool, whatsapp_basket_tool,
)
from app.reply_guardrails import (  # noqa: E402
    ALLOWED_MEDIA_TYPES, ALNUM_RE, ARABIC_LETTER_RE, CLEAR_SOCIAL_KEYWORDS,
    DEFAULT_HARD_FALLBACK_REPLY, ESCALATION_MARKERS, LATIN_TOKEN_RE, LATIN_VOWELS,
    NULL_SYNONYMS, PRODUCT_KEYWORDS, _finalize_parsed_reply, _longest_latin_consonant_run,
    _safe_decode_json_string, content_first_text, detects_escalation_request,
    format_catalog_tool_result, has_product_intent, history_tail_matches,
    history_text_for_buffered_message, is_low_signal_text_message,
    parse_agent_reply, validate_media_url_against_products,
)
from app.wa_basket_session import (  # noqa: E402
    WhatsAppBasketSessionHandler, _basket_current, _basket_state,
    _basket_stock_rejection, _basket_uncertain, _close_basket,
    _edit_pending_basket, _invoke_wa_order_proposal, _is_valid_rejected_product,
    _load_wa_purchase, _pending_basket_session, _quote_wa_purchase,
    _remember_basket, _resume_wa_purchase, _review_wa_purchase,
    _submit_basket_order, _update_wa_basket, _wa_purchase_api,
    _wa_purchase_context, _wa_safe_summary, wa_basket_handler,
)

log.addFilter(_PrivateChannelLogFilter())


class GeminiMaxQuotaExhaustedError(Exception):
    """Raised when 429 backoff calculations violate the outer transaction lock time budget."""


class GeminiDailyQuotaExceededError(Exception):
    """Raised when the daily requests-per-day (RPD) limit for the AI provider is exceeded."""


class GeminiServerUnavailableError(Exception):
    """Raised when 503 ServerError backoff violates the outer lock time budget."""


class ProviderGenerationError(GeminiServerUnavailableError):
    def __init__(self, category: str, status: int = 0):
        super().__init__("AI provider request failed")
        self.failure_category = category
        self.status_code = status


class InferenceEngineError(Exception):
    """Raised when an internal AI framework error or network failure occurs during inference."""

    def __init__(self, message: str, correlation_id: str):
        super().__init__(message)
        self.correlation_id = correlation_id


class MockGeminiPart:
    def __init__(self, text=None, function_call=None):
        self.text = text
        self.function_call = function_call


class MockGeminiContent:
    def __init__(self, parts, role="model"):
        self.parts = parts
        self.role = role


class MockGeminiCandidate:
    def __init__(self, content):
        self.content = content


class MockGeminiResponse:
    def __init__(self, text, candidate_content, candidates=None):
        self.text = text
        self.candidates = candidates or [MockGeminiCandidate(candidate_content)]


def sanitize_log_value(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")


dashboard_redis_pool = aioredis.ConnectionPool.from_url(
    os.getenv("REDIS_URL", "redis://localhost:6379"),
    socket_timeout=2.0,
    socket_connect_timeout=2.0,
    decode_responses=True,
)
dashboard_redis = InstrumentedRedis(aioredis.Redis(connection_pool=dashboard_redis_pool))

GEMINI_API_KEY = os.getenv("GEMINI_API_KEY")
gemini_client = build_gemini_client(GEMINI_API_KEY, GEMINI_SINGLE_CALL_TIMEOUT_SECONDS)

DEFAULT_FALLBACK_REPLY = SAFE_REPLIES["ar"]
DAILY_QUOTA_EXHAUSTED_REPLY = "سمح ليا بزاف، كاين ضغط كبير على الخدمة اليوم ومـا قدرتش نجاوبك دابا. غادي نتواصلو معاك فـ أقرب وقت ممكن إن شاء الله."
UNCLEAR_MESSAGE_REPLY = "سمح ليا، ما فهمتش مزيان الرسالة ديالك. عاود كتب ليا شنو بغيتي بوضوح، مثلاً اسم المنتج ولا السؤال ديالك."
AI_SERVICE_ROLE = os.getenv("AI_SERVICE_ROLE", "all").strip().lower()
RUN_BACKGROUND_WORKERS = AI_SERVICE_ROLE in {"all", "worker", "workers", "background"}

_shared_http_client: Optional[httpx.AsyncClient] = None
_ai_provider_semaphore = asyncio.Semaphore(AI_PROVIDER_CONCURRENCY)
_ARABIC_INDIC_DIGITS = str.maketrans("٠١٢٣٤٥٦٧٨٩", "0123456789")


def _http_client_or_none() -> Optional[httpx.AsyncClient]:
    return _shared_http_client


@asynccontextmanager
async def lifespan(_app: FastAPI):
    global _shared_http_client
    log.info("Starting AI Service with Advanced RAG Orchestration...")
    log.info("AI service role=%s background_workers=%s", AI_SERVICE_ROLE, RUN_BACKGROUND_WORKERS)
    _shared_http_client = build_http_client()
    init_langfuse()
    await postgres_db.ensure_pool()

    if RUN_BACKGROUND_WORKERS:
        await ingestion_worker.setup()
        await ingestion_worker.start()
        await chat_worker.setup()
        await chat_worker.start()
    else:
        log.info("Background workers disabled for this process.")

    yield
    log.info("Shutting down AI Service...")

    if RUN_BACKGROUND_WORKERS:
        await ingestion_worker.stop()
        await chat_worker.stop()

    from app.db import _embedding_executor
    _embedding_executor.shutdown(wait=False)
    await postgres_db.close()
    await redis_store.close()
    await dashboard_redis.close()
    if _shared_http_client is not None:
        await _shared_http_client.aclose()
        _shared_http_client = None
    await gemini_client.aio.aclose()
    gemini_client.close()
    shutdown_langfuse()


app = FastAPI(title="SmartTijara Advanced AI Service", version="2.2.0", lifespan=lifespan)

cors_origins_raw = os.getenv(
    "CORS_ALLOWED_ORIGINS",
    "http://localhost:3000,http://127.0.0.1:3000,http://localhost:8080,http://127.0.0.1:8080",
)
cors_origins = [origin.strip() for origin in cors_origins_raw.split(",") if origin.strip() and origin.strip() != "*"]

app.add_middleware(
    CORSMiddleware,
    allow_origins=cors_origins or ["http://localhost:3000", "http://127.0.0.1:3000", "http://localhost:8080", "http://127.0.0.1:8080"],
    allow_origin_regex=r"^https?://(localhost|127\.0\.0\.1)(:\d+)?$",
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)
Instrumentator().instrument(app).expose(app, endpoint="/metrics")
app.add_middleware(
    DashboardAuthMiddleware,
    enabled=os.getenv("SMARTTIJARA_DASHBOARD_AUTH_REQUIRED", "true").lower() == "true",
    secret=os.getenv("SMARTTIJARA_SECURITY_JWT_SECRET", ""),
    issuer=os.getenv("SMARTTIJARA_SECURITY_JWT_ISSUER", "smarttijara"),
    session_store=dashboard_redis,
)
app.include_router(ingestion_router)
app.include_router(dashboard_router)


@app.exception_handler(InferenceEngineError)
async def inference_engine_error_handler(request: Request, exc: InferenceEngineError):
    log.error(f"InferenceEngineError [{exc.correlation_id}]: {exc}")
    return JSONResponse(
        status_code=500,
        content={"error_code": "INFERENCE_ERROR", "correlation_id": exc.correlation_id, "detail": "Internal AI inference failure."},
    )


def get_secure_session_key(
    seller_id: str, user_id: str, channel: str = "WHATSAPP", conversation_id: Optional[str] = None
) -> str:
    import app.conversation_context as _conversation_context
    return _conversation_context.get_secure_session_key(seller_id, user_id, channel, conversation_id)


async def presented_product_context(req):
    import app.conversation_context as _conversation_context
    return await _conversation_context.presented_product_context(req, runtime={"store": redis_store, "logger": log})


async def remember_presented_product(req, reference, reply):
    import app.conversation_context as _conversation_context
    return await _conversation_context.remember_presented_product(
        req, reference, reply, runtime={"store": redis_store, "logger": log}
    )


def normalize_arabic_item_name(name: Optional[str]) -> str:
    if not name:
        return ""
    n = re.sub(r"\s+", " ", str(name).strip().lower())
    n = n.translate(_ARABIC_INDIC_DIGITS)
    n = re.sub(r"[\u064B-\u065F\u0670]", "", n)
    n = re.sub(r"[إأآٱا]", "ا", n)
    n = re.sub(r"[ة]", "ه", n)
    n = re.sub(r"[ى]", "ي", n)
    return n


async def resolve_and_anchor_order_items(seller_id: str, raw_items: List[Dict[str, Any]]) -> Dict[str, Any]:
    import app.order_gateway_client as _order_gateway_client
    return await _order_gateway_client.resolve_and_anchor_order_items(
        seller_id,
        raw_items,
        db=postgres_db,
        runtime={
            "normalize_fn": normalize_arabic_item_name,
            "canonical_uuid_fn": globals().get("canonical_uuid"),
            "catalog_unavailable_cls": globals().get("CatalogSearchUnavailable"),
        },
    )


async def call_backup_llm(contents, config, deadline=None):
    import app.llm_backup as _llm_backup
    runtime = {
        "http_post": http_post,
        "ai_provider_slot": ai_provider_slot,
        "ProviderGenerationError": ProviderGenerationError,
        "MockGeminiPart": MockGeminiPart,
        "MockGeminiContent": MockGeminiContent,
        "MockGeminiResponse": MockGeminiResponse,
    }
    return await _llm_backup.execute_backup_llm(contents, config, deadline=deadline, runtime=runtime)


async def submit_order_to_gateway(
    seller_id: str,
    conversation_id: str,
    user_id: str,
    message_id: str,
    delivery_name: str,
    delivery_phone: str,
    city: str,
    address: str,
    product_name: Optional[str] = None,
    target_product_id: Optional[str] = None,
    quantity: int = 1,
    agreed_unit_price: Optional[float] = None,
    items: Optional[List[Dict[str, Any]]] = None,
    *,
    channel: str = "WHATSAPP",
    checkout_id: Optional[str] = None,
    request_id: Optional[str] = None,
    checkout_command: Optional[Dict[str, Any]] = None,
    current_text: str = "",
    history=None,
    custom_prompt: str = "",
    reply_language: Optional[str] = None,
    ai_epoch: Optional[int] = None,
    purchase_context: Optional[Dict[str, Any]] = None,
) -> str:
    return await submit_gateway_order(
        GatewayOrderSubmission(
            seller_id=seller_id, conversation_id=conversation_id, user_id=user_id, message_id=message_id,
            delivery_name=delivery_name, delivery_phone=delivery_phone, city=city, address=address,
            product_name=product_name, target_product_id=target_product_id, quantity=quantity,
            agreed_unit_price=agreed_unit_price, items=items, channel=channel, checkout_id=checkout_id,
            request_id=request_id, checkout_command=checkout_command, current_text=current_text,
            history=history, custom_prompt=custom_prompt, reply_language=reply_language,
            ai_epoch=ai_epoch, purchase_context=purchase_context,
        )
    )


@app.exception_handler(ProviderGenerationError)
async def _provider_generation_error_handler(_request: Request, exc: ProviderGenerationError):
    return JSONResponse(
        status_code=503,
        content={"detail": str(exc), "failure_category": exc.failure_category},
    )


@app.post("/chat", dependencies=[Depends(require_internal_service_secret)])
async def chat_with_agent(req: ChatRequest, deadline: Optional[float] = None):
    if req.request_id is None:
        req = req.model_copy(update={"request_id": uuid.uuid4()})
    return await _run_chat_generation(req, lambda budget: _chat_with_agent(req, budget), deadline)


async def chat_with_agent_batch(
    messages: list[BufferedMessage],
    seller_id: str,
    user_id: str,
    custom_prompt: str = "",
    seller_name: str = "المتجر",
    deadline: Optional[float] = None,
    conversation_id: Optional[str] = None,
    customer_context: Optional[Dict[str, Any]] = None,
) -> dict[str, str]:
    req = SimpleNamespace(
        channel="WHATSAPP",
        request_id=uuid.uuid4(),
        seller_id=seller_id,
        user_id=user_id,
        conversation_id=conversation_id,
        history=[],
        message_fragments=sorted(messages, key=message_order_key),
        custom_prompt=custom_prompt,
        reply_language=None,
        ai_epoch=None,
    )
    return await _run_chat_generation(
        req,
        lambda budget: _chat_with_agent_batch(
            messages, seller_id, user_id, custom_prompt, seller_name, budget, conversation_id, customer_context
        ),
        deadline,
    )


@app.get("/health")
async def health():
    return {
        "status": "ready",
        "model": GEMINI_MODEL,
        "role": AI_SERVICE_ROLE,
        "background_workers": RUN_BACKGROUND_WORKERS,
    }


@app.get("/ready")
async def ready():
    checks: dict[str, str] = {}
    try:
        await asyncio.wait_for(dashboard_redis.ping(), timeout=2.0)
        checks["redis"] = "ok"
    except Exception as error:
        checks["redis"] = f"error:{type(error).__name__}"

    try:
        await asyncio.wait_for(postgres_db.ensure_pool(), timeout=3.0)
        if postgres_db.pool is None:
            raise RuntimeError("pool unavailable")
        async with postgres_db.pool.acquire() as conn:
            await asyncio.wait_for(conn.fetchval("SELECT 1"), timeout=2.0)
        checks["postgres"] = "ok"
    except Exception as error:
        checks["postgres"] = f"error:{type(error).__name__}"

    if RUN_BACKGROUND_WORKERS:
        checks["ingestion_worker"] = "ok" if worker_is_ready(ingestion_worker) else "stopped"
        checks["chat_worker"] = "ok" if worker_is_ready(chat_worker, guardian=True) else "stopped"

    is_ready = all(value == "ok" for value in checks.values())
    payload = {"status": "ready" if is_ready else "not_ready", "role": AI_SERVICE_ROLE, "checks": checks}
    return payload if is_ready else JSONResponse(status_code=503, content=payload)
