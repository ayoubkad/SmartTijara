"""Normalized SQL sources from documented Meta shapes; no private/live data.

Meta provenance: https://developers.facebook.com/documentation/instagram-platform/webhooks/examples
and Instagram Login /messaging-api/quick-replies. Unknown attachments are
explicitly defensive fixtures, never claimed to be an official contact shape.
"""
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import pytest

from app.chat_worker import chat_worker
from test_instagram_ai import buffered, claim, response, ai_request, REQUEST
from app.instagram_source_policy import authoritative_kind, partition_sources, safe_clarification, UNREAD_INSTRUCTION, LEGACY_ATTACHMENT


def source(mid, kind, content, subtype, count=0):
    return {"id": mid, "content": content, "createdAt": "2026-10-07T00:00:00Z",
            "sourceKind": kind, "sourceSubtype": subtype, "attachmentCount": count}


def batch_claim(sources):
    return claim(messages=sources, sourceMessageId=sources[0]["id"])


@pytest.mark.asyncio
@pytest.mark.parametrize("kind", ["UNSUPPORTED_MEDIA", "UNKNOWN_EVENT"])
@pytest.mark.parametrize("nontext_first", [True, False])
async def test_mixed_batch_preserves_text_once_and_sends_one_reply(kind, nontext_first):
    text = source("synthetic-text", "SUPPORTED_TEXT", "Nom synthétique téléphone 0600000001 ville test adresse test", "TEXT")
    nontext = source("synthetic-extra", kind, "DO_NOT_INJECT_PLACEHOLDER", "IMAGE" if kind == "UNSUPPORTED_MEDIA" else "UNKNOWN", 1)
    sources = [nontext, text] if nontext_first else [text, nontext]
    messages = [buffered(message_id=s["id"], type="text" if s is text else "unsupported", content=s["content"]) for s in sources]
    post = AsyncMock(side_effect=[response(batch_claim(sources)), response({})])
    model = AsyncMock(return_value={"agent_reply": "synthetic safe text answer", "generation_outcome": "SUCCESS"})
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), patch("app.main.chat_with_agent", model):
        await chat_worker._execute_instagram_batch(messages, None)
    model.assert_awaited_once()
    request = model.call_args.args[0]
    assert [fragment.content for fragment in request.message_fragments] == [text["content"]]
    assert request.instagram_uninterpreted_source_count == 1
    assert "DO_NOT_INJECT_PLACEHOLDER" not in request.message
    assert post.call_args.args[0].endswith("/send-reply")
    assert post.call_args.kwargs["json"]["sourceMessageId"] == sources[0]["id"]
    assert post.await_count == 2


@pytest.mark.asyncio
@pytest.mark.parametrize("kind", ["UNSUPPORTED_MEDIA", "UNKNOWN_EVENT"])
async def test_nontext_only_sends_safe_clarification_without_model_or_download(kind):
    item = source("synthetic-mid", kind, "DO_NOT_INJECT_PLACEHOLDER", "AUDIO" if kind == "UNSUPPORTED_MEDIA" else "UNKNOWN", 1)
    turn = claim(message=item, history=[{"role": "CUSTOMER", "content": "Bonjour, une question synthétique"}])
    post = AsyncMock(side_effect=[response(turn), response({})])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), patch("app.main.chat_with_agent", AsyncMock()) as model, patch("app.main.download_media_from_evolution", AsyncMock()) as download:
        await chat_worker._execute_instagram_batch([buffered(type="unsupported")], None)
    model.assert_not_awaited()
    download.assert_not_awaited()
    assert post.call_args.args[0].endswith("/send-reply")
    payload = post.call_args.kwargs["json"]
    assert payload["requestId"] == REQUEST
    assert payload["generationOutcome"] == "SUCCESS"
    assert payload["failureCategory"] is None
    assert "décri" in payload["agentReply"].lower()
    assert "image" not in payload["agentReply"].lower()


@pytest.mark.asyncio
async def test_claimed_auxiliary_only_finishes_sources_without_reply_or_escalation():
    item = source("synthetic-mid", "AUXILIARY_EVENT", "TECHNICAL_METADATA_SENTINEL", "REFERRAL")
    post = AsyncMock(side_effect=[response(claim(message=item)), response({})])
    with patch.object(chat_worker, "_post", post), patch("app.main.chat_with_agent", AsyncMock()) as model:
        await chat_worker._execute_instagram_batch([buffered(type="unsupported")], None)
    model.assert_not_awaited()
    assert post.call_args.args[0].endswith("/ai-turn/complete")
    assert post.call_args.kwargs["json"]["reason"] == "NON_SEMANTIC_ONLY"


@pytest.mark.asyncio
async def test_phone_quick_reply_text_is_not_a_media_or_a_second_semantic_fragment():
    item = source("synthetic-mid", "SUPPORTED_TEXT", "0600000001", "QUICK_REPLY")
    post = AsyncMock(side_effect=[response(claim(message=item)), response({})])
    model = AsyncMock(return_value={"agent_reply": "synthetic answer", "generation_outcome": "SUCCESS"})
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), patch("app.main.chat_with_agent", model):
        await chat_worker._execute_instagram_batch([buffered()], None)
    request = model.call_args.args[0]
    assert [fragment.content for fragment in request.message_fragments] == ["0600000001"]
    assert request.instagram_uninterpreted_source_count == 0


@pytest.mark.asyncio
@pytest.mark.parametrize("question", ["هاد اللون موجود؟", "Avez-vous cette couleur ?", "Do you have this colour?"])
async def test_explicit_unread_media_reference_clarifies_without_model_or_order_tool(question):
    sources = [source("synthetic-text", "SUPPORTED_TEXT", question, "TEXT"),
               source("synthetic-media", "UNSUPPORTED_MEDIA", "DO_NOT_INJECT_PLACEHOLDER", "IMAGE", 1)]
    post = AsyncMock(side_effect=[response(batch_claim(sources)), response({})])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), patch("app.main.chat_with_agent", AsyncMock()) as model, patch("app.main.submit_order_to_gateway", AsyncMock()) as order:
        await chat_worker._execute_instagram_batch([buffered(message_id=s["id"]) for s in sources], None)
    model.assert_not_awaited()
    order.assert_not_awaited()
    payload = post.call_args.kwargs["json"]
    assert payload["agentReply"] == safe_clarification([sources[0]], [], "")
    assert payload["generationOutcome"] == "SUCCESS"
    assert post.await_count == 2


@pytest.mark.asyncio
@pytest.mark.parametrize("question,clarifies", [("Avez-vous cette couleur ?", True), ("Quel est le prix du produit synthétique A ?", False)])
async def test_story_reply_text_is_preserved_but_referenced_story_is_never_seen(question, clarifies):
    # Official reply_to.story{id,url} is metadata, not an attachments array.
    item = source("synthetic-mid", "SUPPORTED_TEXT", question, "STORY_REPLY", 0)
    model = AsyncMock(return_value={"agent_reply": "synthetic catalog answer", "generation_outcome": "SUCCESS"})
    post = AsyncMock(side_effect=[response(claim(message=item)), response({})])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), patch("app.main.chat_with_agent", model):
        await chat_worker._execute_instagram_batch([buffered()], None)
    if clarifies:
        model.assert_not_awaited()
        assert post.call_args.kwargs["json"]["agentReply"] == safe_clarification([item], [], "")
    else:
        model.assert_awaited_once()
        req = model.call_args.args[0]
        assert req.instagram_uninterpreted_source_count == 1
        assert req.message_fragments[0].content == question


@pytest.mark.parametrize("kind", ["AUXILIARY_EVENT", "IGNORED_EVENT"])
def test_nonsemantic_source_never_becomes_a_second_user_fragment(kind):
    text = source("text", "SUPPORTED_TEXT", "0600000001", "TEXT")
    metadata = source("metadata", kind, "TECHNICAL_METADATA_SENTINEL", "REFERRAL")
    batch = partition_sources([text, metadata])
    assert batch.text_sources == [text]
    assert batch.uninterpreted_source_count == 0
    assert batch.counts[kind] == 1


@pytest.mark.parametrize("kind", [None, "NOT_A_DOCUMENTED_KIND", "SUPPORTED_TEXT"])
def test_legacy_or_invalid_kind_never_promotes_lost_attachment_shape(kind):
    item = source("lost-shape", kind, LEGACY_ATTACHMENT if kind != "SUPPORTED_TEXT" else "", "LEGACY_UNKNOWN")
    assert authoritative_kind(item) == "UNKNOWN_EVENT"
    assert partition_sources([item]).text_sources == []


def test_text_plus_attachment_in_the_same_provider_message_is_unread_once():
    item = source("single-mid", "SUPPORTED_TEXT", "Question écrite synthétique", "IMAGE", 1)
    batch = partition_sources([item])
    assert batch.text_sources == [item]
    assert batch.uninterpreted_source_count == 1


@pytest.mark.asyncio
async def test_unread_annotation_survives_native_search_continuations_and_final_model_call():
    from app.main import chat_with_agent
    final = NS(candidates=[NS(content=NS(role="model", parts=[NS(function_call=None, text='{"reply_text":"synthetic catalog answer"}')]))])
    tool = NS(candidates=[NS(content=NS(role="model", parts=[NS(text=None, function_call=NS(name="search_store", args={"search_query": "synthetic product"}))]))])
    next_tool = NS(candidates=[NS(content=NS(role="model", parts=[NS(text=None, function_call=NS(name="search_store", args={"search_query": "synthetic alternative"}))]))])
    calls = AsyncMock(side_effect=[tool, next_tool, final])
    search = AsyncMock(return_value=[])
    req = ai_request(message="Quel est le prix du produit synthétique ?", history=[{"role": "CUSTOMER", "content": "synthetic previous customer"}, {"role": "HUMAN", "content": "synthetic sent seller"}], instagram_uninterpreted_source_count=1)
    with patch("app.main.get_seller_catalog_context", AsyncMock(return_value=(None, "synthetic category", []))), patch("app.main.get_active_orders_context", AsyncMock(return_value=None)), patch("app.main._call_gemini_with_retry", calls), patch("app.main.vector_db.search_store_products", search):
        result = await chat_with_agent(req)
    from app.checkout_response_policy import checkout_response_clarification
    assert result["agent_reply"] == checkout_response_clarification(
        current_text=req.message, history=req.history, custom_prompt=req.custom_prompt,
        reply_language=req.reply_language)
    assert calls.await_count == 3
    assert search.await_count == 2
    for call in calls.call_args_list:
        contents, config = call.args[:2]
        assert UNREAD_INSTRUCTION in config.system_instruction
        texts = [part.text for content in contents for part in content.parts if getattr(part, "text", None)]
        assert UNREAD_INSTRUCTION not in texts
        assert LEGACY_ATTACHMENT not in texts
        assert [item.role for item in contents[:3]] == ["user", "model", "user"]
