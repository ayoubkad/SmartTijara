"""Synthetic order capability proofs: no live Instagram, orders or private messages."""
import json
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from app.channel_capabilities import (
    IG_ORDER_TOOLS, IG_ORDER_INSTRUCTION, IG_ORDER_REJECTION, OrderToolOutcome,
    filter_tools_for_channel, guard_instagram_order_reply, instagram_order_instruction,
    instagram_order_unavailable_reply, order_tool_allowed, rejected_instagram_order_outcome,
)
from test_instagram_ai import ai_request


@pytest.fixture(autouse=True)
def isolated_semantic_veto():
    """Keep capability proofs isolated; dedicated suites exercise real semantic vetoes."""
    from app import main
    with patch.object(main, "review_cart_completeness", AsyncMock(return_value=True)), \
         patch.object(main, "review_informational_reply", AsyncMock(return_value=True)):
        yield


def model_reply(text):
    return NS(candidates=[NS(content=NS(role="model", parts=[NS(function_call=None,
                                                               text=json.dumps({"reply_text": text}))]))])


def model_tool(name):
    args = ({"items": [{"product_id": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "quantity": 1}],
             "delivery_name": "Synthetic client", "delivery_phone": "212600000001",
             "city": "Synthetic city", "address": "Synthetic address"}
            if name in IG_ORDER_TOOLS else {"query": "synthetic product"})
    return NS(candidates=[NS(content=NS(role="model", parts=[NS(text=None,
            function_call=NS(name=name, args=args))]))])


@pytest.mark.parametrize("name", sorted(IG_ORDER_TOOLS))
def test_instagram_order_tools_are_unavailable_while_whatsapp_keeps_the_same_tools(name):
    assert not order_tool_allowed("INSTAGRAM", name)
    assert order_tool_allowed("WHATSAPP", name)
    assert order_tool_allowed("INSTAGRAM", "search_store")
    assert order_tool_allowed("INSTAGRAM", "amend_order")
    order = NS(function_declarations=[NS(name=name)])
    search = NS(function_declarations=[NS(name="search_store")])
    tools = [search, order]
    assert filter_tools_for_channel("INSTAGRAM", tools) == [search]
    assert filter_tools_for_channel("WHATSAPP", tools) is tools
    assert instagram_order_instruction("INSTAGRAM").startswith(IG_ORDER_INSTRUCTION)
    assert instagram_order_instruction("WHATSAPP") == ""


def test_mixed_declarations_keep_search_without_mutating_the_original_tool():
    tool = NS(function_declarations=[NS(name="search_store"), NS(name="submit_order")])
    result = filter_tools_for_channel("INSTAGRAM", [tool])
    assert [d.name for d in result[0].function_declarations] == ["search_store"]
    assert [d.name for d in tool.function_declarations] == ["search_store", "submit_order"]


@pytest.mark.parametrize("text,language", [("Bonjour, merci", "fr"), ("سلام", "ar"), ("Hello please", "en")])
def test_capability_reply_uses_existing_locale_selector_and_fits_instagram_utf8(text, language):
    reply = instagram_order_unavailable_reply(text)
    assert len(reply.encode("utf-8")) <= 1000
    assert reply == instagram_order_unavailable_reply("", reply_language=language)
    assert "en cours" not in reply and "processing" not in reply


def test_ambiguous_current_input_uses_last_customer_language_not_prior_ai_text():
    history = [{"role": "CUSTOMER", "content": "Bonjour, merci"},
               {"role": "AI", "content": "Hello, synthetic prior reply"}]
    assert instagram_order_unavailable_reply("synthetic ambiguous input", history) == instagram_order_unavailable_reply("bonjour")
    assert instagram_order_unavailable_reply("", custom_prompt="Langue: français") == instagram_order_unavailable_reply("bonjour")


def test_rejection_outcome_is_structured_but_string_compatible_and_never_success():
    outcome = rejected_instagram_order_outcome("bonjour")
    assert isinstance(outcome, str) and isinstance(outcome, OrderToolOutcome)
    assert outcome.outcome == "BUSINESS_REJECTION"
    assert outcome.rejection_code == IG_ORDER_REJECTION
    assert outcome.as_tool_response()["outcome"] == "BUSINESS_REJECTION"
    assert json.loads(json.dumps({"result": outcome}))["result"] == str(outcome)
    assert "en cours" not in outcome


@pytest.mark.parametrize("claim", [
    "Your order has been placed successfully.",
    "The order was created successfully.",
    "Votre commande a été enregistrée avec succès.",
    "Votre commande vient d’être créée.",
    "تم تسجيل طلبك بنجاح.",
    "الطلبية ديالك تسجلات بنجاح.",
    "تسجلات الطلبية بنجاح.",
    "Your order for synthetic item has been placed successfully.",
    "Votre commande du produit synthétique a été enregistrée avec succès.",
    "الطلبية ديالك ديال منتج تجريبي بـ 10 دراهم تسجلات بنجاح.",
])
def test_known_new_order_claims_are_replaced_without_a_recorded_instagram_mutation(claim):
    assert guard_instagram_order_reply("INSTAGRAM", claim, "bonjour") == instagram_order_unavailable_reply("bonjour")
    assert guard_instagram_order_reply("WHATSAPP", claim, "bonjour") == claim
    # An existing order must not grant permission to invent another NEW creation.
    assert guard_instagram_order_reply("INSTAGRAM", claim, "bonjour", active_orders_context="CMD-000001 | CONFIRMED | Synthetic item") != claim


@pytest.mark.parametrize("reply", [
    "Le produit synthétique est disponible au catalogue.",
    "Your order has not been placed.",
    "If your order has been placed, the seller can check its status.",
    "Votre commande n’a pas été enregistrée.",
    "Si votre commande est enregistrée, le vendeur peut vérifier son statut.",
    "لم يتم تسجيل طلبك.",
    "إذا تم تسجيل طلبك يمكن للبائع مراجعة الحالة.",
    "Your existing order is confirmed.",
    "Votre commande est déjà enregistrée.",
    "طلبك مسجل من قبل.",
    "Your order for synthetic item has not been placed.",
    "Votre commande du produit synthétique n’a pas été enregistrée.",
    "الطلبية ديال منتج تجريبي ما تسجلات بنجاح.",
    "Your order for synthetic item, if placed successfully, is visible to the seller.",
    "Votre commande du produit synthétique, si enregistrée, est visible au vendeur.",
    "Your order for synthetic item will be placed after seller validation.",
    "Your order for synthetic item could be placed after seller validation.",
    "Votre commande du produit synthétique sera enregistrée après validation du vendeur.",
    "Votre commande du produit synthétique pourrait être enregistrée après validation du vendeur.",
])
def test_catalog_negative_hypothetical_and_existing_order_status_are_not_new_creation_claims(reply):
    assert guard_instagram_order_reply("INSTAGRAM", reply, "bonjour", active_orders_context="CMD-000001 | CONFIRMED | Synthetic item") == reply


@pytest.mark.parametrize("reply", [
    "Your order for synthetic item was previously placed successfully.",
    "Votre commande du produit synthétique a déjà été enregistrée.",
    "الطلبية ديال منتج تجريبي من قبل تسجلات بنجاح.",
])
def test_explicit_existing_order_report_requires_authoritative_existing_context(reply):
    assert guard_instagram_order_reply("INSTAGRAM", reply, "bonjour",
                                       active_orders_context="CMD-000001 | CONFIRMED | Synthetic item") == reply
    assert guard_instagram_order_reply("INSTAGRAM", reply, "bonjour") == instagram_order_unavailable_reply("bonjour")


@pytest.mark.asyncio
@pytest.mark.parametrize("name", sorted(IG_ORDER_TOOLS))
async def test_forged_instagram_order_function_call_never_reaches_http_or_a_final_confirmation(name):
    from app import main
    calls = AsyncMock(return_value=model_tool(name))
    with patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=("Synthetic catalog", "synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)), \
         patch.object(main, "call_gemini_with_retry", calls), \
         patch.object(main, "http_post", AsyncMock()) as http, \
         patch.object(main, "submit_order_to_gateway", AsyncMock()) as submit, \
         patch.object(main, "amend_order_to_gateway", AsyncMock()) as amend:
        result = await main.chat_with_agent(ai_request(message="Bonjour, question synthétique"))
    assert "Aucune nouvelle commande" in result["agent_reply"]
    assert "récapitulatif" in result["agent_reply"]
    assert calls.await_count == 1
    http.assert_not_awaited(); submit.assert_not_awaited(); amend.assert_not_awaited()
    config = calls.call_args.kwargs["config"]
    assert IG_ORDER_INSTRUCTION in config.system_instruction
    assert all(d.name not in IG_ORDER_TOOLS for t in config.tools for d in (t.function_declarations or []))


@pytest.mark.asyncio
@pytest.mark.parametrize("code_field", ["errorCode", "code"])
async def test_explicit_instagram_409_rejection_code_is_not_processing_or_success(code_field):
    from app import main
    response = MagicMock(status_code=409, content=b"synthetic-json")
    response.json.return_value = {code_field: IG_ORDER_REJECTION}
    with patch.object(main, "http_post", AsyncMock(return_value=response)) as http:
        outcome = await main.submit_order_to_gateway(
            seller_id="a75fb482-5acc-4c21-9086-e093666814d1", conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="synthetic-participant", message_id="synthetic-source", delivery_name="Synthetic client",
            delivery_phone="212600000001", city="Synthetic city", address="Synthetic address",
            items=[{"product_id": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "product_name": "Synthetic item", "quantity": 1}],
        )
    assert isinstance(outcome, OrderToolOutcome) and outcome.outcome == "BUSINESS_REJECTION"
    assert outcome.rejection_code == IG_ORDER_REJECTION
    assert "قيد المعالجة" not in outcome
    http.assert_awaited_once()


@pytest.mark.asyncio
async def test_typed_rejection_never_requests_a_second_model_confirmation():
    from app import main
    from test_checkout_context import context
    rejection = rejected_instagram_order_outcome("bonjour")
    with patch.object(main, "call_gemini_with_retry", AsyncMock()) as calls, \
         patch.object(main, "submit_order_to_gateway", AsyncMock(return_value=rejection)) as submit, \
         patch.object(main, "http_post", AsyncMock()) as http:
        result = await main.chat_with_agent(ai_request(message="Bonjour", checkout_context=context()))
    assert result["agent_reply"] == str(rejection)
    assert result["generation_outcome"] == "SUCCESS"
    calls.assert_not_awaited(); submit.assert_awaited_once(); http.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("small_catalog", [True, False])
async def test_instagram_existing_order_amendment_is_retained_with_creation_unavailable(small_catalog):
    from app import main
    calls = AsyncMock(side_effect=[model_tool("amend_order"), model_reply("Votre commande existante a été mise à jour.")])
    catalog = "Synthetic catalog" if small_catalog else None
    active = "CMD-000001 | CONFIRMED | Synthetic item"
    with patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=(catalog, "synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=active)), \
         patch.object(main, "guard_tool", return_value=None), \
         patch.object(main, "call_gemini_with_retry", calls), \
         patch.object(main, "amend_order_to_gateway", AsyncMock(return_value='{"amended": true}')) as amend, \
         patch.object(main, "submit_order_to_gateway", AsyncMock()) as submit:
        result = await main.chat_with_agent(ai_request(message="Bonjour, veuillez modifier la livraison de ma commande existante."))
    assert result["agent_reply"] == "Votre commande existante a été mise à jour."
    assert result["generation_outcome"] == "SUCCESS" and calls.await_count == 2
    amend.assert_awaited_once()
    submit.assert_not_awaited()
    declarations = {d.name for t in calls.call_args_list[0].kwargs["config"].tools for d in (t.function_declarations or [])}
    assert declarations == ({"amend_order", "prepare_checkout"} if small_catalog else {"search_store", "amend_order", "prepare_checkout"})
    assert not (declarations & IG_ORDER_TOOLS)


@pytest.mark.asyncio
async def test_opaque_409_is_not_falsely_classified_as_the_explicit_instagram_code():
    from app import main
    response = MagicMock(status_code=409, content=b"")
    response.json.side_effect = ValueError("synthetic empty response")
    with patch.object(main, "http_post", AsyncMock(return_value=response)):
        outcome = await main.submit_order_to_gateway(
            seller_id="a75fb482-5acc-4c21-9086-e093666814d1", conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="synthetic-participant", message_id="synthetic-source", delivery_name="Synthetic client",
            delivery_phone="212600000001", city="Synthetic city", address="Synthetic address",
            items=[{"product_id": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "product_name": "Synthetic item", "quantity": 1}],
        )
    assert isinstance(outcome, OrderToolOutcome) and outcome.outcome == "AMBIGUOUS"
    assert outcome.rejection_code is None


@pytest.mark.asyncio
@pytest.mark.parametrize("tool", [None, "search_store", "amend_order"])
async def test_model_creation_claim_is_guarded_after_no_tool_catalog_search_or_existing_amendment(tool):
    from app import main
    claim = "Votre commande a été enregistrée avec succès."
    calls = AsyncMock(side_effect=[model_tool(tool), model_reply(claim)] if tool else [model_reply(claim)])
    with patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=(None, "synthetic", []))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value="CMD-000001 | CONFIRMED | Synthetic item" if tool == "amend_order" else None)), \
         patch.object(main, "has_product_intent", return_value=False), \
         patch.object(main, "guard_tool", return_value=None), \
         patch.object(main, "call_gemini_with_retry", calls), \
         patch.object(main.vector_db, "search_store_products", AsyncMock(return_value=[])), \
         patch.object(main, "amend_order_to_gateway", AsyncMock(return_value='{"amended": true}')) as amend, \
         patch.object(main, "http_post", AsyncMock()) as http:
        result = await main.chat_with_agent(ai_request(message="Bonjour, question synthétique"))
    assert result["agent_reply"] == instagram_order_unavailable_reply("Bonjour, question synthétique")
    assert result["generation_outcome"] == "SUCCESS"
    assert calls.await_count == (2 if tool else 1)
    if tool == "amend_order":
        amend.assert_awaited_once()
    else:
        amend.assert_not_awaited()
    http.assert_not_awaited()


@pytest.mark.asyncio
async def test_whatsapp_successful_gateway_receipt_behavior_is_unchanged():
    from app import main
    response = MagicMock(status_code=201, content=b"synthetic-json")
    response.json.return_value = {"id": "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", "orderNumber": "CMD-000001", "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1", "conversationId": "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df", "status": "CONFIRMED", "duplicate": False}
    with patch.object(main, "http_post", AsyncMock(return_value=response)):
        reply = await main.submit_order_to_gateway(
            seller_id="a75fb482-5acc-4c21-9086-e093666814d1", conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="212600000001", message_id="synthetic-source", delivery_name="Synthetic client",
            delivery_phone="212600000001", city="Synthetic city", address="Synthetic address",
            items=[{"product_id": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "product_name": "Synthetic item", "quantity": 1}],
        )
    assert isinstance(reply, OrderToolOutcome) and reply.outcome == "SUCCESS"
    assert reply == "تسجلات الطلبية ديالك بنجاح!\nغادي نتواصلو معاك قريباً باش نأكدو التوصيل."
