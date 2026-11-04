"""A catalog cover is media data, never customer consent to send an image."""
import json
from contextlib import ExitStack
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import httpx
import pytest

from app import main
from app.chat_worker import chat_worker
from test_instagram_ai import ai_request, buffered, claim, response


PRODUCT = "cf20d6fc-a2c6-421c-9065-27c978399178"
IMAGE = "https://res.cloudinary.com/synthetic/image/upload/football.jpg"
NAME = "Ballon Football Taille 5"
INTAKE = "واخا، جوج ديال Ballon Football Taille 5. عطيني معلومات التوصيل."
CATALOG = [{"id": PRODUCT, "name": NAME, "price": 180, "stock": 10, "cover_image_url": IMAGE}]
HISTORY = [
    {"role": "CUSTOMER", "content": "wax ttbi3o korate"},
    {"role": "AI", "content": 'آه، عندنا "Ballon Football Taille 5" بـ 180 درهم.'},
]


def model_text(payload):
    return NS(candidates=[NS(content=main.types.Content(role="model", parts=[
        main.types.Part(text=json.dumps(payload, ensure_ascii=False))]))])


def model_search():
    return NS(candidates=[NS(content=main.types.Content(role="model", parts=[
        main.types.Part(function_call=main.types.FunctionCall(name="search_store", args={"query": NAME}))]))])


@pytest.fixture
def dependencies():
    with ExitStack() as stack:
        model = stack.enter_context(patch.object(main, "call_gemini_with_retry", AsyncMock()))
        stack.enter_context(patch.object(main, "get_seller_catalog_context",
            AsyncMock(return_value=(None, "Sports", []))))
        stack.enter_context(patch.object(main, "get_active_orders_context", AsyncMock(return_value=None)))
        stack.enter_context(patch.object(main, "presented_product_context", AsyncMock(return_value="")))
        stack.enter_context(patch.object(main, "is_safe_public_https_url", return_value=True))
        search = stack.enter_context(patch.object(main.vector_db, "search_store_products",
            AsyncMock(return_value=CATALOG)))
        gateway = stack.enter_context(patch.object(main, "http_post", AsyncMock()))
        yield NS(model=model, search=search, gateway=gateway)


def answer(*, media=True, url=IMAGE):
    return model_text({"reply_text": INTAKE, "product_id": PRODUCT,
        "media_url": url if media else None, "media_type": "image" if media else None})


def replay(dependencies, *, media=True, url=IMAGE):
    dependencies.model.side_effect = [model_search(), answer(media=media, url=url),
        model_text({"classification": "INFORMATIONAL"})]


@pytest.mark.asyncio
@pytest.mark.parametrize("message", ["bghite 2", "wax ttbi3o korate", "sans photo, j'en veux deux",
    "don't send an image, I want two", "don't send photos, I want two", "I don't want a photo",
    "bla tswira bghite 2", "product without photo",
    "ne m'envoie pas de photo, je veux deux produits", "بلا صورة بغيت جوج",
    "je ne veux pas voir la photo", "ما بغيتش صورة بغيت جوج",
    "I want two footballs without an image.", "send a photo of the ball; no image please.",
    "ma bghitch tswira, bghite 2", "Je veux deux ballons; la photo est mauvaise.",
    "I want two balls; your photo isn't necessary."])
async def test_model_catalog_cover_without_current_media_intent_stays_text_only(dependencies, message):
    replay(dependencies)
    result = await main.chat_with_agent(ai_request(message=message, history=HISTORY))
    assert result["media_url"] is None and result["media_type"] is None
    assert result["agent_reply"] == INTAKE
    assert result["product_reference"] == {"product_id": PRODUCT, "product_name": NAME}
    assert dependencies.model.await_count == 3
    dependencies.search.assert_awaited_once()
    dependencies.gateway.assert_not_awaited()


@pytest.mark.asyncio
async def test_catalog_cover_is_not_implicitly_attached_after_search(dependencies):
    replay(dependencies, media=False)
    result = await main.chat_with_agent(ai_request(message="bghite 2", history=HISTORY))
    assert result["media_url"] is None and result["media_type"] is None
    assert result["agent_reply"] == INTAKE
    assert dependencies.model.await_count == 3
    dependencies.gateway.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("message", ["wrini tswira dial had lproduit", "montre-moi une photo du produit",
    "send me a picture of this product", "وريني صورة ديال هاد المنتج", "bghit nchofha",
    "Kain shi taswira baghit nashufu kadayir", "Quel est le prix et la photo de cette huile ?",
    "Je veux une photo du produit", "can I have a picture of it?", "photos?", "bghit tswira dial had lproduit",
    "ma bghitch nchri daba, wrini tswira dial had produit",
    "I don't need delivery yet; send a photo of the ball.", "هل يمكنك إرسال صورة لهذا المنتج؟",
    "send a photo; ma bghitch nchri daba", "no image please; actually send a photo of the ball"])
async def test_explicit_image_request_keeps_verified_catalog_cover(dependencies, message):
    replay(dependencies)
    result = await main.chat_with_agent(ai_request(message=message, history=HISTORY))
    assert result["media_url"] == IMAGE and result["media_type"] == "image"
    assert result["product_reference"] == {"product_id": PRODUCT, "product_name": NAME}
    assert dependencies.model.await_count == 3
    dependencies.gateway.assert_not_awaited()


@pytest.mark.asyncio
async def test_requested_image_still_requires_current_catalog_url(dependencies):
    replay(dependencies, url="https://res.cloudinary.com/synthetic/foreign.jpg")
    result = await main.chat_with_agent(ai_request(message="wrini tswira dial had lproduit", history=HISTORY))
    assert result["media_url"] is None and result["media_type"] is None
    assert result["agent_reply"] != INTAKE
    assert not result.get("product_reference")
    assert dependencies.model.await_count == 2
    dependencies.gateway.assert_not_awaited()


@pytest.mark.asyncio
async def test_quantity_followup_final_envelope_sends_one_text_and_no_media_to_gateway(dependencies):
    replay(dependencies)
    source = {"id": "synthetic-mid", "content": "bghite 2", "createdAt": "2026-10-05T00:00:00Z"}
    sent = httpx.Response(200, json={}, headers={"X-SmartTijara-Reply-Outcome": "SENT"},
        request=httpx.Request("POST", "https://gateway.invalid/send-reply"))
    post = AsyncMock(side_effect=[response(claim(message=source, history=HISTORY)), sent])
    with patch.object(chat_worker, "_post", post), \
         patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(main, "remember_presented_product", AsyncMock()) as remember:
        await chat_worker._execute_instagram_turn(buffered(), None)
    payload = post.call_args.kwargs["json"]
    assert payload["agentReply"] == INTAKE
    assert not {"mediaUrl", "mediaType", "productId", "orderId"}.intersection(payload)
    assert payload["sourceMessageId"] == "synthetic-mid"
    assert post.await_count == 2
    assert dependencies.model.await_count == 3
    dependencies.gateway.assert_not_awaited()
    remember.assert_awaited_once()
