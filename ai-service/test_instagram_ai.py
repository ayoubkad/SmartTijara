"""Provider routing reuses intelligence; synthetic fixtures never call Meta."""
import asyncio
import datetime
import hashlib
import json
import logging
import uuid
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, MagicMock, patch

import pytest
from pydantic import ValidationError

from app.chat_worker import chat_worker, STREAM_KEY, GROUP_NAME
from app.main import (
    BufferedMessage, ChatRequest, chat_with_agent, get_secure_session_key,
    resolve_order_delivery_phone, GeminiDailyQuotaExceededError,
    ProviderGenerationError,
)

SELLER = "a75fb482-5acc-4c21-9086-e093666814d1"
CONVERSATION = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
INTEGRATION = "e0457bb6-bd88-44d4-841b-c05b237deea7"
REQUEST = "be76c245-0c3e-4192-a4ee-28f789fe7631"
PARTICIPANT = "123456789012345678901234567890"


def buffered(**changes):
    values = dict(type="text", content="untrusted stream preview", timestamp=1000,
                  seller_id=SELLER, sender_phone="INSTAGRAM:" + CONVERSATION,
                  message_id="synthetic-mid", channel="INSTAGRAM",
                  conversation_id=CONVERSATION, integration_id=INTEGRATION,
                  external_participant_id=PARTICIPANT, request_id=REQUEST)
    values.update(changes)
    return BufferedMessage(**values)


def claim(**changes):
    values = dict(result="CLAIMED", requestId=REQUEST,
                  conversation={"id": CONVERSATION, "channel": "INSTAGRAM",
                                "integrationId": INTEGRATION, "providerExternalId": PARTICIPANT},
                  message={"id": "synthetic-mid", "content": "authoritative customer message", "createdAt": "2026-10-05T00:00:00Z"},
                  history=[{"role": "CUSTOMER", "content": "previous customer turn"},
                           {"role": "AI", "content": "previous sent answer"}])
    values.update(changes)
    return values


def response(data):
    result = MagicMock(status_code=200)
    result.json.return_value = data
    return result


def ai_request(**changes):
    values = dict(seller_id=SELLER, user_id=PARTICIPANT, channel="INSTAGRAM",
                  conversation_id=CONVERSATION, message_id="synthetic-mid",
                  message="bonjour", history=[], request_id=REQUEST)
    values.update(changes)
    return ChatRequest(**values)


def test_instagram_identity_is_exact_and_channel_sessions_do_not_collide():
    req = ai_request()
    assert req.user_id == PARTICIPANT
    expected_wa = hashlib.sha256(f"{SELLER}||{PARTICIPANT}".encode()).hexdigest()
    assert get_secure_session_key(SELLER, PARTICIPANT) == expected_wa
    ig_key = get_secure_session_key(SELLER, PARTICIPANT, "INSTAGRAM", CONVERSATION)
    assert ig_key != expected_wa
    assert ig_key != get_secure_session_key(SELLER, PARTICIPANT, "INSTAGRAM", str(uuid.uuid4()))


@pytest.mark.asyncio
async def test_whatsapp_human_history_keeps_the_same_seller_side_as_instagram():
    from app.db import redis_store
    rows = [
        {"role": "CUSTOMER", "content": "synthetic customer turn"},
        {"role": "HUMAN", "content": "synthetic seller takeover reply"},
        {"role": "MERCHANT", "content": "synthetic merchant reply"},
        {"role": "assistant", "content": "synthetic sent AI reply"},
        {"role": " model ", "content": "synthetic legacy model reply"},
        {"role": "USER", "content": "synthetic latest customer turn"},
    ]
    client = AsyncMock()
    client.lrange.return_value = [json.dumps(row) for row in rows]
    with patch.object(redis_store, "client", client):
        history = await redis_store.get_history("synthetic-owned-session")
    assert [item.role for item in history] == ["user", "model", "model", "model", "model", "user"]
    assert [item.parts[0].text for item in history] == [row["content"] for row in rows]
    client.lrange.assert_awaited_once_with("session:synthetic-owned-session", -20, -1)


@pytest.mark.asyncio
async def test_whatsapp_handoff_marks_the_explicit_notice_without_changing_instagram():
    handoff = "سمح ليا، غادي نحولك لواحد من فريقنا باش يخدمك بشكل أفضل. لحظة من فضلك."
    model_response = NS(candidates=[NS(content=NS(role="model", parts=[NS(function_call=None, text=json.dumps({"reply_text": handoff}))]))])
    request = ChatRequest(seller_id=SELLER, user_id="212600000001", message="Je cherche un produit")
    with patch("app.main.redis_store.get_history", AsyncMock(return_value=[])), \
         patch("app.main.get_seller_catalog_context", AsyncMock(return_value=("synthetic catalog", "category", []))), \
         patch("app.main.get_active_orders_context", AsyncMock(return_value=None)), \
         patch("app.main.call_gemini_with_retry", AsyncMock(return_value=model_response)), \
         patch("app.main.alert_human_intervention", AsyncMock()) as alert:
        result = await chat_with_agent(request)
    assert result["escalation_notice"] is True
    alert.assert_awaited_once()


@pytest.mark.asyncio
async def test_whatsapp_worker_dedup_is_independent_per_seller_and_still_rejects_retries():
    seen = set()
    async def add_to_buffer(*args):
        dedup_key = args[3]
        if dedup_key in seen:
            return -1
        seen.add(dedup_key)
        return 1
    redis = MagicMock(eval=AsyncMock(side_effect=add_to_buffer), xack=AsyncMock())
    data = {"channel": "WHATSAPP", "sellerId": SELLER, "senderPhone": "212600000001",
            "messageType": "text", "messageText": "synthetic-content", "messageId": "shared-provider-id"}
    other_seller = "ba4fb482-5acc-4c21-9086-e093666814d1"
    with patch.object(chat_worker, "redis", redis), patch.object(chat_worker, "_spawn_debounce_task") as spawn, patch.object(chat_worker, "_admit_instagram_source", AsyncMock(return_value=True)):
        await chat_worker._process_single_message("1000000-0", data)
        await chat_worker._process_single_message("1000001-0", {**data, "sellerId": other_seller})
        await chat_worker._process_single_message("1000002-0", data)
    assert spawn.call_count == 2
    assert len(seen) == 2
    digest = hashlib.sha256(b"shared-provider-id").hexdigest()
    assert seen == {f"chat:processed:WHATSAPP:{SELLER}:{digest}",
                    f"chat:processed:WHATSAPP:{other_seller}:{digest}"}
    assert redis.xack.await_count == 3


@pytest.mark.parametrize("participant", ["username", "123@instagram", "+123456789", "1" * 81, "١٢٣٤٥٦٧٨٩"])
def test_instagram_participant_never_normalizes_into_a_phone(participant):
    with pytest.raises(ValidationError):
        ai_request(user_id=participant)


def test_instagram_requires_conversation_and_authoritative_history():
    with pytest.raises(ValidationError):
        ai_request(conversation_id=None)
    with pytest.raises(ValidationError):
        ai_request(history=None)


def test_order_delivery_phone_requires_explicit_customer_field_on_instagram():
    assert resolve_order_delivery_phone(None, PARTICIPANT, "INSTAGRAM") == ""
    assert resolve_order_delivery_phone("0612345678", PARTICIPANT, "INSTAGRAM") == "212612345678"
    assert resolve_order_delivery_phone(None, "212612345678") == "212612345678"
    assert ChatRequest(seller_id=SELLER, user_id="+212612345678@s.whatsapp.net").user_id == "212612345678"


@pytest.mark.asyncio
async def test_shared_stream_uses_conversation_scoped_lane_and_dedup():
    data = {"channel": "INSTAGRAM", "sellerId": SELLER, "conversationId": CONVERSATION,
            "integrationId": INTEGRATION, "externalParticipantId": PARTICIPANT,
            "messageId": "synthetic-mid", "text": "bonjour", "timestamp": "1000000", "requestId": REQUEST}
    redis = MagicMock(eval=AsyncMock(return_value=1), xack=AsyncMock())
    with patch.object(chat_worker, "redis", redis), patch.object(chat_worker, "_spawn_debounce_task") as spawn, patch.object(chat_worker, "_admit_instagram_source", AsyncMock(return_value=True)):
        await chat_worker._process_single_message("1000000-0", data)
        first = redis.eval.call_args.args
        await chat_worker._process_single_message("1000001-0", {**data, "conversationId": str(uuid.uuid4())})
        second = redis.eval.call_args.args
    assert first[2] == f"buffer:{SELLER}:INSTAGRAM:{CONVERSATION}"
    assert first[3] != second[3]
    assert PARTICIPANT not in first[3]
    assert json.loads(first[7])["external_participant_id"] == PARTICIPANT
    assert json.loads(first[7])["channel"] == "INSTAGRAM"
    assert spawn.call_args_list[0].args[1] == "INSTAGRAM:" + CONVERSATION
    redis.xack.assert_any_await(STREAM_KEY, GROUP_NAME, "1000000-0")


@pytest.mark.asyncio
@pytest.mark.parametrize("timestamp", ["2026-10-04T00:00:00Z", "1791072000000", "1791072000"])
async def test_dispatcher_timestamp_preserves_authoritative_occurrence_time(timestamp):
    data = {"channel": "INSTAGRAM", "sellerId": SELLER, "conversationId": CONVERSATION,
            "integrationId": INTEGRATION, "externalParticipantId": PARTICIPANT,
            "messageId": "synthetic-mid", "text": "bonjour", "timestamp": timestamp, "requestId": REQUEST}
    redis = MagicMock(eval=AsyncMock(return_value=1), xack=AsyncMock())
    with patch.object(chat_worker, "redis", redis), patch.object(chat_worker, "_spawn_debounce_task"), patch.object(chat_worker, "_admit_instagram_source", AsyncMock(return_value=True)):
        await chat_worker._process_single_message("1791072099000-0", data)
    expected = datetime.datetime(2026, 10, 4, tzinfo=datetime.timezone.utc).timestamp()
    assert json.loads(redis.eval.call_args.args[7])["timestamp"] == expected


@pytest.mark.asyncio
async def test_burst_has_one_shared_generation_budget():
    turns = AsyncMock()
    with patch.object(chat_worker, "_execute_instagram_batch", turns), patch("app.chat_worker.time.time", return_value=100.0):
        await chat_worker._execute_batch([buffered(timestamp=1).model_dump_json(),
                                         buffered(message_id="synthetic-second-mid", timestamp=2).model_dump_json()], deadline=110.0)
    assert turns.await_count == 1
    first_deadline = turns.call_args_list[0].args[1]
    assert first_deadline > 100.0
    assert len(turns.call_args_list[0].args[0]) == 2


@pytest.mark.asyncio
async def test_claim_is_authoritative_and_duplicate_claim_never_generates_or_sends_again():
    post = AsyncMock(side_effect=[response(claim()), response({}), response({"result": "SKIPPED", "reason": "DUPLICATE"})])
    model = AsyncMock(return_value={"agent_reply": "réponse"})
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="seller instruction")), patch("app.main.chat_with_agent", model), patch.object(chat_worker, "_upsert_conversation", AsyncMock()) as upsert, patch.object(chat_worker, "_log_customer_message_to_gateway", AsyncMock()) as log_message:
        await chat_worker._execute_batch([buffered().model_dump_json()])
        await chat_worker._execute_batch([buffered().model_dump_json()])
    model.assert_awaited_once()
    req = model.call_args.args[0]
    assert req.message == "authoritative customer message"
    assert req.user_id == PARTICIPANT
    assert [item.role for item in req.history] == ["CUSTOMER", "AI"]
    assert req.custom_prompt == "seller instruction"
    sends = [call for call in post.call_args_list if call.args[0].endswith("/send-reply")]
    assert len(sends) == 1
    assert sends[0].kwargs["json"] == {"sellerId": SELLER, "channel": "INSTAGRAM", "conversationId": CONVERSATION,
                                       "sourceMessageId": "synthetic-mid", "requestId": REQUEST, "agentReply": "réponse",
                                       "generationOutcome": "SUCCESS", "failureCategory": None}
    upsert.assert_not_awaited()
    log_message.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("outcome, expected", [("SENT", "SENT"), ("UNKNOWN", "UNKNOWN"),
                                              ("FAILED", "FAILED"), ("SKIPPED", "SKIPPED"),
                                              ("QUEUED", "QUEUED"), (None, "UNKNOWN"),
                                              ("PRIVATE_PROVIDER_BODY", "UNKNOWN")])
async def test_normal_instagram_dispatch_traces_gateway_outcome_without_resending(outcome, expected):
    sent = response({})
    sent.headers = {} if outcome is None else {"X-SmartTijara-Reply-Outcome": outcome}
    post = AsyncMock(side_effect=[response(claim()), sent])
    model = AsyncMock(return_value={"agent_reply": "synthetic response", "generation_outcome": "SUCCESS"})
    with patch.object(chat_worker, "_post", post), \
         patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="synthetic instruction")), \
         patch("app.main.chat_with_agent", model), \
         patch.object(chat_worker, "_trace_instagram") as trace, \
         patch.object(chat_worker, "_fail_instagram_turn", AsyncMock()) as fail:
        await chat_worker._execute_batch([buffered().model_dump_json()])
    model.assert_awaited_once()
    trace.assert_any_call(uuid.UUID(REQUEST), "OUTBOUND_GATEWAY", expected)
    assert len([call for call in post.call_args_list if call.args[0].endswith("/send-reply")]) == 1
    fail.assert_not_awaited()
    assert all("PRIVATE_PROVIDER_BODY" not in str(call) for call in trace.call_args_list)


@pytest.mark.asyncio
@pytest.mark.parametrize("reason", ["HUMAN_TAKEN", "AI_DISABLED", "TOKEN_EXPIRED", "CROSS_TENANT", "REQUIRES_ATTENTION"])
async def test_ineligible_authoritative_claim_does_not_generate(reason):
    with patch.object(chat_worker, "_post", AsyncMock(return_value=response({"result": "SKIPPED", "reason": reason}))) as post, patch("app.main.chat_with_agent", AsyncMock()) as model:
        await chat_worker._execute_batch([buffered().model_dump_json()])
    model.assert_not_awaited()
    assert post.await_count == 1


@pytest.mark.asyncio
@pytest.mark.parametrize("outcome,reason", [(TimeoutError(), "AI_TIMEOUT"), (RuntimeError("synthetic private content"), "AI_GENERATION_FAILED"), ("غادي نحولك لواحد من فريقنا", "AI_HANDOFF")])
async def test_generation_failure_and_handoff_do_not_use_whatsapp_fallback(outcome, reason, caplog):
    model = AsyncMock(side_effect=outcome) if isinstance(outcome, BaseException) else AsyncMock(return_value={"agent_reply": outcome})
    with patch.object(chat_worker, "_post", AsyncMock(side_effect=[response(claim()), response({})])) as post, patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), patch("app.main.chat_with_agent", model), patch.object(chat_worker, "_send_managed_error_reply", AsyncMock()) as fallback:
        await chat_worker._execute_batch([buffered().model_dump_json()])
    assert post.call_args.args[0].endswith("/ai-turn/fail")
    assert post.call_args.kwargs["json"]["reason"] == reason
    fallback.assert_not_awaited()
    assert "synthetic private content" not in caplog.text


@pytest.mark.asyncio
async def test_utf8_limit_creates_one_message_and_send_timeout_never_retries_or_reclassifies_generation():
    post = AsyncMock(side_effect=[response(claim()), TimeoutError()])
    with patch.object(chat_worker, "_post", post), patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), patch("app.main.chat_with_agent", AsyncMock(return_value={"agent_reply": "مرحبا" * 400})):
        await chat_worker._execute_batch([buffered().model_dump_json()])
    assert post.await_count == 2
    payload = post.call_args.kwargs["json"]
    assert len(payload["agentReply"].encode()) <= 1000
    assert "\ufffd" not in payload["agentReply"]
    assert post.call_args.args[0].endswith("/send-reply")


@pytest.mark.asyncio
async def test_known_attachment_only_clarifies_without_downloading_or_generating():
    item = {"id": "synthetic-mid", "content": "[Audio Instagram non interprété]",
            "createdAt": "2026-10-05T00:00:00Z", "sourceKind": "UNSUPPORTED_MEDIA",
            "sourceSubtype": "AUDIO", "attachmentCount": 1}
    with patch.object(chat_worker, "_post", AsyncMock(side_effect=[response(claim(message=item)), response({})])) as post, patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), patch("app.main.chat_with_agent", AsyncMock()) as model, patch("app.main.download_media_from_evolution", AsyncMock()) as download:
        await chat_worker._execute_batch([buffered(type="unsupported").model_dump_json()])
    assert post.call_args.args[0].endswith("/send-reply")
    assert post.call_args.kwargs["json"]["generationOutcome"] == "SUCCESS"
    assert post.call_args.kwargs["json"]["failureCategory"] is None
    assert post.await_count == 2
    model.assert_not_awaited()
    download.assert_not_awaited()


@pytest.mark.asyncio
async def test_shared_intelligence_uses_provider_history_and_conversation_order_context(caplog):
    history = [{"role": "CUSTOMER", "content": "prior question"}, {"role": "AI", "content": "prior answer"}]
    model_response = NS(candidates=[NS(content=NS(role="model", parts=[NS(function_call=None, text='{"reply_text":"Bonjour"}')]))])
    caplog.set_level(logging.INFO)
    with patch("app.main.redis_store.get_history", AsyncMock()) as redis_history, patch("app.main.get_seller_catalog_context", AsyncMock(return_value=("catalog", "category", []))), patch("app.main.get_active_orders_context", AsyncMock(return_value=None)) as orders, patch("app.main._call_gemini_with_retry", AsyncMock(return_value=model_response)) as model, patch("app.main.review_informational_reply", AsyncMock(return_value=True)):
        result = await chat_with_agent(ai_request(history=history))
    assert result["agent_reply"] == "Bonjour"
    redis_history.assert_not_awaited()
    orders.assert_awaited_once_with(SELLER, CONVERSATION, None)
    contents = model.call_args.args[0]
    assert [item.role for item in contents] == ["user", "model", "user"]
    assert contents[0].parts[0].text == "prior question"
    assert "stage=AI_MODEL_CALL result=STARTED" in caplog.text
    assert "stage=AI_MODEL_CALL result=SUCCESS" in caplog.text
    assert "prior question" not in caplog.text
    assert PARTICIPANT not in caplog.text


@pytest.mark.asyncio
async def test_history_keeps_customer_and_seller_sides_after_human_takeover():
    history = [{"role": "CUSTOMER", "content": "prior customer request"},
               {"role": "HUMAN", "content": "seller answer during takeover"},
               {"role": "AI", "content": "previous sent assistant answer"}]
    model_response = NS(candidates=[NS(content=NS(role="model", parts=[NS(function_call=None, text='{"reply_text":"Bonjour"}')]))])
    with patch("app.main.get_seller_catalog_context", AsyncMock(return_value=("catalog", "category", []))), patch("app.main.get_active_orders_context", AsyncMock(return_value=None)), patch("app.main._call_gemini_with_retry", AsyncMock(return_value=model_response)) as model, patch("app.main.review_informational_reply", AsyncMock(return_value=True)):
        await chat_with_agent(ai_request(history=history))
    contents = model.call_args.args[0]
    assert [item.role for item in contents] == ["user", "model", "model", "user"]
    assert contents[1].parts[0].text == "seller answer during takeover"
    assert contents[2].parts[0].text == "previous sent assistant answer"


@pytest.mark.asyncio
async def test_shared_engine_instagram_quota_failure_does_not_send_seller_alert(caplog):
    caplog.set_level(logging.INFO)
    with patch("app.main.get_seller_catalog_context", AsyncMock(return_value=("catalog", "category", []))), patch("app.main.get_active_orders_context", AsyncMock(return_value=None)), patch("app.main.call_gemini_with_retry", AsyncMock(side_effect=GeminiDailyQuotaExceededError("synthetic quota"))), patch("app.main.alert_human_intervention", AsyncMock()) as alert:
        with pytest.raises(ProviderGenerationError) as error:
            await chat_with_agent(ai_request())
    assert error.value.failure_category == "DAILY_QUOTA" and error.value.status_code == 0
    assert "AI_GENERATION_FAILED" in caplog.text and "AI_FALLBACK_CREATED" not in caplog.text
    alert.assert_not_awaited()


@pytest.mark.asyncio
async def test_common_generation_suppresses_private_diagnostics_and_restores_logging_after_turns(caplog):
    async def legacy_engine(req, deadline=None):
        await asyncio.sleep(0)
        logging.getLogger("app.main").warning("synthetic diagnostic %s", req.message)
        logging.getLogger("synthetic.vendor").warning("synthetic vendor diagnostic %s", req.message)
        return {"agent_reply": "ok"}
    with patch("app.main._chat_with_agent", side_effect=legacy_engine):
        await asyncio.gather(chat_with_agent(ai_request(message="private_instagram_sentinel")),
                             chat_with_agent(ChatRequest(seller_id=SELLER, user_id="212612345678", message="public_whatsapp_sentinel")))
    assert "private_instagram_sentinel" not in caplog.text
    assert "public_whatsapp_sentinel" not in caplog.text
    assert "channel=INSTAGRAM" in caplog.text and "channel=WHATSAPP" in caplog.text
    logging.getLogger("synthetic.vendor").warning("safe_operational_status_after_turns")
    assert "safe_operational_status_after_turns" in caplog.text


@pytest.mark.asyncio
async def test_core_handoff_returns_to_worker_without_phone_escalation_or_langfuse_export():
    model_response = NS(candidates=[NS(content=NS(role="model", parts=[NS(function_call=None, text='{"reply_text":"غادي نحولك لواحد من فريقنا"}')]))])
    with patch("app.main.get_seller_catalog_context", AsyncMock(return_value=("catalog", "category", []))), patch("app.main.get_active_orders_context", AsyncMock(return_value=None)), patch("app.main.call_gemini_with_retry", AsyncMock(return_value=model_response)), patch("app.main.review_informational_reply", AsyncMock(return_value=True)), patch("app.main.alert_human_intervention", AsyncMock()) as alert, patch("app.main.get_langfuse") as export:
        result = await chat_with_agent(ai_request())
    assert "غادي نحولك" in result["agent_reply"]
    alert.assert_not_awaited()
    export.assert_not_called()


@pytest.mark.asyncio
async def test_actual_model_wrapper_counts_tool_calls_and_logs_failure_without_inputs(caplog):
    from app.main import call_gemini_with_retry
    caplog.set_level(logging.INFO)

    async def two_model_calls(req, deadline=None):
        await call_gemini_with_retry(["private model input sentinel"], config=None)
        return await call_gemini_with_retry(["private tool response sentinel"], config=None)

    with patch("app.main._chat_with_agent", side_effect=two_model_calls), patch("app.main._call_gemini_with_retry", AsyncMock(side_effect=[{}, RuntimeError("private provider exception sentinel")])):
        with pytest.raises(ProviderGenerationError) as error:
            await chat_with_agent(ai_request())
    assert error.value.failure_category == "UNKNOWN" and error.value.status_code == 0
    assert "AI_GENERATION_FAILED" in caplog.text and "AI_FALLBACK_CREATED" not in caplog.text
    assert "stage=AI_MODEL_CALL result=SUCCESS" in caplog.text
    assert "stage=AI_MODEL_CALL result=FAILED" in caplog.text
    assert "invocation=1" in caplog.text and "invocation=2" in caplog.text
    assert REQUEST in caplog.text
    assert "private model input sentinel" not in caplog.text
    assert "private tool response sentinel" not in caplog.text
    assert "private provider exception sentinel" not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("status,expected_status,expected_kind", [
    (400, 400, "INVALID_REQUEST"),
    (403, 403, "AUTH_ERROR"),
    (429, 429, "QUOTA_OR_RATE_LIMIT"),
    (503, 503, "TEMPORARY_PROVIDER_ERROR"),
    ("private status sentinel", 0, "UNKNOWN"),
    (True, 0, "UNKNOWN"),
    (900, 0, "UNKNOWN"),
])
async def test_private_model_failure_reports_only_fixed_kind_and_numeric_status(
        caplog, status, expected_status, expected_kind):
    from app.main import call_gemini_with_retry

    error = RuntimeError("private provider exception sentinel")
    error.code = status
    caplog.set_level(logging.INFO)

    async def model_turn(req, deadline=None):
        return await call_gemini_with_retry(["private model input sentinel"], config=None)

    with patch("app.main._chat_with_agent", side_effect=model_turn), patch(
            "app.main._call_gemini_with_retry", AsyncMock(side_effect=error)):
        # This deliberately bypasses the provider wrapper with an untyped
        # exception: numeric diagnostics alone must not authorize fallback.
        with pytest.raises(ProviderGenerationError) as typed_error:
            await chat_with_agent(ai_request())
    assert typed_error.value.failure_category == expected_kind
    assert typed_error.value.status_code == expected_status
    assert "AI_GENERATION_FAILED" in caplog.text and "AI_FALLBACK_CREATED" not in caplog.text
    assert f"error_kind={expected_kind} http_status={expected_status}" in caplog.text
    assert "private provider exception sentinel" not in caplog.text
    assert "private model input sentinel" not in caplog.text
    assert "private status sentinel" not in caplog.text


@pytest.mark.parametrize("error,expected_kind", [
    (asyncio.CancelledError("private sentinel"), "CANCELLED"),
    (TimeoutError("private sentinel"), "TIMEOUT"),
    (GeminiDailyQuotaExceededError("private sentinel"), "DAILY_QUOTA"),
])
def test_private_model_failure_classifies_local_terminal_reasons(error, expected_kind):
    from app.main import _model_failure_diagnostic
    assert _model_failure_diagnostic(error) == (expected_kind, 0)


@pytest.mark.asyncio
async def test_low_signal_clarification_does_not_claim_model_call(caplog):
    caplog.set_level(logging.INFO)
    with patch("app.main._call_gemini_with_retry", AsyncMock()) as model:
        result = await chat_with_agent(ai_request(message="?"))
    assert result["agent_reply"]
    model.assert_not_awaited()
    assert "stage=AI_MODEL_CALL" not in caplog.text


@pytest.mark.asyncio
async def test_mock_generation_is_explicitly_distinguished_from_real_model_success(monkeypatch, caplog):
    from app.main import call_gemini_with_retry
    caplog.set_level(logging.INFO)
    monkeypatch.setenv("MOCK_DELIVERY_MODE", "true")

    async def model_turn(req, deadline=None):
        return await call_gemini_with_retry([], config=None)

    with patch("app.main._chat_with_agent", side_effect=model_turn), patch("app.main._call_gemini_with_retry", AsyncMock(return_value={})):
        await chat_with_agent(ai_request())
    assert "stage=AI_MODEL_CALL result=MOCKED" in caplog.text
    assert "stage=AI_MODEL_CALL result=SUCCESS" not in caplog.text
