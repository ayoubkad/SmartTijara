import asyncio
import pytest
import time
import json
from unittest.mock import AsyncMock, patch, MagicMock, ANY
from app.chat_worker import chat_worker, STREAM_KEY, GROUP_NAME, GUARDIAN_SET, MESSAGE_BUFFER_MAX_SIZE, CHAT_LOCK_TIMEOUT_SECONDS
from app.main import BufferedMessage, GeminiMaxQuotaExhaustedError, GeminiDailyQuotaExceededError, GeminiServerUnavailableError

@pytest.fixture
def mock_redis_lock():
    lock = AsyncMock()
    lock.__aenter__ = AsyncMock(return_value=lock)
    lock.__aexit__ = AsyncMock(return_value=None)
    return lock

@pytest.mark.asyncio
async def test_chat_worker_deduplication_via_lua():
    msg_id_1 = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-123"
    }

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis:
        mock_redis.eval = AsyncMock(return_value=-1)
        mock_redis.xack = AsyncMock()

        await chat_worker._process_single_message(msg_id_1, data)

        mock_redis.eval.assert_called_once()
        mock_redis.xack.assert_called_once_with(STREAM_KEY, GROUP_NAME, msg_id_1)


@pytest.mark.asyncio
async def test_chat_worker_buffer_addition_and_timer():
    msg_id_1 = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-123"
    }

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_spawn_debounce_task", return_value=None) as mock_spawn:
        mock_redis.eval = AsyncMock(return_value=1)
        mock_redis.set = AsyncMock(return_value=True)
        mock_redis.xack = AsyncMock()

        await chat_worker._process_single_message(msg_id_1, data)

        mock_redis.xack.assert_called_once_with(STREAM_KEY, GROUP_NAME, msg_id_1)
        mock_redis.set.assert_not_called()  # deadline is refreshed atomically with buffer append
        assert mock_redis.eval.call_args.args[1] == 5
        mock_spawn.assert_called_once()


@pytest.mark.asyncio
async def test_chat_worker_size_threshold_does_not_bypass_quiet_window(mock_redis_lock):
    msg_id = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-123"
    }

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch.object(chat_worker, "_spawn_debounce_task") as spawn:

        mock_redis.set = AsyncMock(return_value=True)
        mock_redis.eval = AsyncMock(return_value=MESSAGE_BUFFER_MAX_SIZE)
        mock_redis.xack = AsyncMock()

        await chat_worker._process_single_message(msg_id, data)

        mock_redis.set.assert_not_awaited()
        mock_execute_batch.assert_not_awaited()
        spawn.assert_called_once()


@pytest.mark.asyncio
async def test_debounce_task_phase1_exit():
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        mock_redis.get = AsyncMock(return_value=None)

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "ts1")

        mock_redis.get.assert_awaited_once()
        assert not any(call.args[0].startswith("lock:chat") for call in mock_redis.set.call_args_list)


@pytest.mark.asyncio
async def test_debounce_task_phase1_burst_confirmed(mock_redis_lock):
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        
        mock_redis.get = AsyncMock(return_value="ts1")
        mock_redis.set = AsyncMock(return_value=True)
        mock_redis.eval = AsyncMock(return_value=["msg1", "msg2"])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "ts1")

        assert any(call.args[0] == "lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078" for call in mock_redis.set.call_args_list)
        mock_execute_batch.assert_called_once_with(["msg1", "msg2"], deadline=ANY)


@pytest.mark.asyncio
async def test_debounce_task_phase2_flush(mock_redis_lock):
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        
        mock_redis.get = AsyncMock(return_value="ts1")
        mock_redis.set = AsyncMock(return_value=True)
        mock_redis.eval = AsyncMock(return_value=["msg1"])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "ts1")

        assert any(call.args[0] == "lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078" for call in mock_redis.set.call_args_list)
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)


@pytest.mark.asyncio
async def test_buffer_guardian_flushes_orphans(mock_redis_lock):
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch:

        from app.chat_worker import GUARDIAN_SET
        async def smembers_mock(key):
            if key == GUARDIAN_SET:
                return {"buffer:a75fb482-5acc-4c21-9086-e093666814d1:212658957078"}
            return set()

        mock_redis.smembers = AsyncMock(side_effect=smembers_mock)
        mock_redis.exists = AsyncMock(side_effect=[True, False]) # buffer exists, timer doesn't
        mock_redis.set = AsyncMock(return_value=True)
        mock_redis.eval = AsyncMock(return_value=["msg1"])

        sleep_calls = 0
        async def mock_sleep(delay):
            nonlocal sleep_calls
            sleep_calls += 1
            if sleep_calls > 1:
                raise asyncio.CancelledError()

        with patch("asyncio.sleep", new=mock_sleep):
            chat_worker._running = True
            try:
                await chat_worker._guardian_loop()
            except asyncio.CancelledError:
                pass
            finally:
                chat_worker._running = False

        assert any(call.args[0] == "lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078" for call in mock_redis.set.call_args_list)
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)


@pytest.mark.asyncio
async def test_run_locked_pipeline_acquires_lock(mock_redis_lock):
    seller_id = "a75fb482-5acc-4c21-9086-e093666814d1"
    user_id = "212658957078"
    expected_ts = "123456.0"
    
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch:
        
        mock_redis.set = AsyncMock(return_value=True)
        mock_redis.eval = AsyncMock(return_value=["msg1"])
        
        await chat_worker._run_locked_pipeline(seller_id, user_id, expected_ts)
        
        assert any(call.args[0] == f"lock:chat:{seller_id}:{user_id}" for call in mock_redis.set.call_args_list)
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)


@pytest.mark.asyncio
async def test_execute_batch_success():
    msg = BufferedMessage(
        type="text",
        content="hello",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
        message_id="msg-execute-success",
        customer_name="John Doe"
    )
    raw_msgs = [msg.model_dump_json()]

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"id": "11111111-1111-1111-1111-111111111111", "status": "AI_HANDLING"}
        mock_prompt.return_value = "custom instruction"
        mock_chat_agent.return_value = {"agent_reply": "response"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

        mock_upsert.assert_called_once()
        mock_chat_agent.assert_called_once()
        chat_request = mock_chat_agent.call_args.args[0]
        assert chat_request.message_id == "msg-execute-success"
        assert chat_request.conversation_id == "11111111-1111-1111-1111-111111111111"
        assert mock_post.call_count == 2 # log-message and send-reply
        assert mock_post.call_args.kwargs["json"]["escalationNotice"] is False


@pytest.mark.asyncio
async def test_explicit_terminal_notice_metadata_survives_the_shared_worker_dispatch():
    msg = BufferedMessage(type="text", content="synthetic customer turn", timestamp=1000,
                          seller_id="a75fb482-5acc-4c21-9086-e093666814d1", sender_phone="212600000001",
                          message_id="synthetic-source")
    with patch.object(chat_worker, "_upsert_conversation", AsyncMock(return_value={"id": "11111111-1111-1111-1111-111111111111", "status": "AI_HANDLING"})), \
         patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(chat_worker, "_log_customer_message_to_gateway", AsyncMock()), \
         patch("app.main.chat_with_agent", AsyncMock(return_value={"agent_reply": "synthetic quota notice", "escalation_notice": True})), \
         patch.object(chat_worker, "_post", AsyncMock(return_value=MagicMock(status_code=200))) as post:
        await chat_worker._execute_batch([msg.model_dump_json()])
    payload = post.call_args.kwargs["json"]
    assert payload["escalationNotice"] is True
    assert payload["sourceMessageId"] == "synthetic-source"


@pytest.mark.asyncio
async def test_failed_managed_notice_is_not_written_as_sent_ai_history():
    with patch.object(chat_worker, "_sync_terminal_failure", AsyncMock()) as sync, \
         patch.object(chat_worker, "_post", AsyncMock(side_effect=TimeoutError())) as post, \
         patch.object(chat_worker, "_upsert_conversation", AsyncMock()) as upsert:
        await chat_worker._send_managed_error_reply("a75fb482-5acc-4c21-9086-e093666814d1", "212600000001", "synthetic-source")
    sync.assert_awaited_once()
    post.assert_awaited_once()
    assert post.call_args.args[0].endswith("/send-reply")
    assert post.call_args.kwargs["json"]["escalationNotice"] is True
    assert post.call_args.kwargs["json"]["sourceMessageId"] == "synthetic-source"
    upsert.assert_not_awaited()

@pytest.mark.asyncio
@pytest.mark.parametrize("error_class", [GeminiDailyQuotaExceededError, GeminiMaxQuotaExhaustedError, GeminiServerUnavailableError])
@pytest.mark.parametrize("batch_size", [1, 2])
async def test_execute_batch_untyped_legacy_provider_failure_fails_closed_without_independent_fallback(error_class, batch_size, caplog):
    messages = [BufferedMessage(type="text", content="synthetic question", timestamp=111111.0 + index,
                               seller_id="a75fb482-5acc-4c21-9086-e093666814d1", sender_phone="212600000001",
                               message_id=f"synthetic-legacy-source-{index}")
                for index in range(batch_size)]
    private_error = "synthetic-provider-body-that-must-not-be-logged"
    with patch.object(chat_worker, "_upsert_conversation", AsyncMock(return_value={"status": "AI_HANDLING"})) as upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(chat_worker, "_log_customer_message_to_gateway", AsyncMock()), \
         patch("app.main.chat_with_agent", AsyncMock(side_effect=error_class(private_error))) as single, \
         patch("app.main.chat_with_agent_batch", AsyncMock(side_effect=error_class(private_error))) as batch, \
         patch.object(chat_worker, "_post", AsyncMock()) as post, \
         patch.object(chat_worker, "_sync_terminal_failure", AsyncMock()) as sync, \
         patch.object(chat_worker, "_send_managed_error_reply", AsyncMock()) as managed:
        await chat_worker._execute_batch([message.model_dump_json() for message in messages], deadline=time.time() + 10)
    assert single.await_count + batch.await_count == 1
    upsert.assert_awaited_once()
    sync.assert_awaited_once_with("a75fb482-5acc-4c21-9086-e093666814d1", "212600000001")
    post.assert_not_awaited()
    managed.assert_not_awaited()
    assert "AI_LEGACY_PROVIDER_FAILURE channel=WHATSAPP result=FAILED reason=UNTYPED_PROVIDER_EXCEPTION" in caplog.text
    assert private_error not in caplog.text

@pytest.mark.asyncio
async def test_execute_batch_inference_engine_error_moves_to_dlq_and_syncs_state():
    from app.main import InferenceEngineError
    msg = BufferedMessage(
        type="text",
        content="hello",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
        message_id="msg-inference-error",
    )
    raw_msgs = [msg.model_dump_json()]

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", side_effect=InferenceEngineError("Gemini failed", "ERR-TEST-123")) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis:

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = "custom instruction"
        mock_post.return_value = MagicMock(status_code=200)
        mock_redis.xadd = AsyncMock()

        await chat_worker._execute_batch(raw_msgs, deadline=time.time() + 10)

        # 1. Initial upsert (AI_HANDLING)
        # 2. Terminal failure upsert (REQUIRES_ATTENTION)
        assert mock_upsert.call_count == 2

        # Verify second upsert call details
        last_upsert_args = mock_upsert.call_args_list[-1].kwargs
        assert last_upsert_args["status"] == "REQUIRES_ATTENTION"
        assert "يتطلب تدخل بشري" in last_upsert_args["last_message"]

        # Verify DLQ write
        mock_redis.xadd.assert_called_once()
        dlq_payload = mock_redis.xadd.call_args.args[1]
        assert dlq_payload["correlation_id"] == "ERR-TEST-123"
        assert "Gemini failed" in dlq_payload["final_error"]


@pytest.mark.asyncio
async def test_sync_terminal_failure_falls_back_to_redis_on_http_error():
    from app.chat_worker import PENDING_SYNC_SET
    seller_id = "a75fb482-5acc-4c21-9086-e093666814d1"
    sender_phone = "212658957078"

    with patch.object(chat_worker, "_upsert_conversation", side_effect=Exception("Gateway Down")), \
         patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis:

        mock_redis.sadd = AsyncMock()

        await chat_worker._sync_terminal_failure(seller_id, sender_phone)

        mock_redis.sadd.assert_called_once()
        args = mock_redis.sadd.call_args.args
        assert args[0] == PENDING_SYNC_SET
        sync_data = json.loads(args[1])
        assert sync_data["seller_id"] == seller_id
        assert sync_data["status"] == "REQUIRES_ATTENTION"

@pytest.mark.asyncio
async def test_guardian_loop_replays_pending_syncs():
    from app.chat_worker import PENDING_SYNC_SET, GUARDIAN_SET
    sync_data = {
        "seller_id": "s1",
        "sender_phone": "p1",
        "last_message": "msg",
        "status": "REQUIRES_ATTENTION",
        "delta": 10
    }
    sync_json = json.dumps(sync_data)

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert:

        async def smembers_mock(key):
            if key == GUARDIAN_SET:
                return set()
            if key == PENDING_SYNC_SET:
                return {sync_json}
            return set()

        mock_redis.smembers = AsyncMock(side_effect=smembers_mock)
        mock_redis.srem = AsyncMock()
        mock_upsert.return_value = {"skipped": False}

        chat_worker._running = True

        sleep_count = 0
        async def mock_sleep(d):
            nonlocal sleep_count
            sleep_count += 1
            if sleep_count > 1:
                 raise asyncio.CancelledError()

        with patch("asyncio.sleep", new=mock_sleep):
            try:
                await chat_worker._guardian_loop()
            except asyncio.CancelledError:
                pass
            finally:
                chat_worker._running = False

        mock_upsert.assert_called_once()
        mock_redis.srem.assert_called_once_with(PENDING_SYNC_SET, sync_json)


@pytest.mark.asyncio
async def test_upsert_conversation_handles_204_seller_deleted():
    from app.chat_worker import UPSERT_SKIP_REASON_SELLER_DELETED

    mock_response = MagicMock()
    mock_response.status_code = 204
    mock_response.content = b""
    mock_response.raise_for_status = MagicMock()

    mock_client = AsyncMock()
    mock_client.put = AsyncMock(return_value=mock_response)
    mock_client.__aenter__ = AsyncMock(return_value=mock_client)
    mock_client.__aexit__ = AsyncMock(return_value=None)

    with patch("httpx.AsyncClient", return_value=mock_client):
        result = await chat_worker._upsert_conversation(
            seller_id="s1",
            sender_phone="212600000000",
            customer_name=None,
            last_message="hi",
            status="AI_HANDLING",
            delta=0,
        )

    assert result == {"skipped": True, "reason": UPSERT_SKIP_REASON_SELLER_DELETED}
    assert chat_worker._is_upsert_skipped(result)


@pytest.mark.asyncio
async def test_sync_terminal_failure_skips_pending_when_seller_deleted():
    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis:
        mock_upsert.return_value = {"skipped": True, "reason": "SELLER_DELETED"}
        mock_redis.sadd = AsyncMock()

        await chat_worker._sync_terminal_failure("s1", "212658957078")

        mock_redis.sadd.assert_not_called()


@pytest.mark.asyncio
async def test_guardian_drops_pending_sync_when_seller_deleted():
    from app.chat_worker import PENDING_SYNC_SET

    sync_data = {
        "seller_id": "s1",
        "sender_phone": "p1",
        "last_message": "msg",
        "status": "REQUIRES_ATTENTION",
        "delta": 10,
    }
    sync_json = json.dumps(sync_data)

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert:

        async def smembers_mock(key):
            if key == GUARDIAN_SET:
                return set()
            if key == PENDING_SYNC_SET:
                return {sync_json}
            return set()

        mock_redis.smembers = AsyncMock(side_effect=smembers_mock)
        mock_redis.srem = AsyncMock()
        mock_upsert.return_value = {"skipped": True, "reason": "SELLER_DELETED"}

        chat_worker._running = True
        sleep_count = 0

        async def mock_sleep(_d):
            nonlocal sleep_count
            sleep_count += 1
            if sleep_count > 1:
                raise asyncio.CancelledError()

        with patch("asyncio.sleep", new=mock_sleep):
            try:
                await chat_worker._guardian_loop()
            except asyncio.CancelledError:
                pass
            finally:
                chat_worker._running = False

        mock_upsert.assert_called_once()
        mock_redis.srem.assert_called_once_with(PENDING_SYNC_SET, sync_json)


def test_is_permanent_upsert_failure_detects_404():
    import httpx
    from app.chat_worker import ChatWorker

    request = httpx.Request("PUT", "http://gateway/upsert")
    response = httpx.Response(404, text="Seller not found", request=request)
    err = httpx.HTTPStatusError("not found", request=request, response=response)
    assert ChatWorker._is_permanent_upsert_failure(err) is True


def test_is_permanent_upsert_failure_transient_503():
    import httpx
    from app.chat_worker import ChatWorker

    request = httpx.Request("PUT", "http://gateway/upsert")
    response = httpx.Response(503, text="unavailable", request=request)
    err = httpx.HTTPStatusError("unavailable", request=request, response=response)
    assert ChatWorker._is_permanent_upsert_failure(err) is False


@pytest.mark.asyncio
async def test_guardian_drops_pending_sync_on_http_404():
    from app.chat_worker import PENDING_SYNC_SET
    import httpx

    sync_data = {
        "seller_id": "s1",
        "sender_phone": "p1",
        "last_message": "msg",
        "status": "REQUIRES_ATTENTION",
        "delta": 10,
        "retry_count": 0,
    }
    sync_json = json.dumps(sync_data)
    request = httpx.Request("PUT", "http://gateway/upsert")
    response = httpx.Response(404, text="Seller gone", request=request)
    http_err = httpx.HTTPStatusError("not found", request=request, response=response)

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert:
        mock_redis.srem = AsyncMock()
        mock_redis.sadd = AsyncMock()
        mock_upsert.side_effect = http_err

        await chat_worker._replay_pending_sync(sync_json)

        mock_redis.srem.assert_called_once_with(PENDING_SYNC_SET, sync_json)
        mock_redis.sadd.assert_not_called()


@pytest.mark.asyncio
async def test_guardian_schedules_retry_on_transient_failure():
    from app.chat_worker import PENDING_SYNC_SET

    sync_data = {
        "seller_id": "s1",
        "sender_phone": "p1",
        "last_message": "msg",
        "status": "REQUIRES_ATTENTION",
        "delta": 10,
        "retry_count": 0,
    }
    sync_json = json.dumps(sync_data)

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert:
        mock_redis.srem = AsyncMock()
        mock_redis.sadd = AsyncMock()
        mock_upsert.side_effect = RuntimeError("gateway timeout")

        await chat_worker._replay_pending_sync(sync_json)

        mock_redis.srem.assert_called_once_with(PENDING_SYNC_SET, sync_json)
        mock_redis.sadd.assert_called_once()
        new_payload = json.loads(mock_redis.sadd.call_args.args[1])
        assert new_payload["retry_count"] == 1


@pytest.mark.asyncio
async def test_guardian_gives_up_after_max_retries():
    from app.chat_worker import PENDING_SYNC_SET, MAX_PENDING_SYNC_RETRIES

    sync_data = {
        "seller_id": "s1",
        "sender_phone": "p1",
        "last_message": "msg",
        "status": "REQUIRES_ATTENTION",
        "delta": 10,
        "retry_count": MAX_PENDING_SYNC_RETRIES,
    }
    sync_json = json.dumps(sync_data)

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert:
        mock_redis.srem = AsyncMock()
        mock_redis.sadd = AsyncMock()
        mock_upsert.side_effect = RuntimeError("still down")

        await chat_worker._replay_pending_sync(sync_json)

        mock_redis.srem.assert_called_once_with(PENDING_SYNC_SET, sync_json)
        mock_redis.sadd.assert_not_called()


# ─────────────────────────────────────────────────────────────────────────────
# New tests: graceful media-download degradation (HTTP 404 vs other errors)
# ─────────────────────────────────────────────────────────────────────────────

@pytest.mark.asyncio
async def test_execute_batch_media_404_keeps_message_in_batch():
    """
    When the gateway returns HTTP 404 for a media download, the message should
    NOT be skipped.  It is forwarded to the AI pipeline as a text-only turn
    (audio_base64 / image_base64 remain None).  No fallback reply is sent.
    """
    import httpx

    msg = BufferedMessage(
        type="image",
        content="",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212600000000",
        message_id="msg-media-404",
        message_json='{"key": "abc"}',
    )
    raw_msgs = [msg.model_dump_json()]

    request = httpx.Request("POST", "http://api-gateway:8080/api/internal/chat/get-media")
    response = httpx.Response(404, text="Not Found", request=request)
    http_404_err = httpx.HTTPStatusError("404 Not Found", request=request, response=response)

    with patch("app.main.download_media_from_evolution", side_effect=http_404_err) as mock_dl, \
         patch.object(chat_worker, "_send_fallback_reply", new_callable=AsyncMock) as mock_fallback, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = ""
        mock_chat_agent.return_value = {"agent_reply": "AI response without attachment"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

    # Media download was attempted
    mock_dl.assert_called_once()

    # No fallback reply — 404 is a graceful downgrade, not a hard failure
    mock_fallback.assert_not_called()

    # AI was still called (message was NOT skipped from the batch)
    mock_chat_agent.assert_called_once()


@pytest.mark.asyncio
async def test_execute_batch_single_upsert_for_hot_lead():
    """
    P4 fix: When the incoming message is AI_HANDLING but the database conversation is already HOT_LEAD,
    the gateway preserves HOT_LEAD monotonically. The worker MUST NOT fire a redundant second upsert.
    """
    msg = BufferedMessage(
        type="text",
        content="ok merci",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d2",
        sender_phone="212600000001",
        message_id="msg-hot-lead",
        message_json='{"key": "xyz"}',
    )
    raw_msgs = [msg.model_dump_json()]

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"id": "c1", "status": "HOT_LEAD"}
        mock_prompt.return_value = ""
        mock_chat_agent.return_value = {"agent_reply": "Je vous en prie !"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

    # Exactly 1 upsert must be called, never 2
    assert mock_upsert.call_count == 1


@pytest.mark.asyncio
async def test_execute_batch_media_non_404_http_error_skips_message():
    """
    When the gateway returns a non-404 HTTP error (e.g. 500), the message MUST
    be skipped and a fallback reply sent to the user.  If the entire batch
    consists of such failures, execution aborts gracefully.
    """
    import httpx

    msg = BufferedMessage(
        type="audio",
        content="",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d2",
        sender_phone="212600000001",
        message_id="msg-media-error",
        message_json='{"key": "xyz"}',
    )
    raw_msgs = [msg.model_dump_json()]

    request = httpx.Request("POST", "http://api-gateway:8080/api/internal/chat/get-media")
    response = httpx.Response(500, text="Internal Server Error", request=request)
    http_500_err = httpx.HTTPStatusError("500 ISE", request=request, response=response)

    with patch("app.main.download_media_from_evolution", side_effect=http_500_err) as mock_dl, \
         patch.object(chat_worker, "_send_fallback_reply", new_callable=AsyncMock) as mock_fallback, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = ""
        mock_chat_agent.return_value = {"agent_reply": "some reply"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

    mock_dl.assert_called_once()

    # Fallback was sent because of the 500 error
    mock_fallback.assert_called_once_with("a75fb482-5acc-4c21-9086-e093666814d2", "212600000001", "audio", "msg-media-error")

    # AI was NOT called — all messages in the batch were skipped
    mock_chat_agent.assert_not_called()


@pytest.mark.asyncio
async def test_execute_batch_mixed_404_and_text_continues_ai():
    """
    A mixed batch: one image message returning 404 + one text message.
    The text message must still reach the AI; the image turn stays in the batch
    without a binary attachment (graceful downgrade).
    """
    import httpx

    img_msg = BufferedMessage(
        type="image",
        content="",
        timestamp=111110.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d3",
        sender_phone="212600000002",
        message_id="msg-mixed-image",
        message_json='{"key": "img"}',
    )
    txt_msg = BufferedMessage(
        type="text",
        content="كيداير",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d3",
        sender_phone="212600000002",
        message_id="msg-mixed-text",
    )
    raw_msgs = [img_msg.model_dump_json(), txt_msg.model_dump_json()]

    request = httpx.Request("POST", "http://api-gateway:8080/api/internal/chat/get-media")
    response = httpx.Response(404, text="Not Found", request=request)
    http_404_err = httpx.HTTPStatusError("404", request=request, response=response)

    with patch("app.main.download_media_from_evolution", side_effect=http_404_err), \
         patch.object(chat_worker, "_send_fallback_reply", new_callable=AsyncMock) as mock_fallback, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent_batch", new_callable=AsyncMock) as mock_batch, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = ""
        mock_batch.return_value = {"agent_reply": "مرحبا"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

    # No fallback sent — 404 is graceful, not a hard skip
    mock_fallback.assert_not_called()

    # AI batch call was made and received BOTH messages (neither skipped)
    mock_batch.assert_called_once()
    batch_messages = mock_batch.call_args.kwargs["messages"]
    assert len(batch_messages) == 2


@pytest.mark.asyncio
async def test_execute_batch_mock_delivery_mode_does_not_suppress_dispatch():
    """
    Even when MOCK_DELIVERY_MODE is configured in the environment, the worker should NOT
    short-circuit outbound HTTP dispatch to the Gateway. Instead, it must execute fully,
    allowing the database persistence state machine to record the message.
    """
    msg = BufferedMessage(
        type="text",
        content="hello",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212600000000",
        message_id="msg-mock-delivery",
    )
    raw_msgs = [msg.model_dump_json()]

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = ""
        mock_chat_agent.return_value = {"agent_reply": "Mocked response"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

    # _upsert_conversation is still called
    mock_upsert.assert_called_once()
    
    # chat_with_agent is still called
    mock_chat_agent.assert_called_once()
    
    # Both log-message and send-reply should be called to allow full persistence execution
    assert mock_post.call_count == 2
    logged_urls = [call.args[0] for call in mock_post.call_args_list]
    assert any("log-message" in url for url in logged_urls)
    assert any("send-reply" in url for url in logged_urls)


@pytest.mark.asyncio
async def test_fallback_and_error_replies_not_suppressed():
    with patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert:
        mock_post.return_value = MagicMock(status_code=200)
        mock_upsert.return_value = {}
         
        await chat_worker._send_managed_error_reply("a75fb482-5acc-4c21-9086-e093666814d1", "212600000000")
        await chat_worker._send_fallback_reply("a75fb482-5acc-4c21-9086-e093666814d1", "212600000000", "audio")
        
        # fallback and error replies must hit the network to ensure persistency
        assert mock_post.call_count >= 2


@pytest.mark.asyncio
async def test_execute_batch_media_url_dispatch():
    msg = BufferedMessage(
        type="text",
        content="وريني تصويرة",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
        message_id="msg-media-url",
        customer_name="John Doe"
    )
    raw_msgs = [msg.model_dump_json()]

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = "custom instruction"
        mock_chat_agent.return_value = {
            "agent_reply": "هاهي الصورة ديال السروال",
            "media_url": "https://images.unsplash.com/photo-pants.jpg",
            "media_type": "image",
        }
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

        mock_upsert.assert_called_once()
        mock_chat_agent.assert_called_once()
        assert mock_post.call_count == 2
        
        # Verify the send-reply call payload
        send_reply_call = [call for call in mock_post.call_args_list if "send-reply" in call.args[0]][0]
        json_payload = send_reply_call.kwargs.get("json")
        assert json_payload["sellerId"] == "a75fb482-5acc-4c21-9086-e093666814d1"
        assert json_payload["phone"] == "212658957078"
        assert json_payload["agentReply"] == "هاهي الصورة ديال السروال"
        assert json_payload["mediaUrl"] == "https://images.unsplash.com/photo-pants.jpg"
        assert json_payload["mediaType"] == "image"


@pytest.mark.asyncio
async def test_internal_auth_header_injection_in_chat_worker(monkeypatch):
    from app.chat_worker import _inject_internal_auth_headers, get_gateway_internal_headers

    monkeypatch.setenv("SMARTTIJARA_INTERNAL_API_SECRET", "synthetic-header-injection-test")
    headers = get_gateway_internal_headers()
    assert "X-SmartTijara-Internal-Secret" in headers
    assert headers["X-SmartTijara-Internal-Secret"] == "synthetic-header-injection-test"

    # Gateway internal endpoint
    kwargs = _inject_internal_auth_headers("http://api-gateway:8080/api/internal/chat/log-message", {})
    assert "headers" in kwargs
    assert kwargs["headers"]["X-SmartTijara-Internal-Secret"] == headers["X-SmartTijara-Internal-Secret"]

    # Gateway notify-seller endpoint
    kwargs2 = _inject_internal_auth_headers("http://api-gateway:8080/api/webhook/notify-seller", {"headers": {"Content-Type": "application/json"}})
    assert kwargs2["headers"]["Content-Type"] == "application/json"
    assert kwargs2["headers"]["X-SmartTijara-Internal-Secret"] == headers["X-SmartTijara-Internal-Secret"]

    # Non-gateway endpoint (e.g. Evolution API) should not receive the internal header
    kwargs3 = _inject_internal_auth_headers("http://evolution:8080/instance/restart", {})
    assert "headers" not in kwargs3 or "X-SmartTijara-Internal-Secret" not in kwargs3.get("headers", {})


@pytest.mark.asyncio
async def test_chat_worker_post_injects_internal_header_to_gateway():
    from app.chat_worker import ChatWorker
    worker = ChatWorker()

    with patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post:
        mock_post.return_value = MagicMock(status_code=200)
        await worker._post("http://api-gateway:8080/api/internal/chat/log-message", json={"test": "data"})

        mock_post.assert_called_once()
        call_kwargs = mock_post.call_args.kwargs
        assert "headers" in call_kwargs
        assert "X-SmartTijara-Internal-Secret" in call_kwargs["headers"]


@pytest.mark.asyncio
async def test_main_http_post_injects_internal_header_to_gateway():
    from app.main import http_post, _inject_internal_auth_headers

    with patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post:
        mock_post.return_value = MagicMock(status_code=200)
        await http_post("http://api-gateway:8080/api/internal/conversations/upsert", json={"test": "data"})

        mock_post.assert_called_once()
        call_kwargs = mock_post.call_args.kwargs
        assert "headers" in call_kwargs
        assert "X-SmartTijara-Internal-Secret" in call_kwargs["headers"]


@pytest.mark.asyncio
async def test_execute_batch_forwards_latest_message_id_as_source_message_id():
    msg1 = BufferedMessage(
        type="text",
        content="first question",
        timestamp=100000.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
        message_id="msg-wa-first-111"
    )
    msg2 = BufferedMessage(
        type="text",
        content="second question",
        timestamp=100005.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
        message_id="msg-wa-latest-222"
    )
    raw_msgs = [msg1.model_dump_json(), msg2.model_dump_json()]

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent_batch", new_callable=AsyncMock) as mock_chat_batch, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = ""
        mock_chat_batch.return_value = {"agent_reply": "Jawaban"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

        mock_chat_batch.assert_called_once()
        send_reply_calls = [call for call in mock_post.call_args_list if "send-reply" in call.args[0]]
        assert len(send_reply_calls) == 1
        payload = send_reply_calls[0].kwargs.get("json")
        assert payload["sourceMessageId"] == "msg-wa-latest-222"
        assert payload["sellerId"] == "a75fb482-5acc-4c21-9086-e093666814d1"
        assert payload["phone"] == "212658957078"


def test_submit_order_tool_schema_uses_delivery_identity_fields():
    from app.main import submit_order_tool, get_system_prompt

    declarations = submit_order_tool.function_declarations
    assert len(declarations) == 1
    submit_decl = declarations[0]
    assert submit_decl.name == "submit_order"

    props = submit_decl.parameters.properties
    assert "delivery_name" in props
    assert "delivery_phone" in props
    assert "city" in props
    assert "address" in props
    assert "product_name" in props
    assert "product_id" in props
    assert "items" in props

    required = submit_decl.parameters.required
    assert "delivery_name" in required
    assert "delivery_phone" in required
    assert "city" in required
    assert "address" in required

    prompt = get_system_prompt("Test Store")
    assert "phone" in prompt or "رقم الهاتف" in prompt or "نمرة التليفون" in prompt


@pytest.mark.asyncio
async def test_xautoclaim_recovers_orphaned_pel_messages():
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_process_messages", new_callable=AsyncMock) as mock_proc:
        mock_redis.xautoclaim = AsyncMock(return_value=["0-0", [("msg-pel-1", {"sellerId": "s1", "messageText": "hi"})], []])

        await chat_worker._claim_stale_messages()

        mock_redis.xautoclaim.assert_awaited_once_with(
            name=STREAM_KEY,
            groupname=GROUP_NAME,
            consumername=chat_worker.CONSUMER_NAME if hasattr(chat_worker, "CONSUMER_NAME") else ANY,
            min_idle_time=60000,
            start_id="0-0",
            count=10,
        )
        mock_proc.assert_awaited_once()


@pytest.mark.asyncio
@pytest.mark.parametrize("batch_size", [1, 2])
async def test_execute_batch_whole_worker_timeout_fails_closed_without_notice_and_records_dlq(batch_size, caplog):
    raw_msgs = [json.dumps({"seller_id": "a75fb482-5acc-4c21-9086-e093666814d1",
                            "sender_phone": "212600000001", "type": "text", "content": "Synthetic question",
                            "timestamp": time.time() + index, "message_id": f"synthetic-timeout-{index}"})
                for index in range(batch_size)]
    private_diagnostic = "synthetic-timeout-detail-not-for-logging"
    with patch("app.main.chat_with_agent", AsyncMock(side_effect=asyncio.TimeoutError(private_diagnostic))) as single, \
         patch("app.main.chat_with_agent_batch", AsyncMock(side_effect=asyncio.TimeoutError(private_diagnostic))) as batch, \
         patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_post", new_callable=AsyncMock) as post, \
         patch.object(chat_worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch.object(chat_worker, "_upsert_conversation", AsyncMock(return_value={"status": "AI_HANDLING"})), \
         patch.object(chat_worker, "_log_customer_message_to_gateway", AsyncMock()), \
         patch.object(chat_worker, "_send_managed_error_reply", AsyncMock()) as managed, \
         patch.object(chat_worker, "_sync_terminal_failure", AsyncMock()) as sync:
        mock_redis.xadd = AsyncMock()
        await chat_worker._execute_batch(raw_msgs)
    assert single.await_count + batch.await_count == 1
    post.assert_not_awaited()
    managed.assert_not_awaited()
    mock_redis.xadd.assert_awaited_once()
    dlq_args = mock_redis.xadd.call_args
    assert dlq_args.args[0] == "chat:dead"
    assert dlq_args.args[1]["final_error"] == "WORKER_DEADLINE_EXCEEDED"
    assert dlq_args.args[1]["batch_size"] == str(batch_size)
    sync.assert_awaited_once_with("a75fb482-5acc-4c21-9086-e093666814d1", "212600000001")
    assert "AI_WORKER_FAILURE channel=WHATSAPP result=FAILED reason=WORKER_DEADLINE_EXCEEDED" in caplog.text
    assert private_diagnostic not in caplog.text


def test_arabic_unicode_escape_mojibake_immunity():
    from app.main import parse_agent_reply

    # Mixed Arabic UTF-8 and unicode escape sequences
    raw = '{"reply_text": "مرحبا! عندنا \\u062d\\u0627\\u0633\\u0648\\u0628 15.6 بوصة ممتاز.", "product_id": "p1"}'
    text, pid, url, m_type = parse_agent_reply(raw)
    assert "مرحبا!" in text
    assert "حاسوب" in text
    assert "بوصة" in text
    assert pid == "p1"


@pytest.mark.asyncio
async def test_fetch_custom_prompt_preserves_max_discount_percent_from_gateway():
    mock_resp = MagicMock()
    mock_resp.raise_for_status = MagicMock()
    mock_resp.json.return_value = {
        "customPrompt": "Livraison gratuite sur Casablanca.",
        "maxDiscountPercent": 20,
    }
    with patch.object(chat_worker, "_get", AsyncMock(return_value=mock_resp)):
        prompt = await chat_worker._fetch_custom_prompt("a75fb482-5acc-4c21-9086-e093666814d1")
    assert "Livraison gratuite sur Casablanca." in prompt
    assert "[MAX_DISCOUNT_PERCENT: 20%]" in prompt

