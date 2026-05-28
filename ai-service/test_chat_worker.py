import asyncio
import pytest
import time
from unittest.mock import AsyncMock, patch, MagicMock, ANY
from app.chat_worker import chat_worker, STREAM_KEY, GROUP_NAME, GUARDIAN_SET, MESSAGE_BUFFER_MAX_SIZE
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

        mock_redis.lock.return_value = mock_redis_lock
        # First call is LUA_BUFFER_ADD, second (inside _run_locked_pipeline) is LUA_ATOMIC_FLUSH
        mock_redis.eval = AsyncMock(side_effect=[MESSAGE_BUFFER_MAX_SIZE, ["msg1"]])
        mock_redis.xack = AsyncMock()

        await chat_worker._process_single_message(msg_id, data)

        # Assert lock was called with user-scoped key
        mock_redis.lock.assert_called_once_with(
            f"lock:chat:{data['sellerId']}:{data['senderPhone']}", 
            timeout=60, 
            sleep=1.0
        )
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)


@pytest.mark.asyncio
async def test_debounce_task_phase1_exit():
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        mock_redis.lrange = AsyncMock(return_value=[])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "ts1")

        mock_redis.lrange.assert_called_once()
        mock_redis.lock.assert_not_called()


@pytest.mark.asyncio
async def test_debounce_task_phase1_burst_confirmed(mock_redis_lock):
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        
        mock_redis.lrange = AsyncMock(return_value=["msg1", "msg2"])
        mock_redis.lock.return_value = mock_redis_lock
        mock_redis.eval = AsyncMock(return_value=["msg1", "msg2"])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "ts1")

        mock_redis.lock.assert_called_once_with("lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078", timeout=60, sleep=1.0)
        mock_execute_batch.assert_called_once_with(["msg1", "msg2"], deadline=ANY)


@pytest.mark.asyncio
async def test_debounce_task_phase2_flush(mock_redis_lock):
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        
        mock_redis.lrange = AsyncMock(return_value=["msg1"])
        mock_redis.lock.return_value = mock_redis_lock
        mock_redis.eval = AsyncMock(return_value=["msg1"])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "ts1")

        mock_redis.lock.assert_called_once_with("lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078", timeout=60, sleep=1.0)
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)


@pytest.mark.asyncio
async def test_buffer_guardian_flushes_orphans(mock_redis_lock):
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch:

        mock_redis.smembers = AsyncMock(return_value={"buffer:a75fb482-5acc-4c21-9086-e093666814d1:212658957078"})
        mock_redis.exists = AsyncMock(side_effect=[True, False]) # buffer exists, timer doesn't
        mock_redis.lock.return_value = mock_redis_lock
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

        mock_redis.lock.assert_called_once_with("lock:chat:a75fb482-5acc-4c21-9086-e093666814d1:212658957078", timeout=60, sleep=1.0)
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)


@pytest.mark.asyncio
async def test_run_locked_pipeline_acquires_lock(mock_redis_lock):
    seller_id = "a75fb482-5acc-4c21-9086-e093666814d1"
    user_id = "212658957078"
    expected_ts = "123456.0"
    
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch:
        
        mock_redis.lock.return_value = mock_redis_lock
        mock_redis.eval = AsyncMock(return_value=["msg1"])
        
        await chat_worker._run_locked_pipeline(seller_id, user_id, expected_ts)
        
        mock_redis.lock.assert_called_once_with(f"lock:chat:{seller_id}:{user_id}", timeout=60, sleep=1.0)
        mock_redis_lock.__aenter__.assert_called_once()
        mock_execute_batch.assert_called_once_with(["msg1"], deadline=ANY)
        mock_redis_lock.__aexit__.assert_called_once()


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
