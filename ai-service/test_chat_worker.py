import asyncio
import pytest
import time
import json
from unittest.mock import AsyncMock, patch, MagicMock, ANY
from app.chat_worker import chat_worker, STREAM_KEY, GROUP_NAME, GUARDIAN_SET, MESSAGE_BUFFER_MAX_SIZE, CHAT_LOCK_TIMEOUT_SECONDS
from app.main import BufferedMessage, GeminiMaxQuotaExhaustedError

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
        mock_redis.set.assert_called_once()
        mock_spawn.assert_called_once()


@pytest.mark.asyncio
async def test_chat_worker_force_flush_on_max_size(mock_redis_lock):
    msg_id = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-123"
    }

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch:

        mock_redis.set = AsyncMock(return_value=True)
        # First call is LUA_BUFFER_ADD, second (inside _run_locked_pipeline) is LUA_ATOMIC_FLUSH
        mock_redis.eval = AsyncMock(side_effect=[MESSAGE_BUFFER_MAX_SIZE, ["msg1"]])
        mock_redis.xack = AsyncMock()

        await chat_worker._process_single_message(msg_id, data)

        # Assert lock was called with user-scoped key
        assert any(call.args[0] == f"lock:chat:{data['sellerId']}:{data['senderPhone']}" for call in mock_redis.set.call_args_list)
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)


@pytest.mark.asyncio
async def test_debounce_task_phase1_exit():
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        mock_redis.lrange = AsyncMock(return_value=[])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "ts1")

        mock_redis.lrange.assert_called_once()
        assert not any(call.args[0].startswith("lock:chat") for call in mock_redis.set.call_args_list)


@pytest.mark.asyncio
async def test_debounce_task_phase1_burst_confirmed(mock_redis_lock):
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        
        mock_redis.lrange = AsyncMock(return_value=["msg1", "msg2"])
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
        
        mock_redis.lrange = AsyncMock(return_value=["msg1"])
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
        mock_chat_agent.return_value = {"agent_reply": "response"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

        mock_upsert.assert_called_once()
        mock_chat_agent.assert_called_once()
        assert mock_post.call_count == 2 # log-message and send-reply

@pytest.mark.asyncio
async def test_execute_batch_managed_fallback_on_quota_exhausted():
    msg = BufferedMessage(
        type="text",
        content="hello",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
    )
    raw_msgs = [msg.model_dump_json()]

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", side_effect=GeminiMaxQuotaExhaustedError("Quota hit")) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post, \
         patch.object(chat_worker, "redis", new_callable=MagicMock):

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = "custom instruction"
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs, deadline=time.time() + 10)

        mock_upsert.assert_called_once()
        mock_chat_agent.assert_called_once()
        
        # Verify Managed Fallback reply was sent
        # Call 1: log-message
        # Call 2: send-reply (fallback)
        assert mock_post.call_count == 2
        last_call_json = mock_post.call_args_list[-1].kwargs.get("json")
        assert "سأجيبك بعد لحظات قليلة" in last_call_json["agentReply"]

@pytest.mark.asyncio
async def test_execute_batch_inference_engine_error_moves_to_dlq_and_syncs_state():
    from app.main import InferenceEngineError
    msg = BufferedMessage(
        type="text",
        content="hello",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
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
