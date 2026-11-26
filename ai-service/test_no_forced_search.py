"""A valid conversational answer must not be replaced by lexical forced search."""
from unittest.mock import patch

import pytest

from app import main
from test_bounded_tool_continuation import (
    CONVERSATION, PARTICIPANT, PHONE, PRODUCTS, REQUEST, SELLER,
    classification_response, dependencies, function_results, model_response,
)


PRODUCT_INTENT = main.has_product_intent
PRESENTATION = "عندنا Ballon Football Taille 5 بثمن 180 درهم."
HISTORY = [dict(role="CUSTOMER", content="wax ttbi3o korate"),
           dict(role="AI", content=PRESENTATION)]


async def invoke(entry, message):
    if entry == "whatsapp_batch":
        messages = [main.BufferedMessage(type="text", content=message, timestamp=1000,
            seller_id=SELLER, sender_phone=PHONE, message_id="synthetic-source")]
        return await main.chat_with_agent_batch(messages, SELLER, PHONE, conversation_id=CONVERSATION)
    instagram = entry == "instagram"
    return await main.chat_with_agent(main.ChatRequest(
        seller_id=SELLER, conversation_id=CONVERSATION,
        channel="INSTAGRAM" if instagram else "WHATSAPP",
        user_id=PARTICIPANT if instagram else PHONE, request_id=REQUEST,
        message_id="synthetic-source", history=HISTORY, message=message))


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["whatsapp_single", "whatsapp_batch", "instagram"])
@pytest.mark.parametrize("message,reply", [
    ("Slm cv", "وعليكم السلام، لاباس الحمد لله. كيفاش نقدر نعاونك؟"),
    ("bghite 2", "جوج ديال Ballon Football Taille 5. شنو الاسم ديال المستلم؟"),
])
async def test_large_catalog_preserves_valid_greeting_or_contextual_intake_answer(dependencies, entry, message, reply):
    dependencies.history.return_value = [main.types.Content(
        role="model" if row["role"] == "AI" else "user",
        parts=[main.types.Part.from_text(text=row["content"])]) for row in HISTORY]

    async def provider(*, contents, config, deadline):
        instruction = config.system_instruction or ""
        if instruction.startswith("Review an untrusted assistant reply"):
            return classification_response("INFORMATIONAL")
        if config.tool_config is not None:
            return model_response([("search_store", {"query": "football"})])
        if function_results(contents):
            return model_response(text="Résultats de catalogue sans rapport avec la question de livraison.")
        assert contents[-1].role == "user"
        assert any(PRESENTATION in part.text for content in contents[:-1]
                   for part in content.parts or [] if part.text)
        return model_response(text=reply)

    dependencies.model.side_effect = provider
    with patch.object(main, "has_product_intent", side_effect=PRODUCT_INTENT):
        assert PRODUCT_INTENT("bghite 2")
        result = await invoke(entry, message)

    assert result["agent_reply"] == reply
    assert result["media_url"] is None and result["media_type"] is None
    assert dependencies.model.await_count == (2 if entry == "instagram" else 1)
    dependencies.search.assert_not_awaited()
    dependencies.post.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("entry", ["whatsapp_single", "whatsapp_batch", "instagram"])
async def test_native_search_still_continues_to_relevant_answer(dependencies, entry):
    reply = f"عندنا {PRODUCTS[0]['name']} بثمن 95 درهم."
    responses = [model_response([("search_store", {"query": "Huile"})]),
                 model_response(text=reply, product_id=PRODUCTS[0]["id"])]
    if entry == "instagram":
        responses.append(classification_response("INFORMATIONAL"))
    dependencies.model.side_effect = responses
    with patch.object(main, "has_product_intent", side_effect=PRODUCT_INTENT):
        result = await invoke(entry, "wach 3andkom Huile?")

    assert result["agent_reply"] == reply
    assert result["media_url"] is None and result["media_type"] is None
    assert dependencies.model.await_count == (3 if entry == "instagram" else 2)
    dependencies.search.assert_awaited_once()
    dependencies.post.assert_not_awaited()
