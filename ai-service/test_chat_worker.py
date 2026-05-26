import asyncio
import pytest
from unittest.mock import AsyncMock, patch, MagicMock
from app.chat_worker import chat_worker, STREAM_KEY, GROUP_NAME, GUARDIAN_SET, MESSAGE_BUFFER_MAX_SIZE
from app.main import BufferedMessage

@pytest.mark.asyncio
async def test_chat_worker_deduplication_via_lua():
    # 1. Prepare test data
    msg_id_1 = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-123"
    }

    # 2. Mock redis.eval to return -1 (duplicate)
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis:
        mock_redis.eval = AsyncMock(return_value=-1)
        mock_redis.xack = AsyncMock()

        await chat_worker._process_single_message(msg_id_1, data)

        # Verify LUA_BUFFER_ADD was called
        mock_redis.eval.assert_called_once()
        # Verify it XACKed and skipped further processing
        mock_redis.xack.assert_called_once_with(STREAM_KEY, GROUP_NAME, msg_id_1)


@pytest.mark.asyncio
async def test_chat_worker_buffer_addition_and_timer():
    # 1. Prepare test data
    msg_id_1 = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-123"
    }

    # 2. Mock redis eval to return 1 (not duplicate, buffer size 1), set to return True (timer acquired)
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_debounce_task", new_callable=AsyncMock) as mock_debounce:
        mock_redis.eval = AsyncMock(return_value=1)
        mock_redis.set = AsyncMock(return_value=True)
        mock_redis.xack = AsyncMock()

        await chat_worker._process_single_message(msg_id_1, data)

        # Verify XACK was called immediately
        mock_redis.xack.assert_called_once_with(STREAM_KEY, GROUP_NAME, msg_id_1)
        # Verify timer was set
        mock_redis.set.assert_called_once()
        # Verify _debounce_task was spawned
        mock_debounce.assert_called_once()


@pytest.mark.asyncio
async def test_chat_worker_force_flush_on_max_size():
    msg_id = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-123"
    }

    # Mock LUA_BUFFER_ADD to return MESSAGE_BUFFER_MAX_SIZE (e.g. 5)
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch:

        # eval returns 5 (max size reached) on first call (LUA_BUFFER_ADD), and returns list of raw messages on second call (LUA_ATOMIC_FLUSH)
        mock_redis.eval = AsyncMock(side_effect=[MESSAGE_BUFFER_MAX_SIZE, ["raw_msg_1", "raw_msg_2"]])
        mock_redis.xack = AsyncMock()

        await chat_worker._process_single_message(msg_id, data)

        # Verify both eval calls happened
        assert mock_redis.eval.call_count == 2
        # Verify execute_batch was called
        mock_execute_batch.assert_called_once_with(["raw_msg_1", "raw_msg_2"])
        # Verify we didn't try to set a timer
        mock_redis.set.assert_not_called()


@pytest.mark.asyncio
async def test_debounce_task_phase1_exit():
    # If the non-destructive LRANGE is empty, exit silently
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        mock_redis.lrange = AsyncMock(return_value=[])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "111111111.0")

        mock_redis.lrange.assert_called_once()
        mock_redis.eval.assert_not_called()
        mock_execute_batch.assert_not_called()


@pytest.mark.asyncio
async def test_debounce_task_phase1_burst_confirmed():
    # If LRANGE returns >= 2 messages, force flush immediately
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        mock_redis.lrange = AsyncMock(return_value=["msg1", "msg2"])
        mock_redis.eval = AsyncMock(return_value=["msg1", "msg2"])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "111111111.0")

        mock_redis.lrange.assert_called_once()
        mock_redis.eval.assert_called_once()  # LUA_ATOMIC_FLUSH called with ""
        mock_execute_batch.assert_called_once_with(["msg1", "msg2"])


@pytest.mark.asyncio
async def test_debounce_task_phase2_flush():
    # If LRANGE returns 1 message, wait for Phase 2 and then atomic flush
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch, \
         patch("asyncio.sleep", new_callable=AsyncMock):
        mock_redis.lrange = AsyncMock(return_value=["msg1"])
        mock_redis.eval = AsyncMock(return_value=["msg1"])

        await chat_worker._debounce_task("a75fb482-5acc-4c21-9086-e093666814d1", "212658957078", "111111111.0")

        mock_redis.lrange.assert_called_once()
        mock_redis.eval.assert_called_once()  # LUA_ATOMIC_FLUSH called with ts
        mock_execute_batch.assert_called_once_with(["msg1"])


@pytest.mark.asyncio
async def test_buffer_guardian_flushes_orphans():
    # Guardian loop runs, finds orphaned buffer (buffer exists but timer doesn't)
    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch.object(chat_worker, "_execute_batch", new_callable=AsyncMock) as mock_execute_batch:

        mock_redis.smembers = AsyncMock(return_value={"buffer:a75fb482-5acc-4c21-9086-e093666814d1:212658957078"})
        mock_redis.exists = AsyncMock(side_effect=[True, False])  # buffer key exists, timer key doesn't
        mock_redis.eval = AsyncMock(return_value=["orphaned_msg"])

        # Run guardian loop for one iteration by checking asyncio.sleep calls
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

        # Verify exists checks were done
        assert mock_redis.exists.call_count == 2
        # Verify LUA_ATOMIC_FLUSH was evaluated
        mock_redis.eval.assert_called_once()
        # Verify batch was executed
        mock_execute_batch.assert_called_once_with(["orphaned_msg"])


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
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post:

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = "custom instruction"
        mock_chat_agent.return_value = {"agent_reply": "response"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

        mock_upsert.assert_called_once()
        mock_prompt.assert_called_once()
        mock_chat_agent.assert_called_once()
        
        # Verify 2 HTTP POST requests: 1 for log-message, 1 for send-reply
        assert mock_post.call_count == 2
        assert "log-message" in mock_post.call_args_list[0][0][0]
        assert "send-reply" in mock_post.call_args_list[1][0][0]


@pytest.mark.asyncio
async def test_execute_batch_uses_batch_agent_for_multiple_messages():
    first_msg = BufferedMessage(
        type="text",
        content="hello",
        timestamp=111111.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
    )
    second_msg = BufferedMessage(
        type="text",
        content="price please",
        timestamp=111112.0,
        seller_id="a75fb482-5acc-4c21-9086-e093666814d1",
        sender_phone="212658957078",
    )
    raw_msgs = [first_msg.model_dump_json(), second_msg.model_dump_json()]

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock) as mock_prompt, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("app.main.chat_with_agent_batch", new_callable=AsyncMock) as mock_chat_agent_batch, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post:

        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_prompt.return_value = "custom instruction"
        mock_chat_agent_batch.return_value = {"agent_reply": "combined response"}
        mock_post.return_value = MagicMock(status_code=200)

        await chat_worker._execute_batch(raw_msgs)

        mock_upsert.assert_called_once()
        mock_prompt.assert_called_once()
        mock_chat_agent.assert_not_called()
        mock_chat_agent_batch.assert_called_once()
        
        # Verify 3 HTTP POST requests: 2 for log-message, 1 for send-reply
        assert mock_post.call_count == 3
        assert "log-message" in mock_post.call_args_list[0][0][0]
        assert "log-message" in mock_post.call_args_list[1][0][0]
        assert "send-reply" in mock_post.call_args_list[2][0][0]
