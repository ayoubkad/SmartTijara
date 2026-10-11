"""Semantic decision boundaries with synthetic data; no model or commerce side effects."""
from types import SimpleNamespace as NS
import json
import logging
from unittest.mock import AsyncMock, patch

import httpx
import pytest

from app import main
from app.order_confirmation import confirmation_review_contents
from test_checkout_context import CHECKOUT, context, receipt, wire_response
from test_instagram_ai import CONVERSATION, REQUEST, SELLER, ai_request as instagram_request


SUMMARY_REQUEST = "670ba47e-7137-4552-9d63-b515b972991d"
APPROVAL = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)


def ai_request(**changes):
    return instagram_request(reply_language="fr", **changes)


@pytest.fixture(autouse=True)
async def seed_database():
    yield


def review_context(**changes):
    value = context("AWAITING_CONFIRMATION", summaryRequestId=SUMMARY_REQUEST, confirmationEligible=True)
    value.update(changes)
    return value


def review_answer(decision=None, parts=None):
    part = NS(function_call=NS(name="review_checkout", args=APPROVAL if decision is None else decision), text=None)
    return NS(candidates=[NS(content=NS(role="model", parts=parts if parts is not None else [part]))])


@pytest.mark.parametrize("bad", [None, {}, {**APPROVAL, "intent": "NEW_ORDER"},
    {**APPROVAL, "explicit_approval": 1}, {**APPROVAL, "ambiguous": True},
    {**APPROVAL, "requested_changes": True}, {**APPROVAL, "checkoutId": CHECKOUT},
    {**APPROVAL, "reply_text": "Synthetic untrusted message"},
    {"intent": "UNCLEAR", "explicit_approval": True, "requested_changes": False, "ambiguous": True},
])
def test_decision_rejects_missing_coerced_unknown_incoherent_or_model_ids(bad):
    from app.order_confirmation import validate_confirmation_decision
    assert validate_confirmation_decision(bad) is None


@pytest.mark.parametrize("intent,approval,changes,ambiguous", [
    ("CONFIRM_ORDER", True, False, False), ("MODIFY_ORDER", False, True, False),
    ("REJECT_ORDER", False, False, False), ("UNCLEAR", False, False, True),
    ("UNCLEAR", False, True, True),
])
def test_decision_accepts_only_consistent_business_enum(intent, approval, changes, ambiguous):
    from app.order_confirmation import validate_confirmation_decision
    value = dict(intent=intent, explicit_approval=approval, requested_changes=changes, ambiguous=ambiguous)
    assert validate_confirmation_decision(value) == value


@pytest.mark.asyncio
async def test_eligible_recap_reuses_one_model_and_binds_review_ids_outside_model():
    quoted = review_context()
    model = AsyncMock(return_value=review_answer())
    post = AsyncMock(side_effect=[wire_response(200, context(summaryRequestId=SUMMARY_REQUEST)), wire_response(201, receipt())])
    with patch.object(main, "call_gemini_with_retry", model), patch.object(main, "http_post", post), \
         patch.object(main, "get_seller_catalog_context", AsyncMock()) as catalog, \
         patch.object(main, "get_active_orders_context", AsyncMock()) as orders:
        result = await main.chat_with_agent(ai_request(message="Synthetic semantic approval", checkout_context=quoted))
    model.assert_awaited_once(); catalog.assert_not_awaited(); orders.assert_not_awaited()
    assert post.await_count == 2
    review = post.await_args_list[0]
    assert review.args[0].endswith("/api/internal/conversations/checkout/review")
    assert review.kwargs["json"] == dict(sellerId=SELLER, conversationId=CONVERSATION, requestId=REQUEST,
        sourceMessageId="synthetic-mid", checkoutId=CHECKOUT, summaryRequestId=SUMMARY_REQUEST, decision=APPROVAL)
    assert post.await_args_list[1].kwargs["json"]["idempotencyKey"] == "checkout:" + CHECKOUT
    assert "enregistrée et confirmée" in result["agent_reply"]
    config = model.call_args.kwargs["config"]
    assert [decl.name for tool in config.tools for decl in tool.function_declarations] == ["review_checkout"]
    assert quoted["summary"] in config.system_instruction
    assert CHECKOUT not in config.system_instruction and SUMMARY_REQUEST not in config.system_instruction


@pytest.mark.asyncio
@pytest.mark.parametrize("decision", [
    dict(intent="MODIFY_ORDER", explicit_approval=False, requested_changes=True, ambiguous=False),
    dict(intent="REJECT_ORDER", explicit_approval=False, requested_changes=False, ambiguous=False),
    dict(intent="UNCLEAR", explicit_approval=False, requested_changes=False, ambiguous=True),
])
async def test_nonconfirmation_reviews_never_submit_or_generate_again(decision):
    post = AsyncMock(return_value=wire_response(200, {"status": "NONE", "reason": "CHECKOUT_CANCELLED"}))
    with patch.object(main, "call_gemini_with_retry", AsyncMock(return_value=review_answer(decision))) as model, \
         patch.object(main, "http_post", post), \
         patch.object(main, "get_seller_catalog_context", AsyncMock()) as catalog:
        result = await main.chat_with_agent(ai_request(checkout_context=review_context()))
    model.assert_awaited_once(); post.assert_awaited_once(); catalog.assert_not_awaited()
    assert post.call_args.args[0].endswith("/checkout/review")
    assert post.call_args.kwargs["json"]["decision"] == decision
    assert "enregistrée et confirmée" not in result["agent_reply"]


@pytest.mark.asyncio
@pytest.mark.parametrize("bad", ["missing", "ids", "boolean", "multiple", "mixed", "wrong_tool", "empty", "thought", "media"])
async def test_invalid_model_decisions_never_authorize_or_submit(bad):
    approval = NS(function_call=NS(name="review_checkout", args=APPROVAL), text=None)
    answer = {
        "missing": review_answer({}), "ids": review_answer({**APPROVAL, "checkoutId": CHECKOUT}),
        "boolean": review_answer({**APPROVAL, "explicit_approval": "true"}),
        "multiple": review_answer(parts=[approval, approval]),
        "mixed": review_answer(parts=[approval, NS(text="Synthetic extra private content", function_call=None)]),
        "wrong_tool": review_answer(parts=[NS(function_call=NS(name="submit_order", args=APPROVAL), text=None)]),
        "empty": review_answer(parts=[]),
        "thought": review_answer(parts=[NS(function_call=NS(name="review_checkout", args=APPROVAL), text=None, thought=True)]),
        "media": review_answer(parts=[NS(function_call=NS(name="review_checkout", args=APPROVAL), text=None, inline_data={"data": "Synthetic private marker"})]),
    }[bad]
    with patch.object(main, "call_gemini_with_retry", AsyncMock(return_value=answer)) as model, \
         patch.object(main, "http_post", AsyncMock()) as post, \
         patch.object(main, "get_seller_catalog_context", AsyncMock()) as catalog:
        result = await main.chat_with_agent(ai_request(checkout_context=review_context()))
    model.assert_awaited_once(); post.assert_not_awaited(); catalog.assert_not_awaited()
    assert "enregistrée et confirmée" not in result["agent_reply"]


@pytest.mark.asyncio
@pytest.mark.parametrize("failure", ["opaque", "malformed", "read_timeout", "wrong_checkout", "not_ready"])
async def test_review_transport_or_binding_failure_never_reposts_or_submits(failure):
    response = wire_response(409, {}) if failure == "opaque" else wire_response(200,
        context(checkoutId=SUMMARY_REQUEST) if failure == "wrong_checkout" else context("AWAITING_CONFIRMATION"))
    if failure == "malformed":
        response.json.side_effect = ValueError("Synthetic private marker")
    post = AsyncMock(side_effect=httpx.ReadTimeout("Synthetic private marker")) if failure == "read_timeout" else AsyncMock(return_value=response)
    with patch.object(main, "call_gemini_with_retry", AsyncMock(return_value=review_answer())) as model, \
         patch.object(main, "http_post", post), \
         patch.object(main, "get_seller_catalog_context", AsyncMock()) as catalog:
        result = await main.chat_with_agent(ai_request(checkout_context=review_context()))
    model.assert_awaited_once(); post.assert_awaited_once(); catalog.assert_not_awaited()
    assert "enregistrée et confirmée" not in result["agent_reply"]


@pytest.mark.asyncio
@pytest.mark.parametrize("decision", [None, {}, {**APPROVAL, "requested_changes": True},
    dict(intent="UNCLEAR", explicit_approval=False, requested_changes=False, ambiguous=True)])
async def test_whatsapp_model_submit_requires_same_valid_semantic_approval_before_lookup(decision):
    args = dict(delivery_name="Synthetic recipient", delivery_phone="212600000123", city="Synthetic city",
                address="Synthetic address", product_name="Synthetic product", quantity=1)
    if decision is not None:
        args["confirmation"] = decision
    with patch.object(main, "resolve_and_anchor_order_items", AsyncMock()) as catalog, \
         patch.object(main.redis_store, "get_value", AsyncMock()) as memory, \
         patch.object(main, "submit_order_to_gateway", AsyncMock()) as submit:
        result = await main.invoke_order_tools_to_gateway([NS(name="submit_order", args=args)], seller_id=SELLER,
            conversation_id=CONVERSATION, user_id="212600000123", message_id="synthetic-source",
            session_key="synthetic-session", current_text="Synthetic customer message")
    catalog.assert_not_awaited(); memory.assert_not_awaited(); submit.assert_not_awaited()
    assert result.outcome == "BUSINESS_REJECTION" and result.rejection_code == "CHECKOUT_CONFIRMATION_REQUIRED"


@pytest.mark.asyncio
async def test_confirmation_provider_429_preserves_shared_degraded_fallback_without_mutation(caplog):
    with patch.object(main, "call_gemini_with_retry", AsyncMock(side_effect=main.ProviderGenerationError("QUOTA_OR_RATE_LIMIT", 429))), \
         patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.chat_with_agent(ai_request(checkout_context=review_context()))
    post.assert_not_awaited()
    assert result["generation_outcome"] == "DEGRADED"
    assert result["failure_category"] == "QUOTA_OR_RATE_LIMIT"
    assert result["provider_http_status"] == 429
    assert "enregistrée et confirmée" not in result["agent_reply"]


@pytest.mark.asyncio
@pytest.mark.parametrize("failure", [TimeoutError("Synthetic private error"), RuntimeError("Synthetic private error")])
async def test_confirmation_model_timeout_or_error_never_mutates(failure, caplog):
    with patch.object(main, "call_gemini_with_retry", AsyncMock(side_effect=failure)), \
         patch.object(main, "http_post", AsyncMock()) as post:
        with pytest.raises(main.ProviderGenerationError):
            await main.chat_with_agent(ai_request(checkout_context=review_context()))
    post.assert_not_awaited()
    assert "Synthetic private error" not in caplog.text


def test_review_preserves_history_roles_and_current_fragment_boundaries_without_ids():
    history = [dict(role="CUSTOMER", content="Synthetic initial request"),
               dict(role="AI", content="Synthetic exact recap"),
               dict(role="HUMAN", content="Synthetic clarification")]
    fragments = [dict(content="Synthetic approval", message_id="private-routing-id"),
                 dict(content="Synthetic correction", message_id="other-private-id")]
    contents = confirmation_review_contents(history, fragments)
    assert [row.role for row in contents] == ["user", "model", "model", "user"]
    import json
    data = json.loads(contents[-1].parts[0].text)
    assert data == {"current_customer_fragments": ["Synthetic approval", "Synthetic correction"]}
    assert "private-routing-id" not in contents[-1].parts[0].text
