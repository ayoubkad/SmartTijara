"""Synthetic Instagram media and persisted-order delivery contracts."""
import json
import copy
from decimal import Decimal
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import httpx
import pytest

from app import main
from app.chat_worker import chat_worker
from app.checkout_context import order_outcome, validated_order_receipt, validated_receipt_amount
from app.instagram_reply import (
    IMAGE_UNAVAILABLE, instagram_image_delivery_content, instagram_order_receipt, instagram_product_image,
)
from test_checkout_context import CHECKOUT, ORDER, PRODUCT, context, receipt, wire_response
from test_instagram_ai import CONVERSATION, REQUEST, SELLER, ai_request, buffered, claim, response


IMAGE_URL = "https://res.cloudinary.com/synthetic/image/upload/catalog.jpg"


@pytest.fixture(autouse=True)
async def seed_database():
    yield


def image_result(**changes):
    result = {"agent_reply": "La photo a été envoyée.", "media_url": IMAGE_URL, "media_type": "image",
              "product_reference": {"product_id": PRODUCT, "product_name": "Produit synthétique"}}
    result.update(changes)
    return result


def delivery_response(outcome="SENT", **changes):
    headers = {"X-SmartTijara-Reply-Outcome": outcome, "X-SmartTijara-Reply-Media-Type": "image"}
    return httpx.Response(200, json={"delivery": {"content": "Produit synthétique : 1350 MAD", "messageType": "image"}},
                          headers=headers, request=httpx.Request("POST", "https://gateway.invalid/send-reply"), **changes)


@pytest.mark.parametrize("value,expected", [(1350, "1350.00"), (1350.5, "1350.50"),
    ("1350.00", "1350.00"), (Decimal("0.00"), "0.00"), ("0.01", "0.01")])
def test_receipt_totals_use_exact_decimal_cents(value, expected):
    assert validated_receipt_amount(value, "MAD") == expected


@pytest.mark.parametrize("value", [None, True, False, {}, [], "NaN", "Infinity", "-0.01", "1.001",
    "9999999999999999999999999", "1e1000000", "x" * 100, float("nan"), float("inf")])
def test_invalid_receipt_amounts_cannot_authorize_confirmation(value):
    assert validated_order_receipt(receipt(totalAmount=value), 201, SELLER, CONVERSATION, detailed=True) is None


@pytest.mark.parametrize("currency", [None, "USD", "mad", "", 123])
def test_instagram_receipt_requires_its_real_currency(currency):
    assert validated_order_receipt(receipt(currency=currency), 201, SELLER, CONVERSATION, detailed=True) is None


@pytest.mark.parametrize("duplicate,http_status", [(False, 201), (True, 200)])
@pytest.mark.parametrize("language,text", [("fr", "bonjour"), ("ar", "سلام"), ("en", "hello")])
def test_confirmed_instagram_receipt_formats_real_number_and_total(duplicate, http_status, language, text):
    verified = validated_order_receipt(receipt(duplicate), http_status, SELLER, CONVERSATION, detailed=True)
    result = order_outcome("SUCCESS", receipt=verified, channel="INSTAGRAM", current_text=text)
    assert result.outcome == "SUCCESS"
    assert "#CMD-000042" in result and "1350.00 MAD" in result
    assert len(result.encode("utf-8")) <= 1000
    assert verified["totalAmount"] == "1350.00"


def test_whatsapp_receipt_keeps_existing_contract_with_darija_wording():
    verified = validated_order_receipt(receipt(), 201, SELLER, CONVERSATION)
    assert set(verified) == {"id", "orderNumber", "sellerId", "conversationId", "status", "duplicate"}
    result = order_outcome("SUCCESS", receipt=verified, current_text="bonjour", channel="WHATSAPP")
    assert result == "تسجلات الطلبية ديالك بنجاح!\nغادي نتواصلو معاك قريباً باش نأكدو التوصيل."


@pytest.mark.asyncio
@pytest.mark.parametrize("duplicate,http_status", [(False, 201), (True, 200)])
async def test_ready_instagram_returns_only_persisted_receipt_without_second_model_call(duplicate, http_status):
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(http_status, receipt(duplicate)))) as post, \
         patch.object(main, "call_gemini_with_retry", AsyncMock()) as model:
        result = await main.chat_with_agent(ai_request(checkout_context=context()))
    assert result["order_receipt"]["id"] == ORDER
    assert "#CMD-000042" in result["agent_reply"] and "1350.00 MAD" in result["agent_reply"]
    assert post.call_args.kwargs["json"]["idempotencyKey"] == "checkout:" + CHECKOUT
    post.assert_awaited_once()
    model.assert_not_awaited()


@pytest.mark.asyncio
async def test_incomplete_instagram_receipt_is_ambiguous_and_never_reposted():
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(201, receipt(totalAmount=None)))) as post:
        result = await main.chat_with_agent(ai_request(checkout_context=context()))
    assert "order_receipt" not in result
    assert "#CMD-" not in result["agent_reply"]
    assert "pas à nouveau" in result["agent_reply"]
    post.assert_awaited_once()


@pytest.mark.parametrize("changes", [
    {"media_type": "video"}, {"media_url": None}, {"media_url": "http://shop.example/image.jpg"},
    {"media_url": "https://user:token@shop.example/image.jpg"}, {"media_url": "https://shop.example:444/image.jpg"},
    {"media_url": "https://shop.example/image.jpg#fragment"}, {"media_url": "x" * 2001},
    {"product_reference": None}, {"product_reference": {"product_id": "forged", "product_name": "Produit"}},
    {"product_reference": {"product_id": PRODUCT, "product_name": ""}}, {"generation_outcome": "DEGRADED"},
])
def test_unselected_or_invalid_images_do_not_reach_gateway_as_media(changes):
    assert instagram_product_image(image_result(**changes)) is None


def test_selected_image_preserves_grounded_catalogue_tuple():
    assert instagram_product_image(image_result()) == {"productId": PRODUCT, "mediaUrl": IMAGE_URL, "mediaType": "image"}


@pytest.mark.asyncio
@pytest.mark.parametrize("changes", [{"product_reference": None}, {"media_type": "video"},
    {"media_url": "http://shop.example/image.jpg"}])
async def test_invalid_media_candidate_sends_only_truthful_fallback(changes):
    post = AsyncMock(side_effect=[response(claim()), delivery_response()])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "chat_with_agent", AsyncMock(return_value=image_result(**changes))), \
         patch.object(main, "remember_presented_product", AsyncMock()) as remember:
        await chat_worker._execute_instagram_turn(buffered(), None)
    payload = post.call_args.kwargs["json"]
    assert not {"productId", "mediaUrl", "mediaType"}.intersection(payload)
    assert payload["agentReply"] in IMAGE_UNAVAILABLE.values()
    remember.assert_not_awaited()


@pytest.mark.asyncio
async def test_catalogue_image_validation_failure_removes_success_claim_and_new_product_hint():
    payload = {"reply_text": "La photo a été envoyée.", "product_id": PRODUCT,
               "media_url": IMAGE_URL, "media_type": "image"}
    model_answer = NS(candidates=[NS(content=NS(role="model", parts=[NS(text=json.dumps(payload), function_call=None)]))])
    catalog = [{"id": PRODUCT, "name": "Produit synthétique", "cover_image_url": IMAGE_URL}]
    with patch.object(main, "get_seller_catalog_context", AsyncMock(return_value=("Catalogue synthétique", "Textile", catalog))), \
         patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)), \
         patch.object(main, "call_gemini_with_retry", AsyncMock(return_value=model_answer)), \
         patch.object(main, "is_safe_public_https_url", return_value=True), \
         patch.object(main, "validate_media_url_against_products", return_value=(None, None)):
        result = await main.chat_with_agent(ai_request(message="Montre-moi une photo du produit", integration_id=buffered().integration_id))
    assert result["agent_reply"] == IMAGE_UNAVAILABLE["fr"]
    assert result["media_url"] is None and result["media_type"] is None
    assert not result.get("product_reference")


@pytest.mark.asyncio
async def test_image_worker_sends_media_once_and_remembers_actual_gateway_descriptor():
    sent = delivery_response()
    post = AsyncMock(side_effect=[response(claim()), sent])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "chat_with_agent", AsyncMock(return_value=image_result())), \
         patch.object(main, "remember_presented_product", AsyncMock()) as remember:
        await chat_worker._execute_instagram_turn(buffered(), None)
    payload = post.call_args.kwargs["json"]
    assert payload["mediaUrl"] == IMAGE_URL and payload["productId"] == PRODUCT and payload["mediaType"] == "image"
    assert payload["agentReply"] in IMAGE_UNAVAILABLE.values()
    assert payload["sourceMessageId"] == "synthetic-mid" and payload["requestId"] == REQUEST
    assert "orderId" not in payload
    assert post.await_count == 2
    remember.assert_awaited_once()
    assert remember.call_args.args[2] == "Produit synthétique : 1350 MAD"


@pytest.mark.asyncio
@pytest.mark.parametrize("failure", [httpx.ReadTimeout("synthetic"), delivery_response("FAILED"),
    httpx.Response(400, json={}, request=httpx.Request("POST", "https://gateway.invalid/send-reply"))])
async def test_image_failure_never_retries_or_remembers_unsent_model_prose(failure):
    post = AsyncMock(side_effect=[response(claim()), failure])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "chat_with_agent", AsyncMock(return_value=image_result())), \
         patch.object(main, "remember_presented_product", AsyncMock()) as remember:
        await chat_worker._execute_instagram_turn(buffered(), None)
    assert post.await_count == 2
    remember.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("mismatch", [None, "sellerId", "conversationId", "sourceMessageId", "requestId",
    "productId", "mediaUrl", "mediaType", "intent", "reason", "outcome", "channel", "missing", "malformed", "legacy"])
async def test_nonattempted_image_requires_complete_gateway_proof_and_never_dispatches_again(mismatch):
    proof = {"outcome": "NOT_ATTEMPTED", "channel": "INSTAGRAM", "sellerId": SELLER,
             "conversationId": CONVERSATION, "sourceMessageId": "synthetic-mid", "requestId": REQUEST,
             "intent": "PRODUCT_IMAGE", "productId": PRODUCT, "mediaUrl": IMAGE_URL, "mediaType": "image",
             "reason": "MEDIA_PRE_SEND_REJECTED"}
    body = {"dispatch": copy.deepcopy(proof)}
    if mismatch == "missing":
        del body["dispatch"]["requestId"]
    elif mismatch == "malformed":
        body = [proof]
    elif mismatch == "legacy":
        body = {}
    elif mismatch:
        body["dispatch"][mismatch] = "different-value"
    incoming = httpx.Response(200, json=body, headers={"X-SmartTijara-Reply-Outcome": "NOT_ATTEMPTED"},
                             request=httpx.Request("POST", "https://gateway.invalid/send-reply"))
    post = AsyncMock(side_effect=[response(claim()), incoming])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "chat_with_agent", AsyncMock(return_value=image_result())) as generate, \
         patch.object(main, "remember_presented_product", AsyncMock()) as remember, \
         patch.object(chat_worker, "_fail_instagram_turn", AsyncMock()) as fail, \
         patch.object(chat_worker, "_trace_instagram") as trace:
        await chat_worker._execute_instagram_turn(buffered(), None)
    outcomes = [call.args[2] for call in trace.call_args_list if call.args[1] == "OUTBOUND_GATEWAY"]
    assert outcomes == ["NOT_ATTEMPTED" if mismatch is None else "UNKNOWN"]
    assert post.await_count == 2
    generate.assert_awaited_once()
    remember.assert_not_awaited()
    fail.assert_not_awaited()


@pytest.mark.parametrize("data,headers", [({}, {}), ({"delivery": {"messageType": "text", "content": "fallback"}},
    {"X-SmartTijara-Reply-Media-Type": "image"}), ({"delivery": {"messageType": "image", "content": ""}},
    {"X-SmartTijara-Reply-Media-Type": "image"})])
def test_incomplete_image_acknowledgement_never_becomes_catalogue_history(data, headers):
    assert instagram_image_delivery_content(httpx.Response(200, json=data, headers=headers)) is None


@pytest.mark.asyncio
async def test_worker_passes_order_id_only_from_an_owned_verified_receipt():
    verified = validated_order_receipt(receipt(), 201, SELLER, CONVERSATION, detailed=True)
    generated = {"agent_reply": "Votre commande #CMD-000042 est enregistrée. Total : 1350.00 MAD", "order_receipt": verified}
    post = AsyncMock(side_effect=[response(claim()), response({})])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "chat_with_agent", AsyncMock(return_value=generated)):
        await chat_worker._execute_instagram_turn(buffered(), None)
    assert post.call_args.kwargs["json"]["orderId"] == ORDER
    assert "CMD-" not in post.call_args.kwargs["json"]["agentReply"]


@pytest.mark.parametrize("changes", [{"sellerId": PRODUCT}, {"conversationId": PRODUCT}, {"totalAmount": None},
    {"status": "CANCELLED"}, {"orderNumber": "CMD-PENDING"}, {"id": "forged"}])
def test_foreign_unpersisted_or_cancelled_receipt_cannot_authorize_order_id(changes):
    assert instagram_order_receipt({"order_receipt": receipt(**changes)}, SELLER, CONVERSATION) is None


@pytest.mark.asyncio
async def test_claim_keeps_image_source_and_metadata_without_inventing_visual_analysis():
    text = {"id": "text-mid", "content": "Bonjour, quel est le prix ?", "createdAt": "2026-10-20T17:00:00Z",
            "sourceKind": "SUPPORTED_TEXT", "sourceSubtype": "TEXT", "attachmentCount": 0}
    image = {"id": "image-mid", "content": "Image", "createdAt": "2026-10-20T17:00:01Z",
             "sourceKind": "SUPPORTED_MEDIA", "sourceSubtype": "IMAGE", "attachmentCount": 1,
             "attachments": [{"id": PRODUCT, "mediaType": "image", "status": "READY"}], "mediaRevision": 1}
    turn = claim(messages=[text, image], sourceMessageId="image-mid")
    post = AsyncMock(side_effect=[response(turn), response({})])
    model = AsyncMock(return_value={"agent_reply": "Un prix vérifiable."})
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "chat_with_agent", model), patch.object(main, "download_media_from_evolution", AsyncMock()) as download:
        await chat_worker._execute_instagram_batch([buffered(message_id="text-mid"), buffered(message_id="image-mid")], None)
    assert post.await_args_list[0].kwargs["json"]["sourceMessageIds"] == ["text-mid", "image-mid"]
    request = model.call_args.args[0]
    assert request.message_id == "image-mid"
    assert [fragment.message_id for fragment in request.message_fragments] == ["text-mid"]
    assert request.instagram_uninterpreted_source_count == 1 and request.image_base64 is None
    download.assert_not_awaited()
