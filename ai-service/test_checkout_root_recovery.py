"""Incident regressions with synthetic sources and mocked external providers."""
import copy
import json
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from app.whatsapp_purchase import canonical_summary
from test_bounded_tool_continuation import dependencies, model_response
from test_whatsapp_purchase import purchase, decision, start
from test_trusted_basket import quote
from test_checkout_context import ai_request, complete_prepare_args, context, wire_response


@pytest.mark.parametrize("status", ["CONSUMED", "CANCELLED", "NONE"])
def test_historical_235_mad_quote_is_never_confirmable(status):
    old = dict(quote(), status=status, summary="Huile d'Olive Extra Vierge 1L + Miel Pur de Thym 500g — 235 MAD. واش كتأكد؟")
    assert canonical_summary(old) is None
    reply = main._wa_safe_summary(old, include_basket=True)
    assert "235" not in reply and "واش كتأكد" not in reply and "Huile" not in reply


@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_completed_235_basket_then_recommended_football_two_costs_360(purchase, monkeypatch, entry):
    import test_whatsapp_purchase as fixtures
    football = dict(fixtures.PRODUCTS[0], id="77ebc1e7-e152-49bd-9ac7-5222a39a50fd", name="Ballon Football Taille 5", price=180)
    monkeypatch.setattr(fixtures, "PRODUCTS", [*fixtures.PRODUCTS, football])
    await start(purchase, entry)
    old_id = purchase.state.context["purchaseId"]
    # Reproduce a historical completed Gateway context, with no active Redis basket.
    purchase.state.context["status"] = "CONSUMED"
    purchase.state.context["receipt"] = {}
    purchase.client.values.clear()
    result = await purchase.invoke(entry, sequence=2, text="wax ttbi3o korate", responses=[
        model_response(text="Ballon Football Taille 5 — 180 MAD")])
    assert "Ballon Football Taille 5" in result["agent_reply"]
    result = await purchase.invoke(entry, sequence=3, text="bghite 2", responses=[
        model_response([("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False,
            "items": [{"product_id": football["id"], "product_name": football["name"], "quantity": 2}]})]),
        decision("CONTINUE")])
    assert "Ballon Football Taille 5" in result["agent_reply"] and "360" in result["agent_reply"]
    assert "235" not in result["agent_reply"] and "Huile" not in result["agent_reply"]
    assert purchase.state.context["purchaseId"] != old_id
    assert not purchase.state.order_posts


@pytest.mark.parametrize("text", ["bhite 2", "bghite 2 t3 korate", "bghit 2", "بغيت جوج كرات"])
async def test_initial_instagram_selection_transmits_semantics_bound_to_ingress(text):
    proposal = {"intent": "NEW_PURCHASE_INTENT", "ambiguous": False}
    request = ai_request(message=text, checkout_context={"status": "NONE"})
    product = {"id": complete_prepare_args()["product_id"], "name": "Ballon Football Taille 5", "price": 180, "stock": 10}
    with patch.object(main.postgres_db, "get_products_by_ids", AsyncMock(return_value=[product])), \
         patch.object(main, "http_post", AsyncMock(return_value=wire_response(200, context("AWAITING_CONFIRMATION")))) as post:
        await main.prepare_checkout_to_gateway(request, complete_prepare_args(quantity=2, purchase_intent=proposal), text)
    payload = post.await_args.kwargs["json"]
    assert payload["purchaseIntent"] == proposal
    assert payload["sourceMessageId"] == request.message_id and payload["requestId"] == str(request.request_id)
    assert "purchaseEvidence" not in payload
    assert payload["items"][0]["productName"] == "Ballon Football Taille 5"


@pytest.mark.parametrize("proposal", [{"intent": "UNCLEAR", "ambiguous": True}, {"intent": "FOLLOW_UP", "ambiguous": False},
                                       {"intent": "NEW_PURCHASE_INTENT", "ambiguous": True}])
async def test_initial_ambiguous_intent_cannot_prepare(proposal):
    with patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.prepare_checkout_to_gateway(ai_request(checkout_context={"status": "NONE"}),
            complete_prepare_args(purchase_intent=proposal), "peut-être")
    assert result.rejection_code == "CHECKOUT_PURCHASE_INTENT_REQUIRED"
    post.assert_not_awaited()


@pytest.mark.parametrize("response_text,remaining,expected", [
    ('{"classification":"INCOMPLETE"}', 1, "INCOMPLETE"),
    ('{"classification":"UNCERTAIN"}', 1, "UNCERTAIN"),
    ('malformed', 1, "INVALID_RESPONSE"),
    ('{"classification":"CART_COMPLETE"}', 0, "BUDGET_EXHAUSTED"),
])
async def test_cart_review_distinguishes_change_uncertainty_and_infrastructure(response_text, remaining, expected):
    from app.checkout_response_policy import review_cart_completeness
    from test_checkout_response_policy import response
    item = {"product_id": complete_prepare_args()["product_id"], "product_name": "Ballon Football Taille 5", "quantity": 2}
    result = await review_cart_completeness(items=[item], current_text="bhite 2", history=[],
        verified_products=[item], invoke=AsyncMock(return_value=response(response_text)), remaining_calls=remaining)
    assert not result
    assert result.value == expected


async def test_cart_review_receives_other_verified_catalog_lines_to_detect_omissions(dependencies):
    from test_bounded_tool_continuation import PRODUCTS, candidate_args, classification_response, invoke
    dependencies.catalog.return_value = ("Synthetic owned catalog", "Grocery", copy.deepcopy(PRODUCTS))
    arguments = candidate_args()
    arguments["items"] = arguments["items"][:1]
    dependencies.model.side_effect = [model_response([("prepare_checkout", arguments)]), classification_response("INCOMPLETE")]
    result = await invoke("instagram", message="Je veux huile x2, dattes x3, miel x1")
    review = json.loads(dependencies.model.await_args_list[1].kwargs["contents"][0].parts[0].text)
    assert {product["product_id"] for product in review["verified_products"]} == {product["id"] for product in PRODUCTS}
    assert len(review["proposed_items"]) == 1
    dependencies.post.assert_not_awaited()
    assert "CHECKOUT_REVIEW_CHANGED" not in result["agent_reply"]


@pytest.mark.parametrize("entry", ["single", "batch"])
async def test_last_retrieved_product_is_not_an_authorized_or_presented_selection(purchase, entry):
    from test_whatsapp_purchase import PRODUCTS
    purchase.memory.return_value = PRODUCTS[0]["id"]
    result = await purchase.invoke(entry, text="bghite 2", responses=[model_response([
        ("update_basket", {"action": "SELECT_ITEMS", "ambiguous": False, "items": [{"quantity": 2}]})])])
    assert not purchase.state.quote_posts and not purchase.state.order_posts
    assert PRODUCTS[0]["name"] not in result["agent_reply"]


async def test_approval_diagnostics_distinguish_continue_without_logging_customer_text(purchase, caplog):
    import logging
    caplog.set_level(logging.INFO)
    await start(purchase)
    caplog.clear()
    await purchase.invoke(sequence=2, text="PRIVATE_CUSTOMER_SENTINEL", responses=[decision("CONTINUE"),
        model_response([("update_basket", {"action": "SHOW", "ambiguous": False})])])
    rows = [record.getMessage() for record in caplog.records if "stage=WA_PURCHASE_REVIEW " in record.getMessage()]
    assert len(rows) == 1
    assert "decision=CONTINUE" in rows[0] and "state_before=QUOTED" in rows[0] and "state_after=QUOTED" in rows[0]
    assert "PRIVATE_CUSTOMER_SENTINEL" not in rows[0] and "source-2" not in rows[0]
    assert not purchase.state.order_posts


@pytest.mark.parametrize("text", ["ahe", "ok", "نعم"])
async def test_short_agreement_without_a_presented_quote_does_not_authorize(purchase, text):
    await purchase.invoke(text=text, responses=[model_response([("submit_order", {})])])
    assert not purchase.state.order_posts and not purchase.state.reviews


@pytest.mark.parametrize("decision,reason,outcome", [
    ("INCOMPLETE", "CHECKOUT_CART_INCOMPLETE", "BUSINESS_REJECTION"),
    ("UNCERTAIN", "CHECKOUT_CART_UNCERTAIN", "BUSINESS_REJECTION"),
    ("INVALID_RESPONSE", "CHECKOUT_CART_REVIEW_UNAVAILABLE", "TRANSIENT_FAILURE"),
    ("BUDGET_EXHAUSTED", "CHECKOUT_CART_REVIEW_UNAVAILABLE", "TRANSIENT_FAILURE"),
    ("PROVIDER_FAILURE", "CHECKOUT_CART_REVIEW_UNAVAILABLE", "TRANSIENT_FAILURE"),
])
async def test_cart_failures_preserve_specific_reason_without_sending_a_quote(decision, reason, outcome):
    from app.checkout_response_policy import CartReview
    item = {"product_id": complete_prepare_args()["product_id"], "product_name": "Ballon Football Taille 5", "quantity": 2}
    with patch.object(main, "resolve_and_anchor_order_items", AsyncMock(return_value={"outcome": "SUCCESS", "items": [item]})), \
         patch.object(main, "http_post", AsyncMock()) as post:
        result = await main.prepare_checkout_to_gateway(ai_request(), complete_prepare_args(), "bghite 2",
            review_cart=AsyncMock(return_value=CartReview(decision)))
    assert result.rejection_code == reason and result.outcome == outcome
    post.assert_not_awaited()
