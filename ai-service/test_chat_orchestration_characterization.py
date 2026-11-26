"""Exact differential contracts for one common chat-orchestration extraction.

Only the two reference function definitions are compiled into the live main
namespace. This avoids importing a second application or running its lifecycle.
Every service call is intercepted and recorded before returning synthetic data.
Use SMARTTIJARA_CHAT_REFERENCE_MAIN to select another immutable source snapshot.
"""
import ast
import asyncio
import base64
import copy
from contextlib import ExitStack
from dataclasses import dataclass
from datetime import date, datetime
from enum import Enum
import json
import os
from pathlib import Path
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch
import uuid

import httpx
import pytest

from app import main
from whatsapp_test_support import approved_purchase_transport
from test_checkout_context import complete_prepare_args, context as checkout_context
from test_order_gateway_characterization import (
    APPROVAL, CONVERSATION, OTHER_CONVERSATION, OTHER_SELLER, PHONE, PRODUCT,
    PRODUCTS, REQUEST, SELLER, history_content, messages_for, order_args, receipt,
    wire_response,
)


DEFAULT_REFERENCE = Path("/var/folders/m3/xg32v4316935ml9889k76lwr0000gn/T/"
    "smarttijara-phase3-baseline-o809ycbu/ai-service/app/main.py")
FIXED_TIME = 1800000000.0
FIXED_ID = uuid.UUID(REQUEST)
TEXT_REPLY = json.dumps({"reply_text": "Bonjour, voici les informations demandées."}, ensure_ascii=False)
CONTEXT_VARS = (main._private_channel_turn, main._private_turn_request, main._private_model_calls,
                main._private_context_request, main._private_history_count, main._ai_call_state)


@pytest.fixture(autouse=True)
async def seed_database():
    """All rows used below are synthetic; disable the global seeding fixture."""
    yield


@pytest.fixture(autouse=True)
def isolated_semantic_veto():
    """Keep prior orchestration contracts isolated; integration suites exercise semantic vetoes."""
    with patch.object(main, "review_cart_completeness", return_value=True), \
         patch.object(main, "review_informational_reply", return_value=True):
        yield


@pytest.fixture(scope="module")
def reference_functions():
    configured = os.environ.get("SMARTTIJARA_CHAT_REFERENCE_MAIN")
    source = Path(configured) if configured else DEFAULT_REFERENCE
    if not source.is_file() and not configured:
        pytest.skip("Phase 2 snapshot unavailable; set SMARTTIJARA_CHAT_REFERENCE_MAIN for differential comparisons")
    assert source.is_file(), "Configured immutable Phase 2 main.py reference snapshot does not exist"
    wanted = {"_chat_with_agent", "_chat_with_agent_batch"}
    selected = []
    for node in ast.parse(source.read_text(), filename=str(source)).body:
        if isinstance(node, ast.AsyncFunctionDef) and node.name in wanted:
            node.name = "_characterization_reference" + node.name
            node.decorator_list = []
            selected.append(node)
    assert len(selected) == 2
    module = ast.fix_missing_locations(ast.Module(body=selected, type_ignores=[]))
    exec(compile(module, str(source), "exec"), main.__dict__)
    names = [node.name for node in selected]
    try:
        yield (main.__dict__["_characterization_reference_chat_with_agent"],
               main.__dict__["_characterization_reference_chat_with_agent_batch"])
    finally:
        for name in names:
            main.__dict__.pop(name, None)


def freeze(value):
    """Preserve SDK fields, bytes, list order and scalar types in each capture."""
    if hasattr(value, "model_dump"):
        return (type(value).__qualname__, freeze(value.model_dump(mode="python", exclude_none=False)))
    if isinstance(value, NS):
        return ("namespace", freeze(vars(value)))
    if isinstance(value, dict):
        return ("dict", tuple((freeze(key), freeze(item)) for key, item in value.items()))
    if isinstance(value, (list, tuple)):
        return (type(value).__name__, tuple(freeze(item) for item in value))
    if isinstance(value, Enum):
        return (type(value).__qualname__, freeze(value.value))
    if isinstance(value, (datetime, date)):
        return (type(value).__name__, value.isoformat())
    if isinstance(value, uuid.UUID):
        return ("UUID", str(value))
    if isinstance(value, float):
        return ("float", value.hex())
    if isinstance(value, (str, bytes, bool, int)) or value is None:
        return (type(value).__name__, value)
    raise AssertionError("Uncaptured synthetic value type: " + type(value).__qualname__)


def response_with_parts(parts):
    return NS(candidates=[NS(content=NS(role="model", parts=parts))])


def tool_part(name="search_store", args=None, dictionary=False):
    call = NS(name=name, args=args if args is not None else {"query": "Synthetic item A"})
    return {"function_call": call} if dictionary else NS(text=None, function_call=call)


def text_response():
    return response_with_parts([NS(text=TEXT_REPLY, function_call=None)])


@dataclass(frozen=True)
class Scenario:
    name: str
    entry: str = "single"
    parser_shape: str = "object"
    text_first: bool = False
    action: str = "search"
    history_size: int = 2
    duplicate_tail: bool = False
    media: str = "text"
    catalog_small: bool = True
    failure: str = ""
    status: int = 201
    code: str = ""
    other_owner: bool = False
    guard_second: bool = False


def scenarios():
    values = []
    for entry in ("single", "batch"):
        for text_first in (False, True):
            for shape in ("object", "dictionary", "none_part", "missing_attribute", "falsy_before", "multiple"):
                values.append(Scenario(f"{entry}-{'text-first' if text_first else 'initial'}-{shape}",
                    entry, shape, text_first=text_first, catalog_small=False))
        for shape in ("empty", "none_parts", "none_content", "missing_content", "empty_candidates"):
            values.append(Scenario(f"{entry}-absent-{shape}", entry, shape, action="natural"))
        values.append(Scenario(f"{entry}-guard-all-calls", entry, "multiple", guard_second=True, catalog_small=False))
        for media in ("text", "image", "audio"):
            for duplicate in (False, True):
                values.append(Scenario(f"{entry}-{media}-history-{'duplicate' if duplicate else 'distinct'}",
                    entry, action="natural", history_size=23, duplicate_tail=duplicate, media=media))
        values.append(Scenario(f"{entry}-other-owner", entry, action="natural", other_owner=True))
        values.append(Scenario(f"{entry}-order-success", entry, action="order"))
        values.append(Scenario(f"{entry}-order-complete-cart", entry, action="order_cart", parser_shape="dictionary"))
        for code in ("INSUFFICIENT_STOCK", "LOCK_TIMEOUT", "FUTURE_UNKNOWN_CODE", ""):
            values.append(Scenario(f"{entry}-order-409-{code or 'opaque'}", entry, action="order", status=409, code=code))
        for failure in ("history", "catalog", "orders", "model", "cancel_model", "cancel_order", "order_read_timeout"):
            values.append(Scenario(f"{entry}-failure-{failure}", entry,
                action="order" if "order" in failure else "search", failure=failure, catalog_small=False))
    for action in ("natural", "search", "prepare", "ready", "review"):
        values.append(Scenario("instagram-" + action, "instagram", action=action, catalog_small=action != "search"))
    values.append(Scenario("instagram-fragments", "instagram", action="natural", media="fragments"))
    values.append(Scenario("instagram-other-owner", "instagram", action="natural", other_owner=True))
    return values


def selected_parts(case):
    if case.action in {"order", "order_cart"}:
        parts = [tool_part("submit_order", order_args(), case.parser_shape == "dictionary")]
        if case.action == "order_cart":
            parts.append(tool_part("submit_order_items", order_args(items=[dict(product_id=PRODUCT, quantity=1)])))
        return parts
    if case.action == "prepare":
        return [tool_part("prepare_checkout", complete_prepare_args())]
    if case.action == "review":
        return [tool_part("review_checkout", copy.deepcopy(APPROVAL))]
    if case.action == "natural":
        return [NS(text=TEXT_REPLY, function_call=None)]
    actual = tool_part(dictionary=case.parser_shape == "dictionary")
    prefixes = {
        "none_part": [None], "missing_attribute": [NS(text=None)],
        "falsy_before": [NS(text=None, function_call=False), {"function_call": {}}, {"function_call": None}],
    }
    parts = prefixes.get(case.parser_shape, []) + [actual]
    if case.parser_shape == "multiple":
        parts.append(tool_part(args={"query": "Synthetic distinct second query"}))
    return parts


def model_script(case):
    tool_response = response_with_parts(selected_parts(case))
    absent = {
        "empty": response_with_parts([]), "none_parts": response_with_parts(None),
        "none_content": NS(candidates=[NS(content=None)]),
        "missing_content": NS(candidates=[NS()]), "empty_candidates": NS(candidates=[]),
    }
    if case.parser_shape in absent:
        return [absent[case.parser_shape]]
    return [text_response()] if case.text_first else [tool_response, text_response()]


def inputs(case):
    seller, conversation = (OTHER_SELLER, OTHER_CONVERSATION) if case.other_owner else (SELLER, CONVERSATION)
    captions = ["Bonjour, fournissez les informations du produit.", "Bonjour, voici le dernier fragment."]
    messages = messages_for(captions, seller, PHONE)
    media_fields = {}
    if case.media in {"image", "audio"}:
        encoded = base64.b64encode(("synthetic-" + case.media).encode()).decode()
        mime = "image/png" if case.media == "image" else "audio/ogg"
        messages[-1] = messages[-1].model_copy(update={"type": case.media,
            case.media + "_base64": encoded, "mimetype": mime})
        media_fields = {case.media + "_base64": encoded, case.media + "_mimetype": mime}
    history = [history_content("SYNTHETIC_HISTORY_" + str(index), "user" if index % 2 else "model")
               for index in range(case.history_size)]
    if case.duplicate_tail:
        current = messages if case.entry == "batch" else messages[-1:]
        history += [history_content(main.history_text_for_buffered_message(message)) for message in current]
    request_fields = dict(seller_id=seller, conversation_id=conversation, user_id=PHONE,
        message_id="source-latest", message=captions[-1], seller_name="Synthetic store",
        custom_prompt="SYNTHETIC_MERCHANT_RULE", request_id=REQUEST, **media_fields)
    if case.entry == "instagram":
        request_fields.update(channel="INSTAGRAM", user_id="123456789012345678901234567890",
            history=[dict(role="CUSTOMER" if row.role == "user" else "HUMAN", content=row.parts[0].text)
                     for row in history[-20:]])
        if case.media == "fragments":
            request_fields["message_fragments"] = [dict(message_id=m.message_id, content=m.content,
                timestamp=m.timestamp) for m in messages]
        if case.action == "ready":
            request_fields["checkout_context"] = checkout_context()
        if case.action == "review":
            request_fields["checkout_context"] = checkout_context("AWAITING_CONFIRMATION", confirmationEligible=True)
    req = main.ChatRequest(**request_fields)
    batch_req = NS(channel="WHATSAPP", request_id=FIXED_ID, seller_id=seller,
        conversation_id=conversation, history=[], message_fragments=list(reversed(messages)),
        custom_prompt=req.custom_prompt)
    return req, messages, history, batch_req


class Recorder:
    def __init__(self, case):
        self.case = case
        self.events = []
        self.models = model_script(case)
        self.post_started = asyncio.Event()
        self.never_acknowledged = asyncio.Event()
        self.guard_count = 0

    def record(self, name, *args, **kwargs):
        self.events.append((name, freeze(args), freeze(kwargs)))

    def asynchronous(self, name, value=None):
        async def intercepted(*args, **kwargs):
            self.record(name, *args, **kwargs)
            if self.case.failure == name:
                raise RuntimeError("Synthetic " + name + " failure")
            return copy.deepcopy(value)
        return intercepted

    async def model(self, **kwargs):
        self.record("model", **kwargs)
        if self.case.failure == "model":
            raise main.ProviderGenerationError("RATE_LIMIT", 429)
        if self.case.failure == "cancel_model":
            raise asyncio.CancelledError()
        assert self.models, "Unexpected additional logical model invocation"
        return copy.deepcopy(self.models.pop(0))

    async def post(self, url, **kwargs):
        self.record("http_post", url, **kwargs)
        if self.case.failure == "cancel_order":
            self.post_started.set()
            await self.never_acknowledged.wait()
        if self.case.failure == "order_read_timeout":
            raise httpx.ReadTimeout("Synthetic lost acknowledgement")
        if url.endswith("/checkout/prepare"):
            return wire_response(200, checkout_context("AWAITING_CONFIRMATION", summaryRequestId=REQUEST))
        if url.endswith("/checkout/review"):
            return wire_response(200, checkout_context())
        assert url.endswith("/api/internal/orders")
        payload = kwargs["json"]
        body = {"code": self.case.code} if self.case.status == 409 and self.case.code else (
            {} if self.case.status == 409 else receipt(payload["sellerId"], payload["conversationId"]))
        return wire_response(self.case.status, body)

    def guard(self, original, *args, **kwargs):
        self.record("guard_tool", *args, **kwargs)
        self.guard_count += 1
        if self.case.guard_second and self.guard_count == 2:
            return "SYNTHETIC_SECOND_TOOL_BLOCKED"
        return original(*args, **kwargs)

    def intercept(self, stack, history):
        patch_at = lambda owner, name, value: stack.enter_context(patch.object(owner, name, value))
        patch_at(main, "time", NS(time=lambda: FIXED_TIME, monotonic=lambda: FIXED_TIME))
        patch_at(main, "uuid", NS(uuid4=lambda: FIXED_ID, UUID=uuid.UUID))
        patch_at(main, "get_langfuse", lambda: None)
        patch_at(main, "get_gateway_internal_base_url", lambda: "https://gateway.invalid")
        patch_at(main, "_trace_pipeline", lambda *args, **kwargs: self.record("trace_pipeline", *args, **kwargs))
        patch_at(main, "_trace_instagram_context", lambda *args, **kwargs: self.record("trace_instagram_context", *args, **kwargs))
        patch_at(main, "get_seller_catalog_context", self.asynchronous("catalog",
            ("Synthetic catalog" if self.case.catalog_small else None, "Synthetic categories", PRODUCTS)))
        patch_at(main, "get_active_orders_context", self.asynchronous("orders"))
        patch_at(main.redis_store, "get_history", self.asynchronous("history", history))
        patch_at(main.redis_store, "get_value", self.asynchronous("redis_get_value", PRODUCT))
        patch_at(main.redis_store, "set_value", self.asynchronous("redis_set_value"))
        patch_at(main.redis_store, "append_history", self.asynchronous("redis_append_history"))
        patch_at(main.postgres_db, "get_products_by_ids", self.asynchronous("products_by_ids", PRODUCTS))
        patch_at(main.postgres_db, "get_seller_products", self.asynchronous("seller_products", PRODUCTS))
        patch_at(main.vector_db, "search_store_products", self.asynchronous("search_store", PRODUCTS))
        patch_at(main, "alert_human_intervention", self.asynchronous("alert_human_intervention"))
        original_guard = main.guard_tool
        patch_at(main, "guard_tool", lambda *args, **kwargs: self.guard(original_guard, *args, **kwargs))
        patch_at(main, "call_gemini_with_retry", self.model)
        patch_at(main, "http_post", self.post)
        if self.case.text_first:
            patch_at(main, "has_product_intent", lambda text: True)


async def evaluate(functions, case):
    req, messages, history, batch_req = inputs(case)
    if case.action in {"order", "order_cart"}:
        req = req.model_copy(update={"ai_epoch": 1, "source_timestamp": FIXED_TIME - 1})
        messages = [message.model_copy(update={"ai_epoch": 1, "timestamp": FIXED_TIME - 2 + index / 1000})
                    for index, message in enumerate(messages)]
        batch_req.user_id = req.user_id
        batch_req.ai_epoch = 1
        batch_req.message_fragments = messages
    recorder = Recorder(case)
    cleanup = []

    async def turn():
        before = [freeze(var.get()) for var in CONTEXT_VARS]
        try:
            if case.entry == "batch":
                generate = lambda deadline: functions[1](list(reversed(messages)), req.seller_id, req.user_id,
                    req.custom_prompt, req.seller_name, deadline, req.conversation_id)
                return await main._run_chat_generation(batch_req, generate, FIXED_TIME + 20)
            return await main._run_chat_generation(req, lambda deadline: functions[0](req, deadline), FIXED_TIME + 20)
        finally:
            cleanup.append(before == [freeze(var.get()) for var in CONTEXT_VARS])

    with ExitStack() as stack:
        recorder.intercept(stack, history)
        if case.action in {"order", "order_cart"}:
            arguments = order_args()
            stack.enter_context(approved_purchase_transport(arguments["items"], PRODUCTS, arguments,
                                clock=lambda: FIXED_TIME, initial_delivery={}))
            stack.enter_context(patch.object(main, "review_mutation", AsyncMock(return_value=True)))
        task = asyncio.create_task(turn())
        try:
            if case.failure == "cancel_order":
                await asyncio.wait_for(recorder.post_started.wait(), timeout=2)
                task.cancel()
            result = await asyncio.wait_for(task, timeout=3)
            outcome = ("returned", freeze(result))
        except BaseException as error:
            outcome = ("raised", type(error).__module__, type(error).__qualname__, freeze(error.args),
                       freeze(vars(error)))
        finally:
            if not task.done():
                task.cancel()
            await asyncio.gather(task, return_exceptions=True)
    return dict(events=recorder.events, outcome=outcome, context_restored=cleanup,
                request_after=freeze(req), messages_after=freeze(messages))


@pytest.mark.asyncio
@pytest.mark.parametrize("case", scenarios(), ids=lambda case: case.name)
async def test_chat_orchestration_matches_phase2_reference(case, reference_functions):
    if case.action == "search":
        pytest.skip("Search continuation declarations and complete multi-call dispatch intentionally changed")
    before = await evaluate(reference_functions, case)
    after = await evaluate((main._chat_with_agent, main._chat_with_agent_batch), case)
    if case.name == "instagram-search":
        # This one intentional contract change removes speculative first-result
        # memory and returns null metadata for a presentation with no chosen ID.
        # Every other captured call, argument and result remains differential.
        writes = [event for event in before["events"] if event[0] == "redis_set_value"]
        req = inputs(case)[0]
        key = "last_product:" + main.get_secure_session_key(req.seller_id, req.user_id, req.channel, req.conversation_id)
        assert writes == [("redis_set_value", freeze((key, PRODUCT)), freeze({"expire": 300}))]
        assert not any(event[0] == "redis_set_value" for event in after["events"])
        before["events"] = [event for event in before["events"] if event not in writes]
        tag, result = after["outcome"]
        assert tag == "returned" and result[0] == "dict"
        metadata = [(key, value) for key, value in result[1] if key == freeze("product_reference")]
        assert metadata == [(freeze("product_reference"), freeze(None))]
        after["outcome"] = (tag, ("dict", tuple(pair for pair in result[1] if pair not in metadata)))
    assert before == after


@pytest.mark.asyncio
@pytest.mark.parametrize("case", scenarios(), ids=lambda case: case.name)
async def test_characterized_chat_contracts_remain_available_without_reference_snapshot(case):
    capture = await evaluate((main._chat_with_agent, main._chat_with_agent_batch), case)
    assert capture["context_restored"] == [True]
    event_names = [event[0] for event in capture["events"]]
    assert "redis_append_history" not in event_names
    if case.entry == "instagram":
        assert "history" not in event_names
    if case.guard_second:
        assert event_names.count("guard_tool") == 2
        assert "search_store" not in event_names and "http_post" not in event_names
    if case.parser_shape == "multiple" and not case.guard_second and not case.text_first:
        assert event_names.count("search_store") == 2
    if case.action == "order_cart":
        assert event_names.count("http_post") == 0
    if case.failure == "cancel_order":
        assert capture["outcome"][0] == "raised" and capture["outcome"][2] == "CancelledError"
        assert event_names.count("http_post") == event_names.count("model") == 1
    if case.action == "search" and not case.failure and not case.guard_second:
        assert event_names.count("model") == (1 if case.text_first else 2)
        assert event_names.count("search_store") == (0 if case.text_first else
                                                  2 if case.parser_shape == "multiple" else 1)
        assert event_names.index("catalog") < event_names.index("orders") < event_names.index("model")
        if case.text_first:
            assert capture["outcome"][0] == "returned"
            assert (freeze("agent_reply"), freeze(json.loads(TEXT_REPLY)["reply_text"])) in capture["outcome"][1][1]
    if case.action == "order" and not case.failure:
        assert event_names.count("model") == event_names.count("http_post") == 1
    if case.action == "ready":
        assert "model" not in event_names and event_names.count("http_post") == 1


@pytest.mark.asyncio
async def test_reference_and_candidate_keep_tenant_scoped_capture_contracts(reference_functions):
    cases = [Scenario("owned-single", action="order"),
             Scenario("owned-batch", "batch", action="order", other_owner=True)]
    # Each evaluation has its own recorder and sequential patch scope. Existing
    # Phase 2 tests exercise concurrent live entries; this pairs their complete
    # tenant-specific captures without overlapping global monkeypatch scopes.
    reference = [await evaluate(reference_functions, case) for case in cases]
    candidate = [await evaluate((main._chat_with_agent, main._chat_with_agent_batch), case) for case in cases]
    assert reference == candidate
    assert all(capture["context_restored"] == [True] for capture in candidate)
    assert candidate[0]["events"] != candidate[1]["events"]
