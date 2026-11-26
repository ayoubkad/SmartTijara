import copy
from contextlib import ExitStack
import json
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from whatsapp_test_support import approved_purchase_transport


SELLER = "c4865f58-17cb-4fb8-a236-8eee3374adef"
CONVERSATION = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
REQUEST = "670ba47e-7137-4552-9d63-b515b972991d"
CHECKOUT = "7f078e60-50e3-42d4-98c9-122ca4c4c7e3"
ORDER = "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10"
PHONE = "212600000123"
PARTICIPANT = "123456789012345678901234567890"
PRODUCTS = [
    dict(id="dfc1efb4-28b9-42b0-804d-9971f96ec441", name="Huile d'Olive Extra Vierge 1L", price=95, stock=20),
    dict(id="eaea54b4-3467-4c4f-bd0f-6a816b4ca5e0", name="Dattes Medjool 1kg", price=130, stock=20),
    dict(id="61a8cc42-b8c7-456f-8619-80784a207219", name="Miel Pur de Thym 500g", price=140, stock=20),
]
APPROVAL = dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False)
SUMMARY = "Récapitulatif canonique : huile × 2, dattes × 3, miel × 1. Total : 720 MAD. Confirmez-vous ?"


@pytest.fixture(autouse=True)
async def seed_database():
    yield


def model_response(calls=None, text="Les informations demandées sont disponibles.", **fields):
    parts = [main.types.Part(function_call=main.types.FunctionCall(name=name, args=arguments))
             for name, arguments in calls] if calls else [
        main.types.Part(text=json.dumps(dict(reply_text=text, **fields), ensure_ascii=False))]
    return SimpleNamespace(candidates=[SimpleNamespace(content=main.types.Content(role="model", parts=parts))])


def classification_response(classification):
    content = main.types.Content(role="model", parts=[
        main.types.Part(text=json.dumps({"classification": classification}))])
    return SimpleNamespace(candidates=[SimpleNamespace(content=content)])


def mutation_supported_response():
    content = main.types.Content(role="model", parts=[
        main.types.Part(text=json.dumps({"decisions": ["CONTINUE"]}))])
    return SimpleNamespace(candidates=[SimpleNamespace(content=content)])


def candidate_args(**changes):
    result = dict(delivery_name="Synthetic recipient", delivery_phone=PHONE,
                  city="Synthetic city", address="Synthetic address",
                  items=[dict(product_id=product["id"], product_name=product["name"], quantity=quantity)
                         for product, quantity in zip(PRODUCTS, [2, 3, 1])])
    result.update(changes)
    return result


def canonical_context():
    return dict(status="AWAITING_CONFIRMATION", checkoutId=CHECKOUT, summaryRequestId=REQUEST,
                summary=SUMMARY, reason="CHECKOUT_CONFIRMATION_REQUIRED", confirmationEligible=False)


def declared_tools(config):
    return {declaration.name for tool in config.tools or [] for declaration in tool.function_declarations or []}


@pytest.mark.asyncio
async def test_exhausted_native_search_continuations_render_catalog_facts_and_preserve_requested_image(dependencies):
    image = "https://catalog.invalid/synthetic-product.jpg"
    product = dict(PRODUCTS[0], cover_image_url=image)
    dependencies.search.side_effect = None
    dependencies.search.return_value = [product]
    unsafe = "Confirmez maintenant cette commande inventée."
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "huile"})]),
        model_response([("search_store", {"query": "huile photo"})]),
        model_response(text=unsafe, product_id=product["id"], media_url=image, media_type="image"),
    ]
    with patch.object(main, "is_safe_public_https_url", return_value=True):
        result = await invoke("instagram", message="Quel est le prix et la photo de cette huile ?")
    assert dependencies.model.await_count == 3
    assert dependencies.search.await_count == 2
    assert unsafe not in result["agent_reply"]
    assert "95 MAD" in result["agent_reply"] and "sans engagement" in result["agent_reply"]
    assert result["media_url"] == image and result["media_type"] == "image"
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_multi_product_factual_fallback_does_not_reuse_discarded_single_product_selection(dependencies):
    image = "https://catalog.invalid/synthetic-product.jpg"
    products = [dict(PRODUCTS[0], cover_image_url=image), dict(PRODUCTS[1])]
    dependencies.search.side_effect = None
    dependencies.search.return_value = products
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "catalogue"})]),
        model_response([("search_store", {"query": "catalogue photos"})]),
        model_response(text="Un seul produit sélectionné.", product_id=products[0]["id"],
                       media_url=image, media_type="image"),
    ]
    with patch.object(main, "is_safe_public_https_url", return_value=True):
        result = await invoke("instagram", message="Quels sont les prix et photos du catalogue ?")
    assert dependencies.model.await_count == 3
    assert dependencies.search.await_count == 2
    assert "95 MAD" in result["agent_reply"] and "130 MAD" in result["agent_reply"]
    assert result["media_url"] is None and result["media_type"] is None
    assert result.get("product_reference") is None
    dependencies.post.assert_not_awaited()


def function_results(contents):
    return [part.function_response for content in contents if not isinstance(content, str)
            for part in content.parts or [] if part.function_response is not None]


@pytest.fixture
def dependencies():
    async def lookup(identifiers, seller, *, strict=False):
        assert seller == SELLER and strict is True
        return [copy.deepcopy(product) for product in PRODUCTS if product["id"] in identifiers]

    async def search(**arguments):
        assert arguments["seller_id"] == SELLER and arguments["limit"] == 6
        query = arguments["query"].lower()
        return [copy.deepcopy(product) for product in PRODUCTS
                if any(word in query for word in product["name"].lower().split())]

    async def post(url, **arguments):
        payload = arguments["json"]
        assert payload["sellerId"] == SELLER and payload["conversationId"] == CONVERSATION
        assert arguments["timeout"] == 10.0
        if url.endswith("/checkout/prepare"):
            return SimpleNamespace(status_code=200, json=lambda **kwargs: canonical_context())
        assert url.endswith("/api/internal/orders")
        receipt = dict(id=ORDER, orderNumber="CMD-000042", status="CONFIRMED", sellerId=SELLER,
                       conversationId=CONVERSATION, duplicate=False, totalAmount="720.00", currency="MAD")
        return SimpleNamespace(status_code=201, json=lambda **kwargs: receipt)

    with ExitStack() as stack:
        def mock(owner, name, **arguments):
            return stack.enter_context(patch.object(owner, name, AsyncMock(**arguments)))

        stack.enter_context(patch.object(main, "get_langfuse", return_value=None))
        stack.enter_context(patch.object(main, "has_product_intent", return_value=False))
        yield SimpleNamespace(
            history=mock(main.redis_store, "get_history", return_value=[]),
            memory=mock(main.redis_store, "get_value", return_value=None),
            save_memory=mock(main.redis_store, "set_value"),
            append=mock(main.redis_store, "append_history"),
            catalog=mock(main, "get_seller_catalog_context", return_value=(None, "Grocery", [])),
            orders=mock(main, "get_active_orders_context", return_value=None),
            lookup=mock(main.postgres_db, "get_products_by_ids", side_effect=lookup),
            pages=mock(main.postgres_db, "get_seller_products", return_value=copy.deepcopy(PRODUCTS)),
            search=mock(main.vector_db, "search_store_products", side_effect=search),
            post=mock(main, "http_post", side_effect=post),
            model=mock(main, "call_gemini_with_retry"),
        )


async def invoke(entry, message="Je souhaite acheter les trois produits avec leurs coordonnées de livraison."):
    if entry == "whatsapp_batch":
        messages = [main.BufferedMessage(type="text", content=message, timestamp=1000,
                    seller_id=SELLER, sender_phone=PHONE, message_id="synthetic-source")]
        return await main.chat_with_agent_batch(messages, SELLER, PHONE, conversation_id=CONVERSATION)
    instagram = entry == "instagram"
    request = main.ChatRequest(seller_id=SELLER, conversation_id=CONVERSATION,
                              channel="INSTAGRAM" if instagram else "WHATSAPP",
                              user_id=PARTICIPANT if instagram else PHONE,
                              request_id=REQUEST, message_id="synthetic-source", history=[], message=message)
    return await main.chat_with_agent(request)


@pytest.mark.asyncio
async def test_instagram_search_continues_to_one_preparation_and_exact_canonical_summary(dependencies):
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile d'Olive"})]),
        model_response([("prepare_checkout", candidate_args())]),
        classification_response("CART_COMPLETE"),
    ]
    result = await invoke("instagram")
    assert result["agent_reply"] == SUMMARY
    assert result["media_url"] is None and result["media_type"] is None
    assert dependencies.model.await_count == 3
    assert "prepare_checkout" in declared_tools(dependencies.model.await_args_list[1].kwargs["config"])
    dependencies.search.assert_awaited_once()
    dependencies.post.assert_awaited_once()
    payload = dependencies.post.await_args.kwargs["json"]
    assert dependencies.post.await_args.args[0].endswith("/checkout/prepare")
    assert payload["requestId"] == REQUEST and payload["sourceMessageId"] == "synthetic-source"
    assert [item["quantity"] for item in payload["items"]] == [2, 3, 1]
    assert [item["productId"] for item in payload["items"]] == [product["id"] for product in PRODUCTS]
    assert sum(product["price"] * item["quantity"] for product, item in zip(PRODUCTS, payload["items"])) == 720


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["whatsapp_single", "whatsapp_batch"])
async def test_whatsapp_search_continues_through_existing_authorized_order_contract(entry, dependencies):
    arguments = candidate_args(confirmation=copy.deepcopy(APPROVAL))
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Dattes Medjool"})]),
        model_response([("submit_order", arguments)]),
        mutation_supported_response(),
    ]
    with approved_purchase_transport(arguments["items"], PRODUCTS, arguments, initial_delivery={}):
        result = await invoke(entry, "Oui, je confirme définitivement les trois produits sans modification.")
    assert result["agent_reply"]
    assert dependencies.model.await_count == 3
    tools = declared_tools(dependencies.model.await_args_list[1].kwargs["config"])
    assert "submit_order" in tools and "prepare_checkout" not in tools
    dependencies.post.assert_awaited_once()
    payload = dependencies.post.await_args.kwargs["json"]
    assert dependencies.post.await_args.args[0].endswith("/api/internal/orders")
    assert "checkoutId" not in payload and "requestId" not in payload
    assert payload["deliveryPhone"] == PHONE
    assert [item["quantity"] for item in payload["items"]] == [2, 3, 1]


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_every_parallel_readonly_search_gets_a_function_response(entry, dependencies):
    script = [
        model_response([("search_store", {"query": "Huile"}), ("search_store", {"query": "Dattes"})]),
        model_response(text="Deux produits distincts sont disponibles."),
    ]
    dependencies.model.side_effect = script + ([classification_response("INFORMATIONAL")] if entry == "instagram" else [])
    result = await invoke(entry, "Comparez les prix de l'huile et des dattes, sans commander.")
    assert result["agent_reply"]
    assert dependencies.search.await_count == 2
    results = function_results(dependencies.model.await_args_list[1].kwargs["contents"])
    assert [item.name for item in results] == ["search_store", "search_store"]
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_duplicate_parallel_queries_preserve_response_ids_without_duplicate_lookup(entry, dependencies):
    initial = model_response([("search_store", {"query": "Dattes"}), ("search_store", {"query": "Dattes"})])
    initial.candidates[0].content.parts[0].function_call.id = "search-first"
    initial.candidates[0].content.parts[1].function_call.id = "search-second"
    script = [initial, model_response(text="Les dattes coûtent 130 MAD.")]
    dependencies.model.side_effect = script + ([classification_response("INFORMATIONAL")] if entry == "instagram" else [])
    await invoke(entry, "Quel est le prix des dattes ?")
    responses = function_results(dependencies.model.await_args_list[1].kwargs["contents"])
    assert [response.id for response in responses] == ["search-first", "search-second"]
    assert responses[0].response == responses[1].response
    dependencies.search.assert_awaited_once()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_three_parallel_searches_can_prepare_all_articles_without_extra_customer_message(dependencies):
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile"}), ("search_store", {"query": "Dattes"}),
                        ("search_store", {"query": "Miel"})]),
        model_response([("prepare_checkout", candidate_args())]),
        classification_response("CART_COMPLETE"),
    ]
    result = await invoke("instagram")
    assert result["agent_reply"] == SUMMARY
    assert dependencies.search.await_count == 3
    assert dependencies.model.await_count == 3
    responses = function_results(dependencies.model.await_args_list[1].kwargs["contents"])
    assert len(responses) == 3
    dependencies.post.assert_awaited_once()
    assert [item["quantity"] for item in dependencies.post.await_args.kwargs["json"]["items"]] == [2, 3, 1]


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_mixed_search_and_mutation_group_is_rejected_before_any_tool_execution(entry, dependencies):
    mutation = "prepare_checkout" if entry == "instagram" else "submit_order"
    arguments = candidate_args() if entry == "instagram" else candidate_args(confirmation=copy.deepcopy(APPROVAL))
    dependencies.model.side_effect = [model_response([
        ("search_store", {"query": "Huile"}), (mutation, arguments),
    ])]
    result = await invoke(entry)
    assert result["agent_reply"] != SUMMARY
    assert dependencies.model.await_count == 1
    dependencies.search.assert_not_awaited()
    dependencies.lookup.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_multiple_preparations_are_rejected_before_lookup_or_post(dependencies):
    dependencies.model.side_effect = [model_response([
        ("prepare_checkout", candidate_args()), ("prepare_checkout", candidate_args()),
    ])]
    result = await invoke("instagram")
    assert result["agent_reply"] != SUMMARY
    dependencies.search.assert_not_awaited()
    dependencies.lookup.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_unrecognized_tool_is_rejected_before_transport(entry, dependencies):
    dependencies.model.side_effect = [model_response([("invented_order_tool", candidate_args())])]
    result = await invoke(entry)
    assert result["agent_reply"]
    dependencies.search.assert_not_awaited()
    dependencies.post.assert_not_awaited()
    assert dependencies.model.await_count == 1


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["whatsapp_single", "whatsapp_batch"])
async def test_order_alias_group_cannot_append_duplicate_lines_to_approved_purchase(entry, dependencies):
    first = candidate_args(confirmation=copy.deepcopy(APPROVAL))
    second = candidate_args(items=[dict(product_id=PRODUCTS[2]["id"], product_name=PRODUCTS[2]["name"], quantity=2)],
                            confirmation=copy.deepcopy(APPROVAL))
    dependencies.model.side_effect = [model_response([
        ("submit_order", first), ("submit_order_items", second),
    ]), classification_response("CART_COMPLETE")]
    with approved_purchase_transport(first["items"], PRODUCTS, first, initial_delivery={}):
        result = await invoke(entry, "Oui, je confirme définitivement ce panier sans modification.")
    assert result["agent_reply"]
    dependencies.post.assert_not_awaited()
    assert dependencies.model.await_count == 1


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_repeated_identical_search_is_not_executed_twice(entry, dependencies):
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Dattes"})]),
        model_response([("search_store", {"query": "Dattes"})]),
        model_response(text="Les dattes coûtent 130 MAD, à titre informatif."),
    ]
    result = await invoke(entry, "Quel est le prix des dattes, sans achat ?")
    assert result["agent_reply"]
    dependencies.search.assert_awaited_once()
    assert dependencies.model.await_count <= 3
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_continuation_never_exceeds_three_logical_invocations(entry, dependencies):
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile"})]),
        model_response([("search_store", {"query": "Dattes"})]),
        model_response([("search_store", {"query": "Miel"})]),
        AssertionError("An unbounded fourth model invocation is forbidden"),
    ]
    result = await invoke(entry, "Comparez les trois produits sans achat.")
    assert result["agent_reply"]
    assert dependencies.model.await_count == 3
    assert dependencies.search.await_count <= 3
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_unauthorized_instagram_submit_in_continuation_stays_blocked_before_http(dependencies):
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile"})]),
        model_response([("submit_order", candidate_args(confirmation=copy.deepcopy(APPROVAL)))]),
    ]
    result = await invoke("instagram")
    assert result["agent_reply"] != SUMMARY
    assert dependencies.model.await_count == 2
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["whatsapp_single", "whatsapp_batch"])
async def test_unclear_whatsapp_confirmation_after_search_never_posts_order(entry, dependencies):
    decision = dict(intent="UNCLEAR", explicit_approval=False, requested_changes=False, ambiguous=True)
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Miel"})]),
        model_response([("submit_order", candidate_args(confirmation=decision))]),
    ]
    result = await invoke(entry, "Oui, mais je ne sais pas encore si je prends ce panier.")
    assert result["agent_reply"]
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_incomplete_search_cannot_create_partial_instagram_checkout(dependencies):
    dependencies.lookup.return_value = [copy.deepcopy(PRODUCTS[0]), copy.deepcopy(PRODUCTS[1])]
    dependencies.lookup.side_effect = None
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile"})]),
        model_response([("prepare_checkout", candidate_args())]),
    ]
    result = await invoke("instagram")
    assert result["agent_reply"] != SUMMARY
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_gateway_business_rejection_cannot_be_rewritten_as_checkout_success(dependencies):
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile"})]),
        model_response([("prepare_checkout", candidate_args())]),
        classification_response("CART_COMPLETE"),
    ]
    dependencies.post.side_effect = None
    dependencies.post.return_value = SimpleNamespace(status_code=409, json=lambda **kwargs: {"code": "OUT_OF_STOCK"})
    result = await invoke("instagram")
    assert result["agent_reply"] != SUMMARY
    assert dependencies.model.await_count == 3
    dependencies.post.assert_awaited_once()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_informational_basket_estimate_does_not_force_checkout(entry, dependencies):
    estimate = "Estimation informative : 2 × 95 + 3 × 130 + 140 = 720 MAD, sans commande."
    script = [
        model_response([("search_store", {"query": "Huile Dattes Miel"})]),
        model_response(text=estimate),
    ]
    dependencies.model.side_effect = script + ([classification_response("INFORMATIONAL")] if entry == "instagram" else [])
    result = await invoke(entry, "Combien coûterait ce panier ? Je souhaite seulement une estimation.")
    assert result["agent_reply"] == estimate
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("untrusted_reply", [
    "Récapitulatif : trois produits, 720 MAD. Confirmez-vous cette commande ?",
    "ملخص الطلب 720 درهم. واش نأكد ليك هاد الطلب؟",
    "Had talaba 720dh, wach kat2akedha daba?",
    "Your basket totals 720 MAD. Confirm this order now?",
    "Talaba 720 MAD, confirme ahe bach nsajelha.",
    "Commande enregistrée, votre achat est confirmé.",
])
async def test_unprepared_instagram_recap_or_creation_claim_is_vetoed_without_order(untrusted_reply, dependencies):
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile"})]),
        model_response(text=untrusted_reply),
        classification_response("REQUIRES_CANONICAL_CHECKOUT"),
    ]
    result = await invoke("instagram")
    assert result["agent_reply"] != untrusted_reply
    assert 2 <= dependencies.model.await_count <= 3
    assert result["media_url"] is None and result["media_type"] is None
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("decision", ["UNCERTAIN", "FORGED_AUTHORIZATION"])
async def test_uncertain_or_unrecognized_reply_classification_fails_closed(decision, dependencies):
    untrusted_reply = "Confirmez cette commande de 720 MAD."
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile"})]),
        model_response(text=untrusted_reply),
        classification_response(decision),
    ]
    result = await invoke("instagram")
    assert result["agent_reply"] != untrusted_reply
    assert dependencies.model.await_count == 3
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
async def test_missing_delivery_field_after_search_collects_without_preparation_http(dependencies):
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile"})]),
        model_response([("prepare_checkout", candidate_args(address=None))]),
    ]
    result = await invoke("instagram")
    assert result["agent_reply"] != SUMMARY
    dependencies.post.assert_not_awaited()
    dependencies.lookup.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
@pytest.mark.parametrize("classification", ["INCOMPLETE", "UNCERTAIN"])
async def test_semantic_veto_or_missing_sourcebound_consent_prevents_silently_omitted_lines(entry, classification, dependencies):
    arguments = candidate_args(items=[dict(product_id=PRODUCTS[0]["id"], product_name=PRODUCTS[0]["name"], quantity=2)])
    tool = "prepare_checkout" if entry == "instagram" else "submit_order"
    if entry != "instagram":
        arguments["confirmation"] = copy.deepcopy(APPROVAL)
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile Dattes Miel"})]),
        model_response([(tool, arguments)]),
        classification_response(classification),
    ]
    result = await invoke(entry, "Je confirme 2 huiles, 3 dattes et 1 miel, sans autre modification.")
    assert result["agent_reply"] != SUMMARY
    assert dependencies.model.await_count == (3 if entry == "instagram" else 2)
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["instagram", "whatsapp_single", "whatsapp_batch"])
async def test_cart_veto_respects_latest_quantity_correction_before_business_http(entry, dependencies):
    items = [dict(product_id=product["id"], product_name=product["name"], quantity=quantity)
             for product, quantity in zip(PRODUCTS, [2, 1, 1])]
    arguments = candidate_args(items=items)
    tool = "prepare_checkout" if entry == "instagram" else "submit_order"
    if entry != "instagram":
        arguments["confirmation"] = copy.deepcopy(APPROVAL)
    dependencies.model.side_effect = [
        model_response([("search_store", {"query": "Huile Dattes Miel"})]),
        model_response([(tool, arguments)]),
        classification_response("INCOMPLETE"),
    ]
    result = await invoke(entry, "2 huiles, 1 datte et 1 miel ; correction : 3 dattes finalement. Je confirme ce dernier panier.")
    assert result["agent_reply"] != SUMMARY
    dependencies.post.assert_not_awaited()
    assert dependencies.model.await_count == (3 if entry == "instagram" else 2)
