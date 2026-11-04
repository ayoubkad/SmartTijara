"""Instagram selection is safe intake before delivery and canonical checkout.

Gemini/provider transports are synthetic; candidate resolution, semantic cart
review, orchestration and PendingBasket CAS run through their real code paths.
"""
import copy

import pytest

from app import main
from test_bounded_tool_continuation import (
    CONVERSATION, PHONE, SELLER, classification_response, dependencies, model_response,
)
from test_stock_basket_recovery import basket_state, invoke, recovery, request


FOOTBALL = dict(id="dfc1efb4-28b9-42b0-804d-9971f96ec441",
                name="Ballon Football Taille 5", price=180, stock=20)
HISTORY = [dict(role="CUSTOMER", content="wax ttbi3o korate"),
           dict(role="AI", content='آه، كنبيعو الكرات. عندنا "Ballon Football Taille 5" بـ 180 درهم.')]
SELECTION = dict(items=[dict(product_id=FOOTBALL["id"], product_name=FOOTBALL["name"], quantity=2)],
                 purchase_intent=dict(intent="NEW_PURCHASE_INTENT", ambiguous=False))
DELIVERY = dict(delivery_name="Synthetic recipient", delivery_phone=PHONE,
                city="Synthetic city", address="Synthetic address")


@pytest.fixture(autouse=True)
async def seed_database():
    yield


@pytest.fixture
def intake(recovery):
    recovery.products[:] = [copy.deepcopy(FOOTBALL)]
    recovery.pages.return_value = copy.deepcopy(recovery.products)
    recovery.catalog.return_value = (
        "ID: dfc1efb4-28b9-42b0-804d-9971f96ec441 | Ballon Football Taille 5 | 180 MAD | Stock: 20",
        "Sports", copy.deepcopy(recovery.products))
    return recovery


def generation_script(intake, arguments):
    intake.model.side_effect = [model_response([("prepare_checkout", copy.deepcopy(arguments))]),
                                classification_response("CART_COMPLETE")]


def test_instagram_declared_prepare_contract_accepts_selection_without_delivery():
    """Required delivery fields would prevent Gemini from emitting safe intake."""
    declaration = main.prepare_checkout_tool.function_declarations[0]
    missing = set(declaration.parameters.required or ()) - SELECTION.keys()
    assert missing == set(), f"Selection intake cannot satisfy declared fields: {sorted(missing)}"
    order = main.submit_order_tool.function_declarations[0].parameters
    assert {"delivery_name", "delivery_phone", "city", "address", "confirmation"} <= set(order.required)
    assert "confirmation" not in declaration.parameters.properties


@pytest.mark.asyncio
async def test_contextual_quantity_selection_persists_before_delivery_and_never_prepares_gateway(intake):
    generation_script(intake, SELECTION)
    result = await invoke(message="bghite 2", history=HISTORY)
    state = basket_state(intake)
    assert state["status"] == "ACTIVE" and state["delivery"] == {}
    assert [(item["product_id"], item["product_name"], item["quantity"]) for item in state["items"]] == [
        ("dfc1efb4-28b9-42b0-804d-9971f96ec441", "Ballon Football Taille 5", 2)]
    assert state["owner"]["seller_id"] == SELLER and state["owner"]["conversation_id"] == CONVERSATION
    assert state["source_timestamp"] == 9991 and len(state["source_digests"]) == 1
    assert result["agent_reply"] and result.get("order_receipt") is None
    assert result["media_url"] is None and result["media_type"] is None
    intake.post.assert_not_awaited()
    intake.search.assert_not_awaited()
    assert intake.model.await_count == 2  # proposal + existing cart completeness review
    config = intake.model.await_args_list[0].kwargs["config"]
    contents = intake.model.await_args_list[0].kwargs["contents"]
    assert [(content.role, content.parts[0].text) for content in contents[:-1]] == [
        ("user", "wax ttbi3o korate"),
        ("model", 'آه، كنبيعو الكرات. عندنا "Ballon Football Taille 5" بـ 180 درهم.')]
    assert contents[-1].role == "user" and contents[-1].parts[-1].text == "bghite 2"
    intake.history.assert_not_awaited()  # verified ingress history supplies Instagram context
    tools = {declaration.name: declaration for tool in config.tools
             for declaration in tool.function_declarations}
    assert "prepare_checkout" in tools and "submit_order" not in tools and "update_basket" not in tools
    assert not set(tools["prepare_checkout"].parameters.required or ()) - SELECTION.keys()


@pytest.mark.asyncio
@pytest.mark.parametrize("missing,question", [
    ("delivery_name", "La commande n’a pas été enregistrée. Indiquez le nom du destinataire pour la livraison."),
    ("delivery_phone", "La commande n’a pas été enregistrée. Indiquez un numéro de téléphone de livraison valide."),
    ("city", "La commande n’a pas été enregistrée. Dans quelle ville souhaitez-vous être livré ?"),
    ("address", "La commande n’a pas été enregistrée. Indiquez l’adresse de livraison."),
])
async def test_each_missing_delivery_field_is_requested_without_gateway_preparation(missing, question, intake):
    arguments = dict(SELECTION, **DELIVERY)
    arguments.pop(missing)
    generation_script(intake, arguments)
    result = await invoke(message="Je prends deux ballons avec les coordonnées de livraison fournies.", history=HISTORY)
    assert result["agent_reply"] == question
    state = basket_state(intake)
    assert state["status"] == "ACTIVE" and state["items"][0]["quantity"] == 2
    assert missing not in state["delivery"]
    assert set(state["delivery"]) == set(DELIVERY) - {missing}
    intake.post.assert_not_awaited()
    assert result.get("order_receipt") is None and result["media_url"] is None


@pytest.mark.asyncio
async def test_delivery_continuation_prepares_preserved_quantity_once_and_waits_for_approval(intake):
    generation_script(intake, SELECTION)
    await invoke(message="bghite 2", history=HISTORY)
    generation_script(intake, dict(DELIVERY, purchase_intent=copy.deepcopy(SELECTION["purchase_intent"])))
    result = await invoke(sequence=2, message="Synthetic recipient, 0600000123, Synthetic city, Synthetic address",
                          history=HISTORY + [dict(role="CUSTOMER", content="bghite 2")])
    intake.post.assert_awaited_once()
    call = intake.post.await_args
    assert call.args[0].endswith("/checkout/prepare")
    payload = call.kwargs["json"]
    assert payload["sellerId"] == SELLER and payload["conversationId"] == CONVERSATION
    assert payload["sourceMessageId"] == "synthetic-source-2"
    assert payload["requestId"] == "00000000-0000-0000-0000-000000000002"
    assert payload["purchaseIntent"] == {"intent": "NEW_PURCHASE_INTENT", "ambiguous": False}
    assert payload["items"] == [dict(productId="dfc1efb4-28b9-42b0-804d-9971f96ec441",
                                     productName="Ballon Football Taille 5", quantity=2)]
    assert payload["deliveryPhone"] == PHONE
    assert result["agent_reply"] == "Récapitulatif canonique : total 360 MAD. Confirmez-vous ?"
    assert result.get("order_receipt") is None and result["media_url"] is None
    assert basket_state(intake)["status"] == "PREPARED"
    assert basket_state(intake)["items"][0]["quantity"] == 2
    assert intake.model.await_count == 4


@pytest.mark.asyncio
@pytest.mark.parametrize("intent,ambiguous", [("FOLLOW_UP", False), ("UNCLEAR", True),
                                             ("NEW_PURCHASE_INTENT", True)])
async def test_incomplete_intake_does_not_persist_unproven_purchase_semantics(intent, ambiguous, intake):
    generation_script(intake, dict(SELECTION, purchase_intent=dict(intent=intent, ambiguous=ambiguous)))
    result = await invoke(message="bghite 2", history=HISTORY)
    assert result["agent_reply"] and result.get("order_receipt") is None
    assert basket_state(intake)["items"] == []
    intake.post.assert_not_awaited()
    assert intake.model.await_count == 1


@pytest.mark.asyncio
async def test_duplicate_quantity_source_does_not_mutate_selection_or_prepare_checkout(intake):
    generation_script(intake, SELECTION)
    await invoke(message="bghite 2", history=HISTORY)
    before = copy.deepcopy(basket_state(intake))
    generation_script(intake, dict(SELECTION, items=[dict(product_id=FOOTBALL["id"], quantity=9)]))
    await invoke(message="bghite 2", history=HISTORY)
    assert basket_state(intake) == before
    intake.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_incomplete_selection_without_source_identity_cannot_persist_or_prepare(intake):
    generation_script(intake, SELECTION)
    req = request(message="bghite 2", history=HISTORY).model_copy(update={
        "message_id": None, "message_fragments": [], "source_timestamp": None})
    result = await main.chat_with_agent(req)
    assert result["agent_reply"] and result.get("order_receipt") is None
    assert intake.client.values == {}
    intake.post.assert_not_awaited()
