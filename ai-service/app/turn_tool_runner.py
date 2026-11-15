"""Turn ContextVars, model response inspection, and bounded tool continuation runner."""
from __future__ import annotations

from contextvars import ContextVar
from dataclasses import dataclass
import json
import logging
import math
import sys
import time
from types import SimpleNamespace
from typing import Any, Optional

from google.genai import types

from app.basket_recovery import basket_clarification
from app.catalog_retrieval import (
    CatalogSearchUnavailable,
    is_catalog_browse_query,
    is_catalog_lowest_price_query,
    is_general_catalog_browse_query,
)
from app.channel_capabilities import OrderToolOutcome, filter_tools_for_channel, order_tool_allowed
from app.checkout_context import order_outcome
from app.checkout_orchestration import ORDER_TOOL_ALIASES
from app.conversation_intent import ORDER_REF
from app.model_response import inspect_model_response, validate_reply_envelope

_private_channel_turn: ContextVar[bool] = ContextVar("private_channel_turn", default=False)
_private_turn_request: ContextVar[Any] = ContextVar("private_turn_request", default=None)
_private_model_calls: ContextVar[int] = ContextVar("private_model_calls", default=0)
_private_context_request: ContextVar[Any] = ContextVar("private_context_request", default=None)
_private_history_count: ContextVar[Any] = ContextVar("private_history_count", default=None)
_ai_call_state: ContextVar[Any] = ContextVar("ai_call_state", default=None)


class _PrivateChannelLogFilter(logging.Filter):
    def filter(self, record):
        return _private_context_request.get() is None or getattr(record, "safe_ai_trace", False)


@dataclass(frozen=True)
class TurnToolContext:
    req: Any
    config: Any
    contents: list[Any]
    session_key: str
    message_text: str
    active_orders_ctx: Optional[str]
    available_products: list[dict[str, Any]]
    deadline: Optional[float]
    checkout_context: Optional[dict[str, Any]] = None


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None:
        if hasattr(main_mod, name):
            return getattr(main_mod, name)
    return default


def _checked_model_response(response: Any, *, terminal: bool = False) -> Any:
    inspected = inspect_model_response(response)
    reason = inspected.reason
    if terminal and reason is None:
        reason = validate_reply_envelope(inspected.text) if inspected.text is not None else "EMPTY_TEXT"
    if reason is not None:
        _collab("_trace_pipeline")(
            "AI_RESPONSE_REJECTED",
            result="INVALID_RESPONSE",
            failure_category="INVALID_RESPONSE",
            **{**inspected.safe_diagnostics, "response_reason": reason},
        )
        raise _collab("ProviderGenerationError")("INVALID_RESPONSE")
    return inspected


def _is_valid_call_batch(calls: list[Any], names: set[str], searches_only: bool, orders_only: bool) -> bool:
    if "search_store" in names and not searches_only:
        return False
    if not searches_only and not orders_only:
        return len(calls) == 1
    return True


def _parse_nonnegative_max_price(raw_price: Any) -> tuple[bool, Optional[float]]:
    if raw_price is None:
        return True, None
    try:
        value = float(raw_price)
    except (ValueError, TypeError):
        return False, None
    if not math.isfinite(value) or value < 0:
        return False, None
    return True, value


def _build_model_turn_content(inspected_content: Any) -> Any:
    model_content = (
        types.Content.model_validate(inspected_content)
        if isinstance(inspected_content, dict)
        else inspected_content
    )
    model_content.role = "model"
    return model_content


class TurnToolRunner:
    """Bounded tool continuation state machine without nested inner closures."""

    def __init__(self, context: Optional[TurnToolContext] = None, **kwargs: Any):
        ctx = context if isinstance(context, TurnToolContext) else TurnToolContext(**kwargs)
        self.req = ctx.req
        self.config = ctx.config
        self.contents = ctx.contents
        self.session_key = ctx.session_key
        self.message_text = ctx.message_text
        self.active_orders_ctx = ctx.active_orders_ctx
        self.deadline = ctx.deadline
        self.checkout_context = ctx.checkout_context
        self.max_model_calls = _collab("MAX_CHAT_MODEL_CALLS", 3)
        self.max_searches = _collab("MAX_CHAT_SEARCHES", 3)
        self.max_tool_calls = _collab("MAX_CHAT_TOOL_CALLS_PER_RESPONSE", 20)
        self.model_calls = max(1, _private_model_calls.get())
        self.search_results: dict[str, str] = {}
        self.products_by_id = {str(product["id"]): product for product in ctx.available_products}
        self.searched = False
        self.tool_history = list(ctx.contents)
        self.review_history = [
            {
                "role": getattr(content, "role", "user"),
                "content": "\n".join(part.text for part in content.parts or [] if part.text),
            }
            for content in ctx.contents[:-1]
        ]

    def _result(self, response: Any, terminal: Optional[dict[str, Any]] = None) -> SimpleNamespace:
        return SimpleNamespace(
            response=response,
            terminal=terminal,
            products=list(self.products_by_id.values()),
            searched=self.searched,
            model_calls=self.model_calls,
        )

    def _reply(self, response: Any, text: Any) -> SimpleNamespace:
        return self._result(
            response,
            {"agent_reply": str(text), "media_url": None, "media_type": None, "session_key": self.session_key},
        )

    def _clarification(self, response: Any, reason: str = "CHECKOUT_CONFIRMATION_REQUIRED") -> SimpleNamespace:
        return self._reply(
            response,
            order_outcome(
                "BUSINESS_REJECTION", reason, current_text=self.message_text,
                history=self.req.history, custom_prompt=self.req.custom_prompt,
                reply_language=self.req.reply_language, channel=self.req.channel,
            ),
        )

    async def invoke_model(self, **arguments: Any) -> Any:
        if self.model_calls >= self.max_model_calls:
            raise _collab("ProviderGenerationError")("INVALID_REQUEST", 400)
        self.model_calls += 1
        return await _collab("call_gemini_with_retry")(**arguments)

    async def verify_mutation(self, proposed: dict[str, Any]) -> bool:
        trace_pipeline = _collab("_trace_pipeline")
        if self.model_calls >= self.max_model_calls or _private_model_calls.get() >= self.max_model_calls:
            trace_pipeline("WA_MUTATION_REVIEW", result="NOT_ELIGIBLE", reason="BUDGET_EXHAUSTED", tool_name="update_basket")
            return False
        supported = await _collab("review_mutation")(
            _collab("_wa_purchase_context")(),
            _collab("_basket_state")(),
            proposed,
            proposed.get("action", "SELECT_ITEMS"),
            invoke=self.invoke_model,
            deadline=self.deadline,
            history=self.review_history,
        )
        trace_pipeline(
            "WA_MUTATION_REVIEW",
            result="SUPPORTED" if supported else "NOT_ELIGIBLE",
            reason="NONE" if supported else "MUTATION_NOT_SUPPORTED",
            tool_name="update_basket",
        )
        return supported

    async def review_cart(self, items: list[dict[str, Any]]) -> Any:
        remaining = min(self.max_model_calls - self.model_calls, self.max_model_calls - _private_model_calls.get())
        mappings = dict(self.products_by_id)
        mappings.update({item["product_id"]: {"id": item["product_id"], "name": item["product_name"]} for item in items})
        basket_state = _collab("_basket_state")()
        complete = await _collab("review_cart_completeness")(
            items=items,
            current_text=self.message_text,
            history=self.review_history,
            verified_products=list(mappings.values()),
            invoke=self.invoke_model,
            deadline=self.deadline,
            remaining_calls=max(0, remaining),
            current_contents=self.contents[-1:],
            pending_basket=basket_state,
        )
        if not complete:
            _collab("_trace_pipeline")(
                "AI_CART_COVERAGE_BLOCKED", result="NOT_ELIGIBLE", reason=getattr(complete, "value", "UNCERTAIN")
            )
        return complete

    def _pending_amend_rejection(self, response: Any, basket_state: Any) -> SimpleNamespace:
        if self.req.channel == "WHATSAPP":
            return self._reply(response, _collab("_wa_safe_summary")(include_basket=True))
        return self._reply(response, basket_clarification(
            basket_state, current_text=self.message_text, history=self.req.history,
            custom_prompt=self.req.custom_prompt, reply_language=self.req.reply_language,
        ))

    def _check_call_guard(self, response: Any, proposed: Any, basket_state: Any) -> Optional[SimpleNamespace]:
        pending_active = (basket_state or {}).get("status") == "ACTIVE"
        if pending_active and proposed.name == "amend_order":
            if not ORDER_REF.search(self.message_text or ""):
                return self._pending_amend_rejection(response, basket_state)
        guard_arguments = {"pending_basket": True} if pending_active else {}
        blocked = _collab("guard_tool")(proposed.name, proposed.args, self.message_text, self.active_orders_ctx, **guard_arguments)
        return self._reply(response, blocked) if blocked else None

    def _validate_single_call(
        self, response: Any, proposed: Any, allowed_names: set[str], basket_state: Any
    ) -> Optional[SimpleNamespace]:
        trace_pipeline = _collab("_trace_pipeline")
        if not order_tool_allowed(self.req.channel, proposed.name, self.checkout_context):
            trace_pipeline("AI_TOOL_CAPABILITY_BLOCKED", result="NOT_ELIGIBLE", tool_name=proposed.name)
            return self._clarification(response, "CHECKOUT_NOT_READY")
        name = "submit_order" if proposed.name in ORDER_TOOL_ALIASES else proposed.name
        if name not in allowed_names or not isinstance(proposed.args, dict):
            trace_pipeline("AI_TOOL_PROTOCOL_BLOCKED", result="NOT_ELIGIBLE", tool_name="UNSUPPORTED")
            return self._clarification(response)
        return self._check_call_guard(response, proposed, basket_state)

    def _validate_calls(self, response: Any, calls: list[Any], allowed_names: set[str]) -> Optional[SimpleNamespace]:
        if len(calls) > self.max_tool_calls:
            return self._clarification(response)
        basket_state = _collab("_basket_state")()
        for proposed in calls:
            rejection = self._validate_single_call(response, proposed, allowed_names, basket_state)
            if rejection is not None:
                return rejection
        return None

    def _parse_search_spec(self, call: Any) -> Optional[dict[str, Any]]:
        query = call.args.get("query") or call.args.get("search_query") or ""
        if not isinstance(query, str) or not query.strip():
            return None
        price_ok, max_price = _parse_nonnegative_max_price(call.args.get("max_price"))
        if not price_ok:
            return None
        category = call.args.get("category")
        exclude_id = call.args.get("exclude_product_id")
        if is_general_catalog_browse_query(self.message_text):
            query, category = self.message_text.strip(), None
        key = json.dumps([query.strip().casefold(), category, exclude_id, max_price], sort_keys=True)
        return {"key": key, "query": query, "category": category, "exclude_id": exclude_id, "max_price": max_price}

    async def _run_and_cache_search(self, response: Any, spec: dict[str, Any]) -> Optional[SimpleNamespace]:
        if len(self.search_results) >= self.max_searches or self.model_calls >= self.max_model_calls:
            return self._clarification(response)
        try:
            products = await _collab("_timed_ai_step")(
                "AI_TOOL_CALL",
                "search_store",
                _collab("vector_db").search_store_products(
                    seller_id=self.req.seller_id, query=spec["query"], category=spec["category"],
                    exclude_product_id=spec["exclude_id"], max_price=spec["max_price"], limit=6,
                    browse=is_catalog_browse_query(self.message_text),
                    lowest_price=is_catalog_lowest_price_query(self.message_text),
                    customer_query=self.message_text,
                ),
            )
        except CatalogSearchUnavailable:
            return self._reply(response, "سمح ليا، تعذر التحقق من الكتالوج دابا. حاول مرة أخرى من بعد شوية.")
        self.searched = True
        for product in products:
            self.products_by_id[str(product["id"])] = product
        text = _collab("format_catalog_tool_result")(products)
        if is_general_catalog_browse_query(self.message_text):
            text = "CATALOG_BROWSE: Present actual inventory candidates, not an assumed brand.\n" + text
        self.search_results[spec["key"]] = text
        return None

    async def _execute_search_store_call(self, response: Any, call: Any) -> tuple[Optional[str], Optional[SimpleNamespace]]:
        spec = self._parse_search_spec(call)
        if spec is None:
            return None, self._clarification(response)
        if spec["key"] not in self.search_results:
            failure = await self._run_and_cache_search(response, spec)
            if failure is not None:
                return None, failure
        return self.search_results[spec["key"]], None

    async def _execute_amend_order_call(self, response: Any, call: Any) -> tuple[Optional[str], Optional[SimpleNamespace]]:
        if self.model_calls >= self.max_model_calls:
            return None, self._clarification(response)
        if not await _collab("_basket_current")():
            return None, self._clarification(response, "CHECKOUT_STATE_CHANGED")
        text = await _collab("_timed_ai_step")(
            "AI_TOOL_CALL",
            "amend_order",
            _collab("amend_order_to_gateway")(self.req.seller_id, self.req.conversation_id, self.req.message_id, call.args),
        )
        return text, None

    async def _execute_update_basket_call(self, response: Any, call: Any) -> tuple[Optional[str], Optional[SimpleNamespace]]:
        if self.req.channel == "WHATSAPP":
            return None, self._reply(
                response,
                await _collab("_update_wa_basket")(call.args, self.req, self.message_text, verify=self.verify_mutation),
            )
        text, terminal = await _collab("_edit_pending_basket")(call.args, self.req, self.message_text)
        if terminal is not None:
            return None, self._reply(response, terminal)
        return text, None

    async def _execute_call(self, response: Any, call: Any) -> tuple[Optional[str], Optional[SimpleNamespace]]:
        if call.name == "search_store":
            return await self._execute_search_store_call(response, call)
        if call.name == "amend_order":
            return await self._execute_amend_order_call(response, call)
        if call.name == "update_basket":
            return await self._execute_update_basket_call(response, call)
        return None, self._clarification(response)

    async def _dispatch_prepare_checkout(self, response: Any, first: Any) -> SimpleNamespace:
        if self.req.channel != "INSTAGRAM":
            return self._clarification(response, "CHECKOUT_NOT_READY")
        prepared = await _collab("_timed_ai_step")(
            "AI_TOOL_CALL",
            "prepare_checkout",
            _collab("prepare_checkout_to_gateway")(self.req, first.args, self.message_text, review_cart=self.review_cart),
        )
        if isinstance(prepared, dict):
            return self._result(response, {**prepared, "session_key": self.session_key})
        return self._reply(response, prepared)

    async def _dispatch_order_tools(self, response: Any, calls: list[Any]) -> SimpleNamespace:
        content_first_text_fn = _collab("content_first_text")
        order_history = [
            {"role": "CUSTOMER", "content": content_first_text_fn(content)}
            for content in self.contents[:-1]
            if getattr(content, "role", None) == "user"
        ]
        outcome = await _collab("invoke_order_tools_to_gateway")(
            calls,
            seller_id=self.req.seller_id,
            conversation_id=self.req.conversation_id,
            user_id=self.req.user_id,
            message_id=self.req.message_id,
            session_key=self.session_key,
            current_text=self.message_text,
            history=order_history,
            custom_prompt=self.req.custom_prompt,
            reply_language=self.req.reply_language,
            channel=self.req.channel,
            message_fragments=self.req.message_fragments,
            ai_epoch=self.req.ai_epoch,
            review_cart=self.review_cart,
            verify_mutation=self.verify_mutation,
        )
        if not isinstance(outcome, OrderToolOutcome):
            return self._clarification(response)
        _collab("_trace_pipeline")("AI_ORDER_RESULT", result=outcome.outcome, tool_name="submit_order")
        return self._reply(response, outcome)

    async def _dispatch_terminal_tool(self, response: Any, calls: list[Any]) -> SimpleNamespace:
        first = calls[0]
        if first.name == "prepare_checkout":
            return await self._dispatch_prepare_checkout(response, first)
        return await self._dispatch_order_tools(response, calls)

    def _allowed_tool_names(self) -> tuple[list[Any], set[str]]:
        eligible_tools = filter_tools_for_channel(self.req.channel, self.config.tools or [], self.checkout_context)
        allowed_names = {
            declaration.name for tool in eligible_tools for declaration in tool.function_declarations or []
        }
        return eligible_tools, allowed_names

    async def _execute_tool_batch(
        self, response: Any, calls: list[Any]
    ) -> tuple[Optional[list[types.Part]], Optional[SimpleNamespace]]:
        responses: list[types.Part] = []
        for call in calls:
            text, terminal_result = await self._execute_call(response, call)
            if terminal_result is not None:
                return None, terminal_result
            arguments: dict[str, Any] = {"name": call.name, "response": {"result": text}}
            if getattr(call, "id", None):
                arguments["id"] = call.id
            responses.append(types.Part(function_response=types.FunctionResponse(**arguments)))
        return responses, None

    async def _continue_after_tools(
        self, response: Any, inspected: Any, responses: list[types.Part], meta: dict[str, Any]
    ) -> tuple[Any, Optional[SimpleNamespace]]:
        if self.model_calls >= self.max_model_calls:
            return None, self._clarification(response)
        self.tool_history.extend([_build_model_turn_content(inspected.content), types.Content(role="user", parts=responses)])
        keep_tools = meta["keep_tools"]
        continuation_config = self.config.model_copy(update={
            "tools": meta["eligible_tools"] if keep_tools else None,
            "tool_config": None,
            "response_mime_type": None if keep_tools else "application/json",
        })
        next_response = await self.invoke_model(contents=self.tool_history, config=continuation_config, deadline=self.deadline)
        if not keep_tools:
            final_response = _checked_model_response(next_response)
            if final_response.function_calls:
                return None, self._clarification(next_response)
            return None, self._result(next_response)
        return next_response, None

    def _classify_and_check_batch(self, response: Any, calls: list[Any]) -> tuple[bool, bool, Optional[SimpleNamespace]]:
        names = {call.name for call in calls}
        searches_only = names == {"search_store"}
        edits_only = names == {"update_basket"}
        orders_only = names.issubset(ORDER_TOOL_ALIASES)
        if not _is_valid_call_batch(calls, names, searches_only, orders_only):
            return False, False, self._clarification(response)
        if self.deadline is not None and self.deadline <= time.time():
            return False, False, self._clarification(response)
        return searches_only or edits_only, orders_only, None

    async def _execute_and_continue(
        self, response: Any, inspected: Any, calls: list[Any], meta: dict[str, Any]
    ) -> tuple[Any, Optional[SimpleNamespace]]:
        responses, batch_terminal = await self._execute_tool_batch(response, calls)
        if batch_terminal is not None or responses is None:
            return None, batch_terminal
        return await self._continue_after_tools(response, inspected, responses, meta)

    async def _run_turn_step(self, response: Any) -> tuple[Any, Optional[SimpleNamespace]]:
        inspected = _checked_model_response(response)
        calls = inspected.function_calls
        if not calls:
            return None, self._result(response)
        eligible_tools, allowed_names = self._allowed_tool_names()
        validation_terminal = self._validate_calls(response, calls, allowed_names)
        if validation_terminal is not None:
            return None, validation_terminal
        keep_tools, orders_only, batch_error = self._classify_and_check_batch(response, calls)
        if batch_error is not None:
            return None, batch_error
        if calls[0].name == "prepare_checkout" or orders_only:
            return None, await self._dispatch_terminal_tool(response, calls)
        return await self._execute_and_continue(
            response, inspected, calls, {"eligible_tools": eligible_tools, "keep_tools": keep_tools}
        )

    async def run(self, response: Any) -> SimpleNamespace:
        while True:
            next_response, terminal = await self._run_turn_step(response)
            if terminal is not None:
                return terminal
            response = next_response


async def _continue_chat_tools(response: Any, context: Optional[TurnToolContext] = None, **kwargs: Any) -> SimpleNamespace:
    ctx = context if isinstance(context, TurnToolContext) else TurnToolContext(**kwargs)
    return await TurnToolRunner(ctx).run(response)
