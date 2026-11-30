"""LLM provider transport, concurrency slots, retry engine, observability, and failure diagnostics."""
from __future__ import annotations

import asyncio
from contextlib import asynccontextmanager
from datetime import datetime, timezone
import json
import logging
import os
import random
import sys
import time
from typing import Any, Optional, Tuple
import uuid

from google import genai
from google.genai import types
from google.genai.errors import APIError, ClientError, ServerError
import httpx
from pydantic import ValidationError
import requests

from app.ai_fallback import provider_retry_delay
from app.gemini_request import prepare_gemini_request
from app.reply_guardrails import detects_escalation_request

log = logging.getLogger("app.main")

GEMINI_MODEL = "gemini-2.5-flash"
GEMINI_DEFAULT_DEADLINE_SECONDS = float(os.getenv("GEMINI_DEFAULT_DEADLINE_SECONDS", "55"))
GEMINI_SINGLE_CALL_TIMEOUT_SECONDS = float(os.getenv("GEMINI_SINGLE_CALL_TIMEOUT_SECONDS", "20"))
MAX_CHAT_MODEL_CALLS = 3
MAX_CHAT_SEARCHES = 3
MAX_CHAT_TOOL_CALLS_PER_RESPONSE = 20

HTTP_MAX_CONNECTIONS = int(os.getenv("AI_HTTP_MAX_CONNECTIONS", "200"))
HTTP_MAX_KEEPALIVE_CONNECTIONS = int(os.getenv("AI_HTTP_MAX_KEEPALIVE_CONNECTIONS", "50"))
AI_PROVIDER_CONCURRENCY = int(os.getenv("AI_PROVIDER_CONCURRENCY", "4"))
AI_PROVIDER_MAX_RPD = int(os.getenv("AI_PROVIDER_MAX_RPD", "0"))
AI_PROVIDER_LIMIT_MODE = os.getenv("AI_PROVIDER_LIMIT_MODE", "redis").strip().lower()
AI_PROVIDER_SLOT_TTL_SECONDS = float(os.getenv("AI_PROVIDER_SLOT_TTL_SECONDS", "90.0"))
AI_PROVIDER_WAIT_POLL_SECONDS = float(os.getenv("AI_PROVIDER_WAIT_POLL_SECONDS", "0.05"))

AI_PROVIDER_ACQUIRE_LUA = """
local key = KEYS[1]
local token = ARGV[1]
local now_ms = tonumber(ARGV[2])
local ttl_ms = tonumber(ARGV[3])
local limit = tonumber(ARGV[4])
redis.call('ZREMRANGEBYSCORE', key, '-inf', now_ms)
if redis.call('ZCARD', key) < limit then
  redis.call('ZADD', key, now_ms + ttl_ms, token)
  redis.call('PEXPIRE', key, ttl_ms)
  return 1
end
return 0
"""

_TRANSIENT_CATEGORIES = frozenset({"TIMEOUT", "QUOTA_OR_RATE_LIMIT", "TEMPORARY_PROVIDER_ERROR"})
_STATUS_CATEGORIES = {
    429: "QUOTA_OR_RATE_LIMIT",
    401: "AUTH_ERROR",
    403: "AUTH_ERROR",
    413: "CONTEXT_TOO_LARGE",
    408: "TIMEOUT",
    504: "TIMEOUT",
}
_SDK_FAILURE_FAMILIES = (
    (asyncio.CancelledError, "ASYNC", "CANCELLED"),
    (httpx.ConnectTimeout, "HTTPX", "CONNECT_TIMEOUT"),
    (httpx.ReadTimeout, "HTTPX", "READ_TIMEOUT"),
    (httpx.WriteTimeout, "HTTPX", "WRITE_TIMEOUT"),
    (httpx.PoolTimeout, "HTTPX", "POOL_TIMEOUT"),
    (httpx.TimeoutException, "HTTPX", "TIMEOUT"),
    (httpx.RemoteProtocolError, "HTTPX", "REMOTE_PROTOCOL_ERROR"),
    (httpx.LocalProtocolError, "HTTPX", "LOCAL_PROTOCOL_ERROR"),
    (httpx.ProxyError, "HTTPX", "PROXY_ERROR"),
    (httpx.ConnectError, "HTTPX", "CONNECT_ERROR"),
    (httpx.ReadError, "HTTPX", "READ_ERROR"),
    (httpx.WriteError, "HTTPX", "WRITE_ERROR"),
    (httpx.CloseError, "HTTPX", "CLOSE_ERROR"),
    (httpx.HTTPStatusError, "HTTPX", "HTTP_STATUS_ERROR"),
    (httpx.TransportError, "HTTPX", "TRANSPORT_ERROR"),
    (httpx.RequestError, "HTTPX", "REQUEST_ERROR"),
    (httpx.HTTPError, "HTTPX", "HTTP_ERROR"),
    (ClientError, "GENAI", "CLIENT_ERROR"),
    (ServerError, "GENAI", "SERVER_ERROR"),
    (APIError, "GENAI", "API_ERROR"),
    (ValidationError, "PYDANTIC", "VALIDATION_ERROR"),
    (json.JSONDecodeError, "JSON", "JSON_DECODE_ERROR"),
    (TimeoutError, "PYTHON", "TIMEOUT"),
    (KeyError, "PYTHON", "KEY_ERROR"),
    (AttributeError, "PYTHON", "ATTRIBUTE_ERROR"),
    (NameError, "PYTHON", "NAME_ERROR"),
    (NotImplementedError, "PYTHON", "NOT_IMPLEMENTED_ERROR"),
    (TypeError, "PYTHON", "TYPE_ERROR"),
    (ValueError, "PYTHON", "VALUE_ERROR"),
    (RuntimeError, "PYTHON", "RUNTIME_ERROR"),
    (OSError, "PYTHON", "OS_ERROR"),
)


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and hasattr(main_mod, name):
        return getattr(main_mod, name)
    return default


def _sanitize(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")


def build_http_client() -> httpx.AsyncClient:
    return httpx.AsyncClient(
        limits=httpx.Limits(max_connections=HTTP_MAX_CONNECTIONS, max_keepalive_connections=HTTP_MAX_KEEPALIVE_CONNECTIONS)
    )


def build_gemini_client(api_key: Optional[str], single_call_timeout_seconds: float) -> genai.Client:
    async_http = httpx.AsyncClient(
        limits=httpx.Limits(max_connections=HTTP_MAX_CONNECTIONS, max_keepalive_connections=HTTP_MAX_KEEPALIVE_CONNECTIONS)
    )
    options: dict[str, Any] = {"timeout": int(single_call_timeout_seconds * 1000), "httpx_async_client": async_http}
    if "retry_options" in types.HttpOptions.model_fields:
        options["retry_options"] = {"attempts": 1}
    return genai.Client(api_key=api_key, http_options=options)


async def _http_request(method: str, url: str, **kwargs: Any) -> httpx.Response:
    inject_fn = _collab("_inject_internal_auth_headers")
    if inject_fn is not None:
        kwargs = inject_fn(url, kwargs)
    client_getter = _collab("_http_client_or_none")
    client = client_getter() if client_getter is not None else None
    if client is not None:
        return await getattr(client, method)(url, **kwargs)
    async with httpx.AsyncClient() as scoped_client:
        return await getattr(scoped_client, method)(url, **kwargs)


async def http_post(url: str, **kwargs: Any) -> httpx.Response:
    return await _http_request("post", url, **kwargs)


async def http_get(url: str, **kwargs: Any) -> httpx.Response:
    return await _http_request("get", url, **kwargs)


async def http_put(url: str, **kwargs: Any) -> httpx.Response:
    return await _http_request("put", url, **kwargs)


def _ctx_value(var_name: str, default: Any = None) -> Any:
    ctx_var = _collab(var_name)
    return ctx_var.get() if ctx_var is not None else default


def _metric_channel() -> str:
    request = _ctx_value("_private_context_request")
    channel = getattr(request, "channel", "UNKNOWN")
    return channel if channel in {"WHATSAPP", "INSTAGRAM"} else "UNKNOWN"


def _safe_context_uuid(value: Any) -> str:
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError):
        return "UNAVAILABLE"


def _stage_result(stage: str) -> str:
    if stage.endswith("_STARTED"):
        return "STARTED"
    if stage.endswith("_FAILED"):
        return "FAILED"
    if stage.endswith(("_SUCCEEDED", "_COMPLETED", "_ACQUIRED")):
        return "SUCCESS"
    return "RECORDED"


def _trace_pipeline(stage: str, **metadata: Any) -> None:
    req = _ctx_value("_private_context_request")
    if req is None:
        return
    call_state = _ctx_value("_ai_call_state") or {}
    model_calls = _ctx_value("_private_model_calls", 0)
    fields: dict[str, Any] = {
        "request_id": _safe_context_uuid(req.request_id),
        "seller_id": _safe_context_uuid(req.seller_id),
        "conversation_id": _safe_context_uuid(req.conversation_id),
        "channel": req.channel,
        "stage": stage,
        "timestamp_ms": int(time.time() * 1000),
        "batch_source_count": len(req.message_fragments or []) or 1,
        "history_message_count": call_state.get("history_message_count", len(req.history or [])),
        "result": _stage_result(stage),
        "model_call_index": call_state.get("model_call_count", model_calls),
        "retry_attempt": 0,
        "duration_ms": 0,
        "failure_category": "NONE",
        "provider_http_status": 0,
        "tool_name": "NONE",
    }
    fields.update(metadata)
    log.info("event=ai_pipeline %s", " ".join(f"{k}={v}" for k, v in fields.items()), extra={"safe_ai_trace": True})


async def _timed_ai_step(stage: str, tool_name: str, awaitable: Any) -> Any:
    started = time.monotonic()
    trace_fn = _collab("_trace_pipeline", _trace_pipeline)
    diag_fn = _collab("_model_failure_diagnostic", _model_failure_diagnostic)
    error_cls = _collab("ProviderGenerationError")
    trace_fn(stage + "_STARTED", tool_name=tool_name)
    try:
        result = await awaitable
        trace_fn(stage + "_SUCCEEDED", tool_name=tool_name, duration_ms=int((time.monotonic() - started) * 1000))
        return result
    except BaseException as error:
        _, status = diag_fn(error)
        is_cancelled = isinstance(error, asyncio.CancelledError)
        failure_category = "CANCELLED" if is_cancelled else ("TOOL_FAILURE" if stage == "AI_TOOL_CALL" else "CONTEXT_FAILURE")
        trace_fn(
            stage + "_FAILED",
            tool_name=tool_name,
            duration_ms=int((time.monotonic() - started) * 1000),
            failure_category=failure_category,
            provider_http_status=status,
        )
        if not is_cancelled:
            raise error_cls(failure_category, status) from None
        raise


def _trace_model_call(request_id: Any, result: str, invocation: int, error: Optional[BaseException] = None) -> None:
    diagnostic = ""
    if error is not None:
        kind, status = _collab("_model_failure_diagnostic", _model_failure_diagnostic)(error)
        diagnostic = f" error_kind={kind} http_status={status}"
    log.info(
        "event=instagram_ai_trace request_id=%s stage=AI_MODEL_CALL result=%s timestamp_ms=%d invocation=%d%s",
        str(request_id) if request_id else "UNAVAILABLE",
        result,
        int(time.time() * 1000),
        invocation,
        diagnostic,
        extra={"safe_ai_trace": True},
    )


async def check_and_increment_daily_quota(provider: str = "gemini") -> int:
    """Pre-increment and enforce the daily provider request counter in Redis."""
    max_rpd = _collab("AI_PROVIDER_MAX_RPD", AI_PROVIDER_MAX_RPD)
    if max_rpd <= 0:
        return 0
    quota_exc = _collab("GeminiDailyQuotaExceededError")
    redis_client = _collab("dashboard_redis")
    date_str = datetime.now(timezone.utc).strftime("%Y-%m-%d")
    key = f"smarttijara:ai_provider:daily_requests:{provider}:{date_str}"
    try:
        current_count = await redis_client.incr(key)
        if current_count == 1:
            await redis_client.expire(key, 172800)
        if current_count > max_rpd:
            log.warning("Daily quota reached for %s: %d/%d requests on %s. Cut-off triggered.", provider, current_count, max_rpd, date_str)
            raise quota_exc(f"Daily quota reached for {provider}: {current_count}/{max_rpd} RPD")
        return current_count
    except quota_exc:
        raise
    except Exception as err:
        log.debug("Failed to check daily quota counter in Redis: %s", err)
        return 0


async def _acquire_distributed_provider_slot(provider: str, deadline: float) -> tuple[str, str]:
    key = f"smarttijara:ai_provider_slots:{provider}"
    token = uuid.uuid4().hex
    ttl_ms = max(1000, int(_collab("AI_PROVIDER_SLOT_TTL_SECONDS", AI_PROVIDER_SLOT_TTL_SECONDS) * 1000))
    redis_client = _collab("dashboard_redis")
    concurrency = max(1, _collab("AI_PROVIDER_CONCURRENCY", AI_PROVIDER_CONCURRENCY))
    poll_seconds = max(0.01, _collab("AI_PROVIDER_WAIT_POLL_SECONDS", AI_PROVIDER_WAIT_POLL_SECONDS))

    while True:
        remaining = deadline - time.time()
        if remaining <= 0:
            raise asyncio.TimeoutError()
        acquired = await redis_client.eval(AI_PROVIDER_ACQUIRE_LUA, 1, key, token, int(time.time() * 1000), ttl_ms, concurrency)
        if int(acquired) == 1:
            return key, token
        await asyncio.sleep(min(poll_seconds, remaining))


async def _try_acquire_distributed_slot(provider: str, deadline: float) -> Optional[tuple[str, str]]:
    if _collab("AI_PROVIDER_LIMIT_MODE", AI_PROVIDER_LIMIT_MODE) not in {"redis", "distributed"}:
        return None
    try:
        return await _acquire_distributed_provider_slot(provider, deadline)
    except asyncio.TimeoutError:
        raise
    except Exception as error:
        log.debug("Redis provider limiter unavailable for provider=%s, falling back to local limiter: %s", provider, _sanitize(error))
        return None


async def _acquire_local_provider_slot(deadline: float) -> bool:
    remaining = deadline - time.time()
    if remaining <= 0:
        raise asyncio.TimeoutError()
    await asyncio.wait_for(_collab("_ai_provider_semaphore").acquire(), timeout=remaining)
    return True


async def _release_provider_slots(provider: str, local_acquired: bool, distributed_slot: Optional[tuple[str, str]]) -> None:
    if local_acquired:
        _collab("_ai_provider_semaphore").release()
    if distributed_slot is not None:
        key, token = distributed_slot
        try:
            await _collab("dashboard_redis").zrem(key, token)
        except Exception as error:
            log.debug("Failed to release Redis provider slot provider=%s token=%s: %s", provider, token, _sanitize(error))
    if local_acquired or distributed_slot is not None:
        _collab("AI_INFERENCE_IN_FLIGHT").labels(provider=provider).dec()


@asynccontextmanager
async def ai_provider_slot(provider: str, deadline: Optional[float]):
    effective_deadline = deadline if deadline is not None else time.time() + _collab("GEMINI_DEFAULT_DEADLINE_SECONDS", GEMINI_DEFAULT_DEADLINE_SECONDS)
    wait_start = time.time()
    local_acquired = False
    distributed_slot: Optional[tuple[str, str]] = None
    try:
        distributed_slot = await _try_acquire_distributed_slot(provider, effective_deadline)
        if distributed_slot is None:
            local_acquired = await _acquire_local_provider_slot(effective_deadline)
        _collab("AI_INFERENCE_CONCURRENCY_WAIT").labels(provider=provider).observe(time.time() - wait_start)
        _collab("AI_INFERENCE_IN_FLIGHT").labels(provider=provider).inc()
        yield
    finally:
        await _release_provider_slots(provider, local_acquired, distributed_slot)


def _iter_response_parts(response: Any):
    for candidate in getattr(response, "candidates", None) or []:
        content = getattr(candidate, "content", None)
        for part in getattr(content, "parts", None) or []:
            if part is None:
                continue
            yield (part.get("text"), part.get("function_call")) if isinstance(part, dict) else (getattr(part, "text", None), getattr(part, "function_call", None))


def gemini_response_output_summary(response: Any) -> dict[str, bool]:
    has_text = False
    has_function_call = False
    for text, function_call in _iter_response_parts(response):
        has_text = has_text or bool(text)
        has_function_call = has_function_call or bool(function_call)
    return {"has_text": has_text, "has_function_call": has_function_call}


def gemini_response_text_or_none(response: Any) -> Optional[str]:
    text_parts: list[str] = []
    for text, function_call in _iter_response_parts(response):
        if function_call:
            return None
        if text:
            text_parts.append(text)
    return "\n".join(text_parts).strip() or None


def _sdk_failure_family(error: BaseException) -> Tuple[str, str]:
    """Fixed exception taxonomy for observability only; never inspect error data."""
    for exception_class, family, kind in _SDK_FAILURE_FAMILIES:
        if isinstance(error, exception_class):
            return family, kind
    return "UNCLASSIFIED", "UNCLASSIFIED"


def _extract_error_http_status(error: BaseException) -> int:
    code = getattr(error, "code", getattr(error, "status_code", None))
    if code is None and isinstance(error, httpx.HTTPStatusError):
        code = error.response.status_code
    return code if type(code) is int and 100 <= code <= 599 else 0


def _typed_error_category(error: BaseException) -> Optional[str]:
    provider_err = _collab("ProviderGenerationError")
    if provider_err is not None and isinstance(error, provider_err):
        return error.failure_category
    timeout_types = (asyncio.TimeoutError, TimeoutError, httpx.TimeoutException, requests.exceptions.Timeout)
    checks = (
        ((asyncio.CancelledError,), "CANCELLED"),
        (timeout_types, "TIMEOUT"),
        ((_collab("GeminiDailyQuotaExceededError"),), "DAILY_QUOTA"),
        ((_collab("GeminiMaxQuotaExhaustedError"),), "QUOTA_OR_DEADLINE"),
        ((_collab("GeminiServerUnavailableError"),), "TEMPORARY_PROVIDER_ERROR"),
    )
    for err_types, category in checks:
        valid_types = tuple(t for t in err_types if t is not None)
        if valid_types and isinstance(error, valid_types):
            return category
    return None


def _model_failure_diagnostic(error: BaseException) -> Tuple[str, int]:
    """Fixed categories and numeric status only; never inspect exception text/body."""
    status = _extract_error_http_status(error)
    typed = _typed_error_category(error)
    if typed is not None:
        return typed, status
    if status in _STATUS_CATEGORIES:
        return _STATUS_CATEGORIES[status], status
    if status >= 500 or isinstance(error, (httpx.ConnectError, requests.exceptions.ConnectionError)):
        return "TEMPORARY_PROVIDER_ERROR", status
    if 400 <= status < 500:
        return "INVALID_REQUEST", status
    return "UNKNOWN", status


async def _invoke_gemini(contents: Any, config: Any, timeout: float, attempt: int) -> Any:
    langfuse = None if _ctx_value("_private_channel_turn", False) else _collab("get_langfuse")()
    model_name = _collab("GEMINI_MODEL", GEMINI_MODEL)
    cm = (
        _collab("start_langfuse_observation")(
            langfuse, name="gemini.generate_content", as_type="generation", model=model_name,
            metadata={"attempt": attempt + 1, "timeout_s": timeout}, input={"_type": "contents", "count": len(contents)},
        )
        if langfuse else None
    )
    observation = _collab("enter_langfuse_observation")(cm) if cm else None
    sdk_started = time.monotonic()
    trace_fn = _collab("_trace_pipeline", _trace_pipeline)
    trace_fn("AI_MODEL_SDK_CALL_STARTED", retry_attempt=attempt)
    try:
        request_contents, request_config = prepare_gemini_request(model_name, contents, config)
        result = await asyncio.wait_for(
            _collab("gemini_client").aio.models.generate_content(
                model=model_name, contents=request_contents, config=request_config,
            ),
            timeout=timeout,
        )
        trace_fn("AI_MODEL_SDK_CALL_SUCCEEDED", retry_attempt=attempt, duration_ms=int((time.monotonic() - sdk_started) * 1000))
        if observation:
            _collab("update_langfuse_observation")(
                observation,
                output=_collab("gemini_response_output_summary", gemini_response_output_summary)(result),
                usage_details=_collab("gemini_usage_details")(result),
            )
        return result
    except BaseException as error:
        category, status = _collab("_model_failure_diagnostic", _model_failure_diagnostic)(error)
        exception_family, error_type = _collab("_sdk_failure_family", _sdk_failure_family)(error)
        trace_fn(
            "AI_MODEL_SDK_CALL_FAILED", retry_attempt=attempt, duration_ms=int((time.monotonic() - sdk_started) * 1000),
            failure_category=category, provider_http_status=status, exception_family=exception_family, error_type=error_type,
        )
        _collab("mark_langfuse_observation_error")(observation, status_message=category, status_code=status or None)
        raise
    finally:
        if cm:
            _collab("exit_langfuse_observation")(cm)


def _provider_retry_wait(error: Any, attempt: int) -> Tuple[float, str]:
    hint, source = _collab("provider_retry_delay", provider_retry_delay)(error)
    if hint is not None:
        return hint, source
    return min(8.0, 1.0 * (2 ** attempt)) + _collab("random", random).uniform(0.0, 0.25), "EXPONENTIAL_BACKOFF"


def _extract_parts_text(parts: Any) -> list[str]:
    if not isinstance(parts, list):
        return []
    texts: list[str] = []
    for part in parts:
        text = part.get("text") if isinstance(part, dict) else getattr(part, "text", None)
        if text:
            texts.append(text)
    return texts


def _extract_mock_user_text(contents: Any) -> str:
    if not isinstance(contents, list):
        return ""
    user_texts: list[str] = []
    for content in contents:
        role = content.get("role") if isinstance(content, dict) else getattr(content, "role", None)
        if role != "user":
            continue
        parts = content.get("parts", []) if isinstance(content, dict) else getattr(content, "parts", None)
        user_texts.extend(_extract_parts_text(parts))
    return " ".join(user_texts)


def _mock_gemini_response(contents: Any) -> Any:
    log.info("MOCK_DELIVERY_MODE is active. Returning mock Gemini response.")
    combined_user_text = _extract_mock_user_text(contents)
    if _collab("detects_escalation_request", detects_escalation_request)(combined_user_text):
        log.info("MOCK_DELIVERY_MODE: Detected escalation request in mock mode. Returning handoff phrase.")
        text = "سمح ليا، غادي نحولك لواحد من فريقنا باش يخدمك بشكل أفضل. لحظة من فضلك."
    else:
        text = "رّد آلي وهمي متزامن لأغراض اختبار الضغط (Mock Synchronous API Output)"
    content = _collab("MockGeminiContent")(parts=[_collab("MockGeminiPart")(text=text)])
    return _collab("MockGeminiResponse")(text=text, candidate_content=content)


async def _execute_single_gemini_attempt(contents: Any, config: Any, attempt: int, state: dict[str, Any]) -> Any:
    deadline = state["deadline"]
    if deadline <= time.time():
        raise _collab("ProviderGenerationError")("DEADLINE_EXCEEDED")
    await _collab("check_and_increment_daily_quota", check_and_increment_daily_quota)("gemini")
    call_idx = _ctx_value("_private_model_calls", 0)
    trace_fn = _collab("_trace_pipeline", _trace_pipeline)
    async with _collab("ai_provider_slot", ai_provider_slot)("gemini", deadline):
        trace_fn("AI_PROVIDER_SLOT_ACQUIRED", duration_ms=int((time.monotonic() - state["started"]) * 1000), model_call_index=call_idx, retry_attempt=attempt)
        remaining = deadline - time.time()
        if remaining <= 0:
            raise _collab("ProviderGenerationError")("DEADLINE_EXCEEDED")
        if attempt and state["last_error"] is not None:
            previous_category, _ = _collab("_model_failure_diagnostic", _model_failure_diagnostic)(state["last_error"])
            _collab("AI_RETRY_TOTAL").labels(channel=_metric_channel(), failure_category=previous_category).inc()
        single_timeout = _collab("GEMINI_SINGLE_CALL_TIMEOUT_SECONDS", GEMINI_SINGLE_CALL_TIMEOUT_SECONDS)
        with _collab("AI_INFERENCE_DURATION").time():
            return await _collab("_invoke_gemini", _invoke_gemini)(contents, config, min(single_timeout, remaining), attempt)


async def _handle_gemini_attempt_error(error: Exception, attempt: int, max_attempts: int, state: dict[str, Any]) -> bool:
    category, status = _collab("_model_failure_diagnostic", _model_failure_diagnostic)(error)
    trace_fn = _collab("_trace_pipeline", _trace_pipeline)
    call_idx = _ctx_value("_private_model_calls", 0)
    trace_fn("AI_MODEL_CALL_FAILED", duration_ms=int((time.monotonic() - state["started"]) * 1000), model_call_index=call_idx, retry_attempt=attempt, failure_category=category, provider_http_status=status)
    if status == 429:
        _collab("AI_PROVIDER_429_TOTAL").labels(channel=_metric_channel(), failure_category="QUOTA_OR_RATE_LIMIT").inc()
    state["last_error"] = error
    if category not in _TRANSIENT_CATEGORIES:
        raise _collab("ProviderGenerationError")(category, status) from None
    delay, delay_source = _collab("_provider_retry_wait", _provider_retry_wait)(error, attempt)
    if attempt + 1 >= max_attempts:
        return False
    if state["deadline"] - time.time() <= delay + 1:
        trace_fn("AI_MODEL_RETRY_SKIPPED", retry_attempt=attempt + 1, failure_category=category, provider_http_status=status, reason="RETRY_DELAY_EXCEEDS_BUDGET", retry_delay_source=delay_source)
        return False
    trace_fn("AI_MODEL_RETRY_SCHEDULED", duration_ms=int(delay * 1000), model_call_index=call_idx, retry_attempt=attempt + 1, failure_category=category, provider_http_status=status, retry_delay_source=delay_source)
    await _collab("asyncio", asyncio).sleep(delay)
    return True


def _is_backup_fallback_eligible(category: str, deadline: float) -> bool:
    if category not in _TRANSIENT_CATEGORIES:
        return False
    if not (os.getenv("BACKUP_LLM_API_KEY") or os.getenv("BACKUP_LLM_URL")):
        return False
    return deadline - time.time() > 1


async def _try_backup_fallback(contents: Any, config: Any, deadline: float, failure_diag: Tuple[str, int]) -> Any:
    category, status = failure_diag
    if not _is_backup_fallback_eligible(category, deadline):
        raise _collab("ProviderGenerationError")(category, status) from None
    trace_fn = _collab("_trace_pipeline", _trace_pipeline)
    call_idx = _ctx_value("_private_model_calls", 0)
    started = time.monotonic()
    trace_fn("AI_FALLBACK_STARTED", model_call_index=call_idx)
    try:
        result = await asyncio.wait_for(_collab("call_backup_llm")(contents, config, deadline), timeout=max(0.01, deadline - time.time()))
        trace_fn("AI_FALLBACK_SUCCEEDED", duration_ms=int((time.monotonic() - started) * 1000), model_call_index=call_idx)
        return result
    except asyncio.CancelledError:
        raise
    except Exception as error:
        backup_category, backup_status = _collab("_model_failure_diagnostic", _model_failure_diagnostic)(error)
        trace_fn("AI_FALLBACK_FAILED", duration_ms=int((time.monotonic() - started) * 1000), failure_category=backup_category, provider_http_status=backup_status)
        raise _collab("ProviderGenerationError")(category, status) from None


async def _run_gemini_retry_loop(contents: Any, config: Any, max_attempts: int, deadline: float) -> Any:
    state: dict[str, Any] = {"deadline": deadline, "last_error": None, "started": 0.0}
    call_idx = _ctx_value("_private_model_calls", 0)
    trace_fn = _collab("_trace_pipeline", _trace_pipeline)
    for attempt in range(max_attempts):
        state["started"] = time.monotonic()
        trace_fn("AI_MODEL_CALL_STARTED", model_call_index=call_idx, retry_attempt=attempt)
        try:
            result = await _execute_single_gemini_attempt(contents, config, attempt, state)
            trace_fn("AI_MODEL_CALL_SUCCEEDED", duration_ms=int((time.monotonic() - state["started"]) * 1000), model_call_index=call_idx, retry_attempt=attempt)
            return result
        except asyncio.CancelledError:
            trace_fn("AI_MODEL_CALL_FAILED", duration_ms=int((time.monotonic() - state["started"]) * 1000), model_call_index=call_idx, retry_attempt=attempt, failure_category="CANCELLED")
            raise
        except Exception as error:
            if not await _handle_gemini_attempt_error(error, attempt, max_attempts, state):
                break
    diag = _collab("_model_failure_diagnostic", _model_failure_diagnostic)(state["last_error"])
    return await _try_backup_fallback(contents, config, deadline, diag)


async def _call_gemini_with_retry(contents: Any, config: Any, max_retries: int = 3, deadline: Optional[float] = None) -> Any:
    """Resilience wrapper handling 429/503/5xx retries with bounded time budgeting."""
    if os.getenv("MOCK_DELIVERY_MODE", "false").lower() == "true":
        return _mock_gemini_response(contents)
    if max_retries < 1:
        raise ValueError("max_retries must be at least 1")
    effective_deadline = deadline if deadline is not None else time.time() + _collab("GEMINI_DEFAULT_DEADLINE_SECONDS", GEMINI_DEFAULT_DEADLINE_SECONDS)
    return await _run_gemini_retry_loop(contents, config, min(max_retries, 2), effective_deadline)


def _update_invocation_counters(invocation: int) -> None:
    calls_var = _collab("_private_model_calls")
    if calls_var is not None:
        calls_var.set(invocation)
    call_state = _ctx_value("_ai_call_state")
    if call_state is not None:
        call_state["model_call_count"] = invocation


def _begin_model_invocation(contents: Any, config: Any) -> int:
    invocation = _ctx_value("_private_model_calls", 0) + 1
    context_request = _ctx_value("_private_context_request")
    if context_request is not None and invocation > _collab("MAX_CHAT_MODEL_CALLS", MAX_CHAT_MODEL_CALLS):
        raise _collab("ProviderGenerationError")("INVALID_REQUEST", 400)
    _update_invocation_counters(invocation)
    if context_request is not None:
        _collab("_trace_instagram_context")(
            context_request,
            "AI_CONTEXT_READY",
            {"contents": contents, "config": config, "invocation": invocation},
        )
    if _ctx_value("_private_channel_turn", False):
        _collab("_trace_model_call", _trace_model_call)(_ctx_value("_private_turn_request"), "STARTED", invocation)
    else:
        _collab("_trace_pipeline", _trace_pipeline)("AI_CONTEXT_READY", model_call_index=invocation)
    return invocation


async def call_gemini_with_retry(contents: Any, config: Any, max_retries: int = 3, deadline: Optional[float] = None) -> Any:
    invocation = _begin_model_invocation(contents, config)
    is_private = bool(_ctx_value("_private_channel_turn", False))
    try:
        result = await _collab("_call_gemini_with_retry", _call_gemini_with_retry)(contents, config, max_retries, deadline)
        if is_private:
            status_label = "MOCKED" if os.getenv("MOCK_DELIVERY_MODE", "false").lower() == "true" else "SUCCESS"
            _collab("_trace_model_call", _trace_model_call)(_ctx_value("_private_turn_request"), status_label, invocation)
        return result
    except BaseException as error:
        if is_private:
            _collab("_trace_model_call", _trace_model_call)(_ctx_value("_private_turn_request"), "FAILED", invocation, error)
        raise
