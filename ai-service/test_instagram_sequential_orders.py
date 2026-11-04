"""Synthetic sequential-purchase proposals; Java remains checkout authority."""
import copy
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from app.channel_capabilities import OrderToolOutcome
from test_checkout_context import complete_prepare_args, context, model_answer, receipt, wire_response
from test_instagram_ai import CONVERSATION, REQUEST, SELLER, ai_request, buffered, claim, response


PREVIOUS_CHECKOUT = "8cf82d83-2e6d-4301-9e2a-7c3959ba8329"
PRODUCT = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
NEW_PURCHASE = {"intent": "NEW_PURCHASE_INTENT", "ambiguous": False}
SUMMARY = "Produit synthétique B, quantité 1, total 10 MAD. Confirmez ce nouveau récapitulatif ?"


@pytest.fixture(autouse=True)
async def seed_database():
    yield


@pytest.fixture(autouse=True)
def isolated_semantic_veto():
    """Keep successor provenance proofs isolated from separately tested semantic vetoes."""
    with patch.object(main, "review_cart_completeness", AsyncMock(return_value=True)), \
         patch.object(main, "review_informational_reply", AsyncMock(return_value=True)):
        yield


def evidence(**changes):
    value = {"previousCheckoutId": PREVIOUS_CHECKOUT,
             "sourceMessageIds": ["synthetic-purchase-start", "synthetic-mid"]}
    value.update(changes)
    return value


def fresh_context(proof=None):
    return {"status": "NONE", "reason": "CHECKOUT_NEW_PURCHASE_REQUIRED",
            "purchaseEvidence": evidence() if proof is None else proof}


def prepare_args(proposal=None, **changes):
    value = complete_prepare_args()
    value["purchase_intent"] = copy.deepcopy(NEW_PURCHASE if proposal is None else proposal)
    value.update(changes)
    return value


@pytest.fixture
def dependencies():
    quote = context("AWAITING_CONFIRMATION", summary=SUMMARY)
    resolved = {"outcome": "SUCCESS", "items": [{"product_id": PRODUCT,
                "product_name": "Synthetic product B", "quantity": 1, "agreed_unit_price": 10}]}
    with patch.object(main, "get_langfuse", return_value=None), \
         patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=("Synthetic catalog", "Synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)), \
         patch.object(main.redis_store, "get_history", AsyncMock()) as history, \
         patch.object(main.redis_store, "get_value", AsyncMock()) as memory, \
         patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value=resolved)) as resolver, \
         patch.object(main, "call_gemini_with_retry", AsyncMock()) as model, \
         patch.object(main, "http_post", AsyncMock(return_value=wire_response(200, quote))) as post:
        yield NS(quote=quote, model=model, post=post, resolver=resolver, history=history, memory=memory)


def test_purchase_intent_schema_is_optional_separate_and_contains_no_model_ids():
    parameters = main.prepare_checkout_tool.function_declarations[0].parameters
    purchase = parameters.properties["purchase_intent"]
    assert set(purchase.properties) == {"intent", "ambiguous"}
    assert set(purchase.required) == {"intent", "ambiguous"}
    assert set(purchase.properties["intent"].enum) == {"NEW_PURCHASE_INTENT", "FOLLOW_UP", "UNCLEAR"}
    assert purchase.properties["ambiguous"].type == "BOOLEAN"
    assert "purchase_intent" not in parameters.required
    assert "confirmation" not in parameters.properties
    assert "purchase_intent" not in main.submit_order_tool.function_declarations[0].parameters.properties


@pytest.mark.asyncio
@pytest.mark.parametrize("fragmented", [False, True], ids=["history-and-current", "same-claim-fragments"])
async def test_existing_model_call_prepares_second_summary_with_trusted_semantic_evidence(fragmented, dependencies):
    earlier = "سلام بغيت ميزان 5kg"
    current = "اه عجبني هذا صيفطو ليا"
    req = ai_request(message=current, checkout_context=fresh_context(), history=[
        {"role": "CUSTOMER", "content": earlier},
        {"role": "AI", "content": "Balance Cuisine Digitale 5kg, 130 MAD."}])
    if fragmented:
        req = req.model_copy(update={"history": [], "message_fragments": [
            main.ChatMessageFragment(message_id="synthetic-purchase-start", content=earlier, timestamp=1000),
            main.ChatMessageFragment(message_id="synthetic-mid", content=current, timestamp=1002)]})
    dependencies.model.return_value = model_answer(tool="prepare_checkout", args=prepare_args())
    result = await main.chat_with_agent(req)
    assert result["agent_reply"] == SUMMARY
    dependencies.model.assert_awaited_once()
    dependencies.post.assert_awaited_once()
    dependencies.history.assert_not_awaited()
    call = dependencies.post.call_args
    assert call.args[0].endswith("/api/internal/conversations/checkout/prepare")
    assert call.kwargs["json"]["purchaseIntent"] == NEW_PURCHASE
    assert call.kwargs["json"]["purchaseEvidence"] == evidence()
    assert call.kwargs["json"]["sellerId"] == SELLER and call.kwargs["json"]["conversationId"] == CONVERSATION
    assert call.kwargs["json"]["sourceMessageId"] == "synthetic-mid" and call.kwargs["json"]["requestId"] == REQUEST
    contents = dependencies.model.call_args.kwargs["contents"]
    texts = [part.text for content in contents for part in content.parts if part.text]
    assert earlier in texts and current in texts
    tools = [declaration.name for tool in dependencies.model.call_args.kwargs["config"].tools
             for declaration in tool.function_declarations]
    assert "prepare_checkout" in tools and "submit_order" not in tools and "review_checkout" not in tools


@pytest.mark.asyncio
async def test_model_identifiers_cannot_replace_application_purchase_evidence(dependencies):
    req = ai_request(checkout_context=fresh_context())
    before = copy.deepcopy(req.checkout_context)
    args = prepare_args(purchaseEvidence=evidence(previousCheckoutId=PRODUCT, sourceMessageIds=["fabricated"]),
                        sourceMessageId="fabricated", requestId=PRODUCT, checkoutId=PRODUCT,
                        sellerId=PRODUCT, conversationId=PRODUCT)
    result = await main.prepare_checkout_to_gateway(req, args, "Synthetic new purchase")
    assert result["agent_reply"] == SUMMARY
    payload = dependencies.post.call_args.kwargs["json"]
    assert payload["purchaseEvidence"] == before["purchaseEvidence"]
    assert payload["purchaseEvidence"] is not req.checkout_context["purchaseEvidence"]
    assert payload["purchaseEvidence"]["sourceMessageIds"] is not req.checkout_context["purchaseEvidence"]["sourceMessageIds"]
    assert payload["sellerId"] == SELLER and payload["conversationId"] == CONVERSATION
    assert payload["requestId"] == REQUEST and payload["sourceMessageId"] == "synthetic-mid"
    assert "checkoutId" not in payload
    assert req.checkout_context == before


INVALID_PROPOSALS = [
    None, {}, {"intent": "CONFIRM_ORDER", "ambiguous": False},
    {"intent": "FOLLOW_UP", "ambiguous": False}, {"intent": "UNCLEAR", "ambiguous": True},
    {"intent": "NEW_PURCHASE_INTENT", "ambiguous": True},
    {"intent": "NEW_PURCHASE_INTENT", "ambiguous": "false"},
    {"intent": "NEW_PURCHASE_INTENT", "ambiguous": 0},
    {"intent": "new_purchase_intent", "ambiguous": False},
    {"intent": "NEW_PURCHASE_INTENT", "ambiguous": False, "sourceMessageIds": ["fabricated"]},
    {"intent": "NEW_PURCHASE_INTENT", "ambiguous": False, "explicit_approval": True},
]


@pytest.mark.asyncio
@pytest.mark.parametrize("proposal", INVALID_PROPOSALS)
async def test_rollover_without_strict_new_purchase_proposal_fails_before_catalog_and_http(proposal, dependencies):
    args = complete_prepare_args()
    if proposal is not None:
        args["purchase_intent"] = proposal
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=fresh_context()), args, "Synthetic current message")
    assert isinstance(result, OrderToolOutcome) and result.outcome == "BUSINESS_REJECTION"
    assert result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.resolver.assert_not_awaited()
    dependencies.memory.assert_not_awaited()
    dependencies.post.assert_not_awaited()


INVALID_EVIDENCE = [
    {}, False, "fabricated", {"previousCheckoutId": "not-uuid", "sourceMessageIds": ["synthetic-mid"]},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": []},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": "synthetic-mid"},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": ["synthetic-mid", "synthetic-mid"]},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": [False]},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": [""]},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": [" "]},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": ["x" * 513]},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": ["source-" + str(index) for index in range(201)]},
    {"previousCheckoutId": PREVIOUS_CHECKOUT, "sourceMessageIds": ["synthetic-mid"], "checkoutId": PRODUCT},
]


@pytest.mark.asyncio
@pytest.mark.parametrize("proof", INVALID_EVIDENCE)
async def test_malformed_application_evidence_cannot_be_sent_as_rollover_proof(proof, dependencies):
    req = ai_request(checkout_context=fresh_context(proof))
    result = await main.prepare_checkout_to_gateway(req, prepare_args(), "Synthetic new purchase")
    assert isinstance(result, OrderToolOutcome) and result.outcome == "BUSINESS_REJECTION"
    assert result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.resolver.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_explicit_null_evidence_marker_cannot_fall_back_to_first_purchase(dependencies):
    ctx = fresh_context()
    ctx["purchaseEvidence"] = None
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=ctx), prepare_args(), "Synthetic new purchase")
    assert isinstance(result, OrderToolOutcome) and result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.resolver.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_trusted_evidence_upper_bounds_preserve_complete_source_order(dependencies):
    source_ids = ["x" * 512] + ["synthetic-source-" + str(index) for index in range(198)] + ["synthetic-mid"]
    proof = evidence(sourceMessageIds=source_ids)
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=fresh_context(proof)),
                                                    prepare_args(), "Synthetic new purchase")
    assert result["agent_reply"] == SUMMARY
    assert dependencies.post.call_args.kwargs["json"]["purchaseEvidence"]["sourceMessageIds"] == source_ids
    dependencies.post.assert_awaited_once()


@pytest.mark.asyncio
async def test_first_purchase_keeps_legacy_prepare_payload_without_model_evidence(dependencies):
    req = ai_request(checkout_context={"status": "NONE"})
    result = await main.prepare_checkout_to_gateway(req, complete_prepare_args(purchaseEvidence=evidence()), "Bonjour")
    assert result["agent_reply"] == SUMMARY
    payload = dependencies.post.call_args.kwargs["json"]
    assert "purchaseEvidence" not in payload and "purchaseIntent" not in payload
    dependencies.post.assert_awaited_once()


@pytest.mark.asyncio
async def test_verified_legacy_recovery_passes_only_gateway_evidence_and_requires_new_summary(dependencies):
    ctx = dict(fresh_context(), successorRecovery="VERIFIED")
    original = copy.deepcopy(ctx)
    args = prepare_args(purchaseEvidence=evidence(previousCheckoutId=PRODUCT, sourceMessageIds=["fabricated"]),
                        sourceMessageId="fabricated", requestId=PRODUCT, checkoutId=PRODUCT)
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=ctx), args, "صفي صفطو ليا")
    assert result["agent_reply"] == SUMMARY
    payload = dependencies.post.call_args.kwargs["json"]
    assert payload["purchaseIntent"] == NEW_PURCHASE
    assert payload["purchaseEvidence"] == original["purchaseEvidence"]
    assert payload["sellerId"] == SELLER and payload["conversationId"] == CONVERSATION
    assert payload["sourceMessageId"] == "synthetic-mid" and payload["requestId"] == REQUEST
    assert "checkoutId" not in payload and "successorRecovery" not in payload
    assert ctx == original
    dependencies.post.assert_awaited_once()
    assert dependencies.post.call_args.args[0].endswith("/api/internal/conversations/checkout/prepare")


@pytest.mark.asyncio
@pytest.mark.parametrize("marker", ["REQUIRED", "UNKNOWN", "verified", None, False, {}, []])
@pytest.mark.parametrize("with_evidence", [False, True])
async def test_unverified_recovery_never_falls_back_or_uses_model_evidence(marker, with_evidence, dependencies):
    ctx = {"status": "NONE", "reason": "CHECKOUT_NEW_PURCHASE_REQUIRED", "successorRecovery": marker}
    if with_evidence:
        ctx["purchaseEvidence"] = evidence()
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=ctx),
                                                    prepare_args(purchaseEvidence=evidence()), "Synthetic purchase")
    assert isinstance(result, OrderToolOutcome) and result.outcome == "BUSINESS_REJECTION"
    assert result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.resolver.assert_not_awaited()
    dependencies.memory.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("ctx", [
    {"status": "NONE", "successorRecovery": "VERIFIED"},
    {"status": "READY", "successorRecovery": "VERIFIED", "purchaseEvidence": evidence()},
    {"status": "AWAITING_CONFIRMATION", "successorRecovery": "VERIFIED", "purchaseEvidence": evidence()},
    {"status": "CONSUMED", "successorRecovery": "VERIFIED", "purchaseEvidence": evidence()},
    {"successorRecovery": "VERIFIED", "purchaseEvidence": evidence()},
])
async def test_verified_recovery_marker_without_successor_contract_cannot_prepare(ctx, dependencies):
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=ctx), prepare_args(), "Synthetic purchase")
    assert isinstance(result, OrderToolOutcome) and result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.resolver.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("proposal", [
    {"intent": "FOLLOW_UP", "ambiguous": False},
    {"intent": "UNCLEAR", "ambiguous": True},
    {"intent": "NEW_PURCHASE_INTENT", "ambiguous": True},
])
async def test_verified_legacy_boundary_is_not_independent_purchase_intent(proposal, dependencies):
    ctx = dict(fresh_context(), successorRecovery="VERIFIED")
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=ctx), prepare_args(proposal),
                                                    "Synthetic follow-up or ambiguous purchase")
    assert isinstance(result, OrderToolOutcome) and result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.resolver.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("proof", [None, {}, evidence(sourceMessageIds=["synthetic-mid", "synthetic-mid"])])
async def test_verified_legacy_marker_never_substitutes_for_valid_gateway_evidence(proof, dependencies):
    ctx = dict(fresh_context(), successorRecovery="VERIFIED", purchaseEvidence=proof)
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=ctx), prepare_args(), "Synthetic purchase")
    assert isinstance(result, OrderToolOutcome) and result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.resolver.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_required_legacy_recovery_is_reported_before_collecting_delivery_again(dependencies):
    ctx = {"status": "NONE", "reason": "CHECKOUT_NEW_PURCHASE_REQUIRED", "successorRecovery": "REQUIRED"}
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=ctx), {}, "Synthetic purchase")
    assert isinstance(result, OrderToolOutcome) and result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.resolver.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.parametrize("marker", ["VERIFIED", "REQUIRED"])
def test_checkout_normalization_preserves_explicit_successor_recovery(marker):
    from app.checkout_context import canonical_checkout_context
    ctx = dict(fresh_context(), successorRecovery=marker)
    assert canonical_checkout_context(ctx) == ctx


@pytest.mark.asyncio
async def test_exact_consumed_confirmation_still_returns_receipt_without_model_or_new_quote(dependencies):
    ctx = context("CONSUMED", reason="ALREADY_CONFIRMED", receipt=receipt(True))
    result = await main.chat_with_agent(ai_request(checkout_context=ctx, message="اه"))
    assert result["media_url"] is None
    assert "#CMD-000042" in result["agent_reply"] and "1350.00 MAD" in result["agent_reply"]
    dependencies.model.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_worker_passes_fresh_consumed_context_evidence_from_authoritative_claim():
    from app.chat_worker import chat_worker
    ctx = fresh_context()
    post = AsyncMock(side_effect=[response(claim(checkoutContext=ctx)), response({})])
    generation = AsyncMock(return_value={"agent_reply": "Synthetic reply"})
    with patch.object(chat_worker, "_post", post), \
         patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "chat_with_agent", generation):
        await chat_worker._execute_instagram_turn(buffered(), deadline=None)
    request = generation.call_args.args[0]
    assert request.checkout_context == ctx
    assert request.message_id == "synthetic-mid" and str(request.request_id) == REQUEST
    assert request.seller_id == SELLER and request.conversation_id == CONVERSATION
    assert [fragment.message_id for fragment in request.message_fragments] == ["synthetic-mid"]


@pytest.mark.asyncio
@pytest.mark.parametrize("text,proposal", [
    ("فين وصل الطلب ديالي؟", {"intent": "FOLLOW_UP", "ambiguous": False}),
    ("لا ما بغيتوش", {"intent": "UNCLEAR", "ambiguous": True}),
    ("واخا ولكن بدل اللون", {"intent": "UNCLEAR", "ambiguous": True}),
    ("واش كاين التوصيل؟", {"intent": "UNCLEAR", "ambiguous": True}),
])
async def test_nonpurchase_semantic_proposals_do_not_start_checkout_or_order(text, proposal, dependencies):
    result = await main.prepare_checkout_to_gateway(ai_request(checkout_context=fresh_context()),
                                                    prepare_args(proposal), text)
    assert isinstance(result, OrderToolOutcome) and result.rejection_code == "CHECKOUT_NEW_PURCHASE_REQUIRED"
    dependencies.post.assert_not_awaited()
