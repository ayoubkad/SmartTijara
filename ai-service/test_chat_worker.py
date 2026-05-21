import asyncio
import pytest
from unittest.mock import AsyncMock, patch, MagicMock
from app.chat_worker import chat_worker, STREAM_KEY, GROUP_NAME

@pytest.mark.asyncio
async def test_chat_worker_deduplication():
    # 1. Prepare test data
    msg_id_1 = "111111111-0"
    msg_id_2 = "222222222-0"
    
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-123"
    }

    # Clean up any leftover keys in Redis before starting
    dedup_key = f"chat:processed:unique-whatsapp-message-id-123"
    await chat_worker.redis.delete(dedup_key)

    # 2. Mock external dependencies to avoid actual network/Gemini calls
    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post:
         
        # Set up mock returns
        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_chat_agent.return_value = {"agent_reply": "Bonjour"}
        
        # Configure mock_redis to mimic Redis set (returns True first time, False second time)
        mock_redis.set = AsyncMock(side_effect=[True, False])
        mock_redis.xack = AsyncMock()

        # 3. Call first time (should process and request Gemini)
        await chat_worker._process_single_message(msg_id_1, data)
        
        # Verify it attempted to lock in Redis
        mock_redis.set.assert_called_once_with(dedup_key, "1", ex=3600, nx=True)
        # Verify it proceeded to call agent and Spring Boot
        mock_chat_agent.assert_called_once()
        mock_post.assert_called_once()
        # Verify it ACKed the stream message
        mock_redis.xack.assert_called_once_with(STREAM_KEY, GROUP_NAME, msg_id_1)

        # 4. Reset mocks for second call
        mock_chat_agent.reset_mock()
        mock_post.reset_mock()
        mock_redis.xack.reset_mock()

        # 5. Call second time (should be recognized as duplicate and skipped)
        await chat_worker._process_single_message(msg_id_2, data)
        
        # Verify it checked Redis set again (returns False as configured in side_effect)
        assert mock_redis.set.call_count == 2
        # Verify it did NOT call agent or Spring Boot
        mock_chat_agent.assert_not_called()
        mock_post.assert_not_called()
        # Verify it performed an instant ACK on the duplicate message
        mock_redis.xack.assert_called_once_with(STREAM_KEY, GROUP_NAME, msg_id_2)


@pytest.mark.asyncio
async def test_chat_worker_deduplication_cleared_on_failure():
    msg_id = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-abc"
    }
    dedup_key = f"chat:processed:unique-whatsapp-message-id-abc"

    with patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis:
        mock_redis.delete = AsyncMock()
        mock_redis.xadd = AsyncMock()
        mock_redis.xack = AsyncMock()

        # Call failure handler directly
        await chat_worker._handle_failure(msg_id, data, "Some Gemini Timeout Error")

        # Verify that it deleted the dedup key from Redis
        mock_redis.delete.assert_called_once_with(dedup_key)
        # Verify it handles the retry stream logic correctly
        mock_redis.xadd.assert_called_once()
        mock_redis.xack.assert_called_once_with(STREAM_KEY, GROUP_NAME, msg_id)


@pytest.mark.asyncio
async def test_chat_worker_deduplication_redis_exception_fallback():
    msg_id = "111111111-0"
    data = {
        "sellerId": "a75fb482-5acc-4c21-9086-e093666814d1",
        "senderPhone": "212658957078",
        "messageType": "text",
        "messageText": "Hello",
        "messageId": "unique-whatsapp-message-id-999"
    }

    with patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock) as mock_upsert, \
         patch.object(chat_worker, "redis", new_callable=MagicMock) as mock_redis, \
         patch("app.main.chat_with_agent", new_callable=AsyncMock) as mock_chat_agent, \
         patch("httpx.AsyncClient.post", new_callable=AsyncMock) as mock_post:
         
        mock_upsert.return_value = {"status": "AI_HANDLING"}
        mock_chat_agent.return_value = {"agent_reply": "Hello back"}
        
        # Simulate Redis raising a connection error
        mock_redis.set = AsyncMock(side_effect=Exception("Redis connection lost"))
        mock_redis.xack = AsyncMock()

        # Should NOT raise an exception and should proceed to process as a fallback
        await chat_worker._process_single_message(msg_id, data)

        # Verify it attempted to set Redis key and hit exception
        mock_redis.set.assert_called_once()
        # Verify it still called Gemini and Spring Boot
        mock_chat_agent.assert_called_once()
        mock_post.assert_called_once()
        # Verify ACK was sent at the end of successful processing
        mock_redis.xack.assert_called_once_with(STREAM_KEY, GROUP_NAME, msg_id)
