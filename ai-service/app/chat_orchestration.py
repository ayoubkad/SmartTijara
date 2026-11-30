"""Turn execution lifecycle, Langfuse spans, and single/batch agent entrypoints."""
from __future__ import annotations

import asyncio
from dataclasses import dataclass
import logging
import sys
import time
from types import SimpleNamespace
from typing import Any, Dict, Optional

from google.genai import types

from app.ai_fallback import AiGenerationOutcome, SAFE_REPLIES, TRANSIENT_FAILURES, safe_fallback_reply
from app.checkout_context import canonical_checkout_context, order_outcome
from app.customer_context import customer_context_prompt
from app.gemini_request import sampling_kwargs
from app.pending_basket import PendingBasketStore, PendingBasketTurn
from app.turn_finalization import (
    FinalReplyRequest,
    TurnPromptSpec,
    _assemble_turn_system_instruction,
    _build_batch_user_content,
    _build_single_user_content,
    _build_turn_tools,
    _finalize_turn_reply,
    _handle_instagram_early_checkout,
)
from app.turn_tool_runner import (
    TurnToolRunner,
    _PrivateChannelLogFilter,
    _ai_call_state,
    _checked_model_response,
    _continue_chat_tools,
    _private_channel_turn,
    _private_context_request,
    _private_history_count,
    _private_model_calls,
    _private_turn_request,
)
from app.wa_basket_session import _pending_basket_session

log = logging.getLogger("app.main")
_UNSET = object()

_BATCH_REQUEST_FIELDS = (
    "messages",
    "seller_id",
    "user_id",
    "custom_prompt",
    "seller_name",
    "deadline",
    "conversation_id",
    "customer_context",
)


@dataclass(frozen=True)
class BatchLangfuseSpanSpec:
    name: str
    session_id: str
    seller_id: str
    user_id: str
    message_count: int
    trace_seed: str = ""


@dataclass(frozen=True)
class TurnExecutionContext:
    req_like: Any
    seller_id: str
    user_id: str
    conversation_id: Optional[str]
    seller_name: str
    custom_prompt: str
    channel: str
    session_key: str
    message_text: str
    history: list[Any]
    user_content: types.Content
    customer_context_str: str
    checkout_context: dict[str, Any]
    deadline: Optional[float]
    batch_mode: bool
    prompt_req: Any = None
    max_discount_percent: Optional[int] = None
    reply_history: Any = None
    reply_language: Optional[str] = None


@dataclass(frozen=True)
class BatchAgentRequest:
    messages: list[Any]
    seller_id: str
    user_id: str
    custom_prompt: str = ""
    seller_name: str = "المتجر"
    deadline: Optional[float] = None
    conversation_id: Optional[str] = None
    customer_context: Optional[Dict[str, Any]] = None


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None:
        if hasattr(main_mod, name):
            return getattr(main_mod, name)
    return default


def _sanitize(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")


def _ensure_private_filter_on_handler(handler: logging.Handler) -> None:
    if not any(isinstance(flt, _PrivateChannelLogFilter) for flt in handler.filters):
        handler.addFilter(_PrivateChannelLogFilter())


def _install_private_channel_log_filter() -> None:
    handlers = set(logging.getLogger().handlers)
    for logger in logging.Logger.manager.loggerDict.values():
        if isinstance(logger, logging.Logger):
            handlers.update(logger.handlers)
    for handler in handlers:
        _ensure_private_filter_on_handler(handler)


def _enter_turn_context_vars(req: Any, basket_session: Any) -> tuple[tuple[Any, Any], ...]:
    return (
        (_private_channel_turn, _private_channel_turn.set(req.channel == "INSTAGRAM")),
        (_private_turn_request, _private_turn_request.set(req.request_id)),
        (_private_model_calls, _private_model_calls.set(0)),
        (_private_context_request, _private_context_request.set(req)),
        (_private_history_count, _private_history_count.set(None)),
        (_ai_call_state, _ai_call_state.set({"model_call_count": 0, "history_message_count": len(req.history or [])})),
        (_pending_basket_session, _pending_basket_session.set(basket_session)),
    )


def _exit_turn_context_vars(tokens: tuple[tuple[Any, Any], ...]) -> None:
    for var, token in tokens:
        var.reset(token)


async def _run_claimed_generation(req: Any, basket_session: Any, generate: Any, deadline: float) -> Any:
    basket_session.turn = await basket_session.store.claim_turn(req)
    await _collab("_load_wa_purchase")(req)
    if req.channel == "WHATSAPP":
        await _collab("_review_wa_purchase")(req, deadline)
        error = getattr(basket_session, "purchase_error", None)
        if error is not None:
            return {"agent_reply": str(error), "media_url": None, "media_type": None}
        resumed = await _collab("_resume_wa_purchase")(req)
        if resumed is not None:
            return resumed
    return await generate(deadline)


def _record_generation_success(result: Any, started: float) -> Any:
    if isinstance(result, dict):
        result = {
            **result,
            "generation_outcome": AiGenerationOutcome.SUCCESS.value,
            "failure_category": "NONE",
            "provider_http_status": 0,
        }
    _collab("AI_GENERATION_SUCCESS_TOTAL").labels(channel=_collab("_metric_channel")(), failure_category="NONE").inc()
    _collab("_trace_pipeline")("AI_GENERATION_COMPLETED", duration_ms=int((time.monotonic() - started) * 1000))
    return result


def _build_degraded_generation_result(req: Any, category: str, status: int, started: float) -> dict[str, Any]:
    text = (
        " ".join(getattr(fragment, "content", "") or "" for fragment in req.message_fragments or [])
        or getattr(req, "message", "")
    )
    reply, language = (
        (SAFE_REPLIES["ar"], "ar")
        if req.channel == "WHATSAPP"
        else safe_fallback_reply(text, getattr(req, "reply_language", None), getattr(req, "custom_prompt", ""))
    )
    trace_pipeline = _collab("_trace_pipeline")
    metric_channel = _collab("_metric_channel")()
    trace_pipeline(
        "AI_GENERATION_DEGRADED", result="DEGRADED",
        duration_ms=int((time.monotonic() - started) * 1000),
        failure_category=category, provider_http_status=status,
    )
    trace_pipeline(
        "AI_FALLBACK_CREATED", result="DEGRADED", failure_category=category,
        provider_http_status=status, reply_language=language,
    )
    _collab("AI_GENERATION_DEGRADED_TOTAL").labels(channel=metric_channel, failure_category=category).inc()
    _collab("AI_FALLBACK_CREATED_TOTAL").labels(channel=metric_channel, failure_category=category).inc()
    return {
        "agent_reply": reply,
        "media_url": None,
        "media_type": None,
        "generation_outcome": AiGenerationOutcome.DEGRADED.value,
        "failure_category": category,
        "provider_http_status": status,
        "request_id": str(req.request_id),
    }


def _classify_generation_error(error: BaseException) -> tuple[str, int]:
    category, status = _collab("_model_failure_diagnostic")(error)
    if isinstance(error, (asyncio.TimeoutError, TimeoutError)):
        return "DEADLINE_EXCEEDED", status
    return category, status


def _record_generation_failure(category: str, status: int, started: float) -> None:
    _collab("AI_GENERATION_FAILED_TOTAL").labels(channel=_collab("_metric_channel")(), failure_category=category).inc()
    _collab("_trace_pipeline")(
        "AI_GENERATION_FAILED",
        duration_ms=int((time.monotonic() - started) * 1000),
        failure_category=category,
        provider_http_status=status,
    )


def _should_degrade_error(error: BaseException, category: str, provider_error_cls: Any) -> bool:
    if not isinstance(error, provider_error_cls):
        return False
    return category in TRANSIENT_FAILURES | {"INVALID_RESPONSE"}


def _build_non_degraded_exception(error: BaseException, category: str, status: int, provider_error_cls: Any) -> BaseException:
    if isinstance(error, (asyncio.TimeoutError, TimeoutError)):
        return provider_error_cls("DEADLINE_EXCEEDED")
    return provider_error_cls(category, status)


async def _run_generation_attempt(req: Any, basket_session: Any, generate: Any, deadline: Optional[float]) -> Any:
    default_deadline = _collab("GEMINI_DEFAULT_DEADLINE_SECONDS", 55.0)
    started = time.monotonic()
    effective_deadline = min(deadline or float("inf"), time.time() + default_deadline)
    _collab("_trace_instagram_context")(req, "AI_CONTEXT_BUILD_STARTED")
    _collab("_trace_pipeline")("AI_GENERATION_STARTED", budget_ms=max(0, int((effective_deadline - time.time()) * 1000)))
    try:
        result = await asyncio.wait_for(
            _run_claimed_generation(req, basket_session, generate, effective_deadline),
            timeout=max(0.01, effective_deadline - time.time()),
        )
        return _record_generation_success(result, started)
    except BaseException as error:
        category, status = _classify_generation_error(error)
        provider_error_cls = _collab("ProviderGenerationError")
        if _should_degrade_error(error, category, provider_error_cls):
            return _build_degraded_generation_result(req, category, status, started)
        _record_generation_failure(category, status, started)
        if isinstance(error, (asyncio.CancelledError, provider_error_cls)):
            raise
        raise _build_non_degraded_exception(error, category, status, provider_error_cls) from None


async def _run_chat_generation(req: Any, generate: Any, deadline: Optional[float]) -> Any:
    _install_private_channel_log_filter()
    redis_store = _collab("redis_store")
    basket_session = SimpleNamespace(
        store=_collab("PendingBasketStore", PendingBasketStore)(redis_store.client),
        turn=PendingBasketTurn(),
        req=req,
    )
    tokens = _enter_turn_context_vars(req, basket_session)
    try:
        return await _run_generation_attempt(req, basket_session, generate, deadline)
    finally:
        _exit_turn_context_vars(tokens)


def _start_single_langfuse_observation(req: Any, session_key: str) -> Any:
    langfuse = None if req.channel == "INSTAGRAM" else _collab("get_langfuse")()
    if not langfuse:
        return None
    return _collab("start_langfuse_observation")(
        langfuse,
        name="api.chat",
        trace_attributes={
            "session_id": session_key,
            "user_id": _collab("safe_user_id")(req.user_id),
            "tags": [req.seller_id, "production"],
            "trace_name": "api.chat",
        },
    )


async def _langfuse_span_for_batch(spec: Any = _UNSET, **kwargs: Any) -> Any:
    cfg = spec if isinstance(spec, BatchLangfuseSpanSpec) else BatchLangfuseSpanSpec(**kwargs)
    langfuse = _collab("get_langfuse")()
    if not langfuse:
        return None
    return _collab("start_langfuse_observation")(
        langfuse,
        name=cfg.name,
        trace_attributes={
            "session_id": cfg.session_id,
            "user_id": _collab("safe_user_id")(cfg.user_id),
            "tags": [cfg.seller_id, "production"],
            "trace_name": cfg.name,
        },
        metadata={
            "seller": _collab("safe_seller_id")(cfg.seller_id),
            "endpoint": "batch",
            "message_count": cfg.message_count,
        },
        input={"message_count": cfg.message_count},
    )


async def _load_turn_context_data(ctx: TurnExecutionContext) -> tuple[Optional[str], str, list[dict[str, Any]], Optional[str]]:
    timed_step = _collab("_timed_ai_step")
    in_context_catalog, categories_str, seller_products = await timed_step(
        "AI_CONTEXT_CATALOG", "catalogue", _collab("get_seller_catalog_context")(ctx.seller_id)
    )
    active_orders_ctx = await timed_step(
        "AI_CONTEXT_ORDERS",
        "active_orders",
        _collab("get_active_orders_context")(
            ctx.seller_id, ctx.conversation_id, ctx.user_id if ctx.channel == "WHATSAPP" else None
        ),
    )
    available_products = list(seller_products) if in_context_catalog is not None else []
    return in_context_catalog, categories_str, available_products, active_orders_ctx


async def _build_turn_generation_config(
    ctx: TurnExecutionContext,
    in_context_catalog: Optional[str],
    categories_str: str,
    active_orders_ctx: Optional[str],
) -> types.GenerateContentConfig:
    tools_list = _build_turn_tools(ctx.channel, in_context_catalog is not None, ctx.checkout_context)
    system_instruction = await _assemble_turn_system_instruction(
        TurnPromptSpec(
            seller_name=ctx.seller_name,
            categories_str=categories_str,
            in_context_catalog=in_context_catalog,
            custom_prompt=ctx.custom_prompt,
            active_orders_ctx=active_orders_ctx,
            customer_context_str=ctx.customer_context_str,
            channel=ctx.channel,
            max_discount_percent=ctx.max_discount_percent,
            checkout_context=ctx.checkout_context,
            req=ctx.prompt_req,
            history_message_count=len(ctx.history or []),
        )
    )
    return types.GenerateContentConfig(
        system_instruction=system_instruction,
        tools=tools_list,
        max_output_tokens=4096,
        tool_config=None,
        **sampling_kwargs(temperature=0.1),
    )


async def _execute_llm_turn(ctx: TurnExecutionContext) -> dict[str, Any]:
    in_context_catalog, categories_str, available_products, active_orders_ctx = await _load_turn_context_data(ctx)
    config = await _build_turn_generation_config(ctx, in_context_catalog, categories_str, active_orders_ctx)

    gemini_model = _collab("GEMINI_MODEL", "gemini-2.5-flash")
    log.info(f"Calling Gemini ({gemini_model}) initial {'batch ' if ctx.batch_mode else ''}call...")
    turn_contents = ctx.history + [ctx.user_content]
    response = await _collab("call_gemini_with_retry")(contents=turn_contents, config=config, deadline=ctx.deadline)
    log.info(f"Gemini initial {'batch ' if ctx.batch_mode else ''}call successful.")

    turn = await _collab("_continue_chat_tools")(
        response,
        req=ctx.req_like,
        config=config,
        contents=turn_contents,
        session_key=ctx.session_key,
        message_text=ctx.message_text,
        active_orders_ctx=active_orders_ctx,
        available_products=available_products,
        deadline=ctx.deadline,
        **(dict(checkout_context=ctx.checkout_context) if not ctx.batch_mode else {}),
    )
    if turn.terminal is not None:
        return turn.terminal

    return await _finalize_turn_reply(
        FinalReplyRequest(
            response=turn.response,
            seller_id=ctx.seller_id,
            user_id=ctx.user_id,
            channel=ctx.channel,
            session_key=ctx.session_key,
            message_text=ctx.message_text,
            available_products=turn.products,
            searched_products=False if ctx.batch_mode else turn.searched,
            model_calls=turn.model_calls,
            active_orders_ctx=active_orders_ctx,
            history=ctx.reply_history,
            custom_prompt=ctx.custom_prompt,
            reply_language=ctx.reply_language,
            deadline=ctx.deadline,
            batch_mode=ctx.batch_mode,
        )
    )


def _is_already_confirmed_checkout(checkout_context: dict[str, Any]) -> bool:
    return checkout_context.get("status") == "CONSUMED" and checkout_context.get("reason") == "ALREADY_CONFIRMED"


def _stale_basket_reply(message_text: str, session_key: str, *, req: Any = None, custom_prompt: str = "") -> dict[str, Any]:
    outcome_kind = "AMBIGUOUS" if _collab("_basket_uncertain")() else "BUSINESS_REJECTION"
    outcome_kwargs = (
        {"history": req.history, "custom_prompt": req.custom_prompt, "reply_language": req.reply_language, "channel": req.channel}
        if req is not None
        else {"custom_prompt": custom_prompt, "channel": "WHATSAPP"}
    )
    return {
        "agent_reply": str(order_outcome(outcome_kind, "CHECKOUT_STATE_CHANGED", current_text=message_text, **outcome_kwargs)),
        "media_url": None,
        "media_type": None,
        "session_key": session_key,
    }


def _is_low_signal_single_turn(req: Any, checkout_context: dict[str, Any], message_text: str) -> bool:
    if req.image_base64 or req.audio_base64:
        return False
    if checkout_context.get("status") in {"READY", "CONSUMED"}:
        return False
    return bool(_collab("is_low_signal_text_message")(message_text))


def _format_instagram_history(history_items: list[Any]) -> list[types.Content]:
    return [
        types.Content(
            role="model" if item.role in {"AI", "HUMAN"} else "user",
            parts=[types.Part.from_text(text=item.content)],
        )
        for item in history_items
    ]


def _sync_history_count_state(count: int) -> None:
    _private_history_count.set(count)
    call_state = _ai_call_state.get()
    if call_state is not None:
        call_state["history_message_count"] = count


async def _load_single_turn_history(req: Any, session_key: str) -> list[Any]:
    log.info("Fetching history from Redis...")
    history = (
        _format_instagram_history(req.history)
        if req.channel == "INSTAGRAM"
        else await _collab("redis_store").get_history(session_key)
    )
    if len(history) > 20:
        history = history[-20:]
    _sync_history_count_state(len(history))
    if req.channel == "INSTAGRAM":
        _collab("_trace_instagram_context")(req, "AI_CONTEXT_HISTORY_LOADED")
    return history


def _last_history_user_text(history: list[Any]) -> Optional[str]:
    if not history or history[-1].role != "user":
        return None
    parts = history[-1].parts
    last_part = parts[0] if parts else None
    return getattr(last_part, "text", None)


def _trim_duplicate_whatsapp_tail(history: list[Any], channel: str, history_text: Optional[str]) -> list[Any]:
    if channel != "WHATSAPP":
        return history
    last_text = _last_history_user_text(history)
    if not last_text:
        return history
    if last_text.strip() == (history_text or "").strip():
        return history[:-1]
    return history


def _is_passthrough_quota_error(error: BaseException) -> bool:
    return isinstance(
        error,
        (
            _collab("GeminiDailyQuotaExceededError"),
            _collab("GeminiMaxQuotaExhaustedError"),
            _collab("GeminiServerUnavailableError"),
        ),
    )


async def _run_observed_turn(root_cm: Any, execute_fn: Any) -> dict[str, Any]:
    exc: Optional[BaseException] = None
    try:
        if root_cm:
            _collab("enter_langfuse_observation")(root_cm)
        return await execute_fn()
    except BaseException as error:
        if _is_passthrough_quota_error(error) or not isinstance(error, Exception):
            raise
        exc = _collab("ProviderGenerationError")("INTERNAL_ERROR")
        raise exc from None
    finally:
        if root_cm:
            _collab("exit_langfuse_observation")(root_cm, exc)


async def _execute_single_observed_turn(req: Any, turn_ctx: dict[str, Any]) -> dict[str, Any]:
    session_key, message_text = turn_ctx["session_key"], turn_ctx["message_text"]
    history = await _load_single_turn_history(req, session_key)
    user_content, history_text = _build_single_user_content(req, message_text)
    history = _trim_duplicate_whatsapp_tail(history, req.channel, history_text)
    return await _execute_llm_turn(
        TurnExecutionContext(
            req_like=req,
            seller_id=req.seller_id,
            user_id=req.user_id,
            conversation_id=req.conversation_id,
            seller_name=req.seller_name,
            custom_prompt=req.custom_prompt,
            channel=req.channel,
            session_key=session_key,
            message_text=message_text,
            history=history,
            user_content=user_content,
            customer_context_str=customer_context_prompt(
                req.customer_context, req.seller_id, req.conversation_id,
                req.channel, req.user_id, req.checkout_intake_history,
            ),
            checkout_context=turn_ctx["checkout_context"],
            deadline=turn_ctx["deadline"],
            batch_mode=False,
            prompt_req=req,
            max_discount_percent=getattr(req, "max_discount_percent", None),
            reply_history=req.history,
            reply_language=req.reply_language,
        )
    )


async def _chat_with_agent(req: Any, deadline: Optional[float] = None) -> dict[str, Any]:
    message_text = " ".join(fragment.content for fragment in req.message_fragments) if req.message_fragments else req.message
    checkout_context = canonical_checkout_context(req.checkout_context) if req.channel == "INSTAGRAM" else {"status": "NONE"}
    session_key = _collab("get_secure_session_key")(req.seller_id, req.user_id, req.channel, req.conversation_id)
    log.info("Chat request for seller=%s, user=%s", _sanitize(req.seller_id), _sanitize(req.user_id))

    if not _is_already_confirmed_checkout(checkout_context) and not await _collab("_basket_current")():
        return _stale_basket_reply(message_text, session_key, req=req)

    early_reply, checkout_context = await _handle_instagram_early_checkout(
        req, checkout_context, {"message_text": message_text, "session_key": session_key, "deadline": deadline}
    )
    if early_reply is not None:
        return early_reply

    if _is_low_signal_single_turn(req, checkout_context, message_text):
        log.info(
            "Low-signal text message detected seller=%s user=%s; returning clarification without LLM call.",
            _sanitize(req.seller_id),
            _sanitize(req.user_id),
        )
        return {"agent_reply": _collab("UNCLEAR_MESSAGE_REPLY"), "media_url": None, "media_type": None, "session_key": session_key}

    root_cm = _start_single_langfuse_observation(req, session_key)
    turn_ctx = {
        "session_key": session_key,
        "message_text": message_text,
        "checkout_context": checkout_context,
        "deadline": deadline,
    }
    return await _run_observed_turn(root_cm, lambda: _execute_single_observed_turn(req, turn_ctx))


def _resolve_batch_request(request: Any, positional: tuple[Any, ...], kwargs: dict[str, Any]) -> BatchAgentRequest:
    if isinstance(request, BatchAgentRequest):
        return request
    values = positional if request is _UNSET else (request, *positional)
    merged = dict(zip(_BATCH_REQUEST_FIELDS, values))
    merged.update(kwargs)
    return BatchAgentRequest(**merged)


def _has_low_signal_batch(messages: list[Any]) -> bool:
    if any(msg.type in {"audio", "image"} for msg in messages):
        return False
    combined_text = " ".join((msg.content or "") for msg in messages if msg.type == "text").strip()
    if not combined_text:
        return False
    return bool(_collab("is_low_signal_text_message")(combined_text))


async def _load_batch_turn_history(session_key: str, messages: list[Any]) -> list[Any]:
    log.info("Fetching history from Redis for batch...")
    history = await _collab("redis_store").get_history(session_key)
    history_text_fn = _collab("history_text_for_buffered_message")
    current_history_texts = [history_text_fn(msg) for msg in messages]
    if _collab("history_tail_matches")(history, current_history_texts):
        history = history[:-len(current_history_texts)]
    trimmed = history[-20:] if len(history) > 20 else history
    _sync_history_count_state(len(trimmed))
    return trimmed


async def _execute_batch_observed_turn(
    req: BatchAgentRequest, messages: list[Any], session_key: str
) -> dict[str, Any]:
    history = await _load_batch_turn_history(session_key, messages)
    combined_user_content, combined_text = _build_batch_user_content(messages)
    turn_request = SimpleNamespace(
        channel="WHATSAPP",
        seller_id=req.seller_id,
        user_id=req.user_id,
        conversation_id=req.conversation_id,
        message_id=next((msg.message_id for msg in reversed(messages) if msg.message_id), None),
        history=[],
        custom_prompt=req.custom_prompt,
        reply_language=None,
        message_fragments=messages,
        ai_epoch=None,
    )
    return await _execute_llm_turn(
        TurnExecutionContext(
            req_like=turn_request,
            seller_id=req.seller_id,
            user_id=req.user_id,
            conversation_id=req.conversation_id,
            seller_name=req.seller_name,
            custom_prompt=req.custom_prompt,
            channel="WHATSAPP",
            session_key=session_key,
            message_text=combined_text,
            history=history,
            user_content=combined_user_content,
            customer_context_str=customer_context_prompt(
                req.customer_context, req.seller_id, req.conversation_id, "WHATSAPP", req.user_id
            ),
            checkout_context={"status": "NONE"},
            deadline=req.deadline,
            batch_mode=True,
            prompt_req=None,
            max_discount_percent=None,
            reply_history=[],
            reply_language=None,
        )
    )


async def _chat_with_agent_batch(request: Any = _UNSET, *positional: Any, **kwargs: Any) -> dict[str, Any]:
    req = _resolve_batch_request(request, positional, kwargs)
    messages = sorted(req.messages, key=_collab("message_order_key"))
    session_key = _collab("get_secure_session_key")(req.seller_id, req.user_id)
    log.info("Chat batch request for seller=%s, user=%s, size=%d", _sanitize(req.seller_id), _sanitize(req.user_id), len(messages))
    if not await _collab("_basket_current")():
        return _stale_basket_reply(" ".join(msg.content or "" for msg in messages), session_key, custom_prompt=req.custom_prompt)

    if _has_low_signal_batch(messages):
        log.info(
            "Low-signal batch text detected seller=%s user=%s; returning clarification without LLM call.",
            _sanitize(req.seller_id),
            _sanitize(req.user_id),
        )
        return {"agent_reply": _collab("UNCLEAR_MESSAGE_REPLY"), "media_url": None, "media_type": None, "session_key": session_key}

    root_cm = await _collab("_langfuse_span_for_batch")(
        BatchLangfuseSpanSpec(
            name="worker.chat_batch",
            session_id=session_key,
            seller_id=req.seller_id,
            user_id=req.user_id,
            message_count=len(messages),
            trace_seed=f"{session_key}",
        )
    )
    return await _run_observed_turn(root_cm, lambda: _execute_batch_observed_turn(req, messages, session_key))
