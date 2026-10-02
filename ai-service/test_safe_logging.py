"""Provider and internal failures retain useful diagnostics without credentials."""
import logging
import time
from unittest.mock import AsyncMock, MagicMock, patch

import httpx
import pytest
from fastapi import Request

from app.chat_worker import chat_worker
from app.langfuse_tracing import exit_langfuse_observation
from app.main import (
    BufferedMessage,
    ChatRequest,
    GeminiMaxQuotaExhaustedError,
    InferenceEngineError,
    alert_human_intervention,
    call_gemini_with_retry,
    chat_with_agent,
    chat_with_agent_batch,
    inference_engine_error_handler,
    submit_order_to_gateway,
    validate_media_url_against_products,
)
from app.worker import ingestion_worker


# Deliberately synthetic; never load deployment credentials into test output.
CREDENTIAL_MARKER = "synthetic-secret-DO-NOT-LOG-42"
PROVIDER_DETAIL = "private-provider-diagnostic"
FAILURE_MESSAGE = f"{PROVIDER_DETAIL} https://provider.invalid/fail?api_key={CREDENTIAL_MARKER}"
SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"


def assert_safe_logs(caplog):
    rendered = "\n".join(logging.Formatter().format(record) for record in caplog.records)
    assert CREDENTIAL_MARKER not in rendered
    assert PROVIDER_DETAIL not in rendered
    assert not any(record.exc_info for record in caplog.records if record.name.startswith("app."))


def gateway_failure():
    request = httpx.Request("POST", f"http://gateway.invalid/api/internal/orders?secret={CREDENTIAL_MARKER}")
    response = httpx.Response(502, request=request, text=FAILURE_MESSAGE)
    return httpx.HTTPStatusError(FAILURE_MESSAGE, request=request, response=response)


@pytest.mark.parametrize("failure", [gateway_failure(), httpx.ConnectError(FAILURE_MESSAGE)])
async def test_order_failure_keeps_generic_reply_and_safe_diagnostics(caplog, failure):
    caplog.set_level(logging.INFO)
    with patch("app.main.http_post", new_callable=AsyncMock, side_effect=failure):
        reply = await submit_order_to_gateway(
            seller_id=SELLER_ID, conversation_id="conv-safe", user_id="212600000000",
            delivery_name="Test", delivery_phone="0600000000", city="Casablanca", address="Test",
            product_name="Test product", target_product_id="product-safe", quantity=1,
            message_id="message-safe",
        )
    assert reply == "عذراً، وقع مشكل في تسجيل الطلب. حاول مرة أخرى."
    assert "Failed to submit order" in caplog.text
    assert type(failure).__name__ in caplog.text
    assert_safe_logs(caplog)


async def test_escalation_failure_does_not_log_gateway_body_or_url(caplog):
    caplog.set_level(logging.INFO)
    with patch("app.main.http_post", new_callable=AsyncMock, side_effect=gateway_failure()):
        await alert_human_intervention(SELLER_ID, "212600000000", "ERR-SAFE", "RuntimeError")
    assert "status=502" in caplog.text
    assert "ERR-SAFE" in caplog.text
    assert_safe_logs(caplog)


async def test_escalation_logs_only_known_ignored_reason_codes(caplog):
    caplog.set_level(logging.INFO)
    request = httpx.Request("POST", "http://gateway.invalid/api/internal/conversations/escalate")
    response = httpx.Response(200, request=request, json={"outcome": "IGNORED", "reason": FAILURE_MESSAGE})
    with patch("app.main.http_post", new_callable=AsyncMock, return_value=response):
        await alert_human_intervention(SELLER_ID, "212600000000", "ERR-SAFE", "RuntimeError")
    assert "acknowledged but not applied" in caplog.text
    assert "reason=unknown" in caplog.text
    assert_safe_logs(caplog)


async def test_backup_failure_keeps_quota_boundary_without_raw_diagnostics(caplog, monkeypatch):
    caplog.set_level(logging.INFO)
    monkeypatch.setenv("BACKUP_LLM_URL", "https://provider.invalid/v1/completions")
    monkeypatch.setenv("MOCK_DELIVERY_MODE", "false")
    with patch("app.main.call_backup_llm", new_callable=AsyncMock, side_effect=httpx.ConnectError(FAILURE_MESSAGE)), \
         patch("app.main.get_langfuse", return_value=None):
        with pytest.raises(GeminiMaxQuotaExhaustedError):
            await call_gemini_with_retry([], MagicMock(), deadline=time.time() - 1)
    assert "Backup LLM fallback failed" in caplog.text
    assert "ConnectError" in caplog.text
    assert_safe_logs(caplog)


@pytest.mark.parametrize("batch", [False, True])
async def test_inference_failure_keeps_escalation_and_generic_response_without_provider_detail(caplog, batch):
    caplog.set_level(logging.INFO)
    message = BufferedMessage(type="text", content="Please show available products", timestamp=1,
                              seller_id=SELLER_ID, sender_phone="212600000000", message_id="msg-safe")
    with patch("app.main.call_gemini_with_retry", new_callable=AsyncMock, side_effect=RuntimeError(FAILURE_MESSAGE)), \
         patch("app.main.get_seller_catalog_context", new_callable=AsyncMock, return_value=(None, "test", [])), \
         patch("app.main.get_active_orders_context", new_callable=AsyncMock, return_value=""), \
         patch("app.main.redis_store.get_history", new_callable=AsyncMock, return_value=[]), \
         patch("app.main.get_langfuse", return_value=None), \
         patch("app.main.alert_human_intervention", new_callable=AsyncMock) as escalate:
        with pytest.raises(InferenceEngineError) as failure:
            if batch:
                await chat_with_agent_batch(messages=[message], seller_id=SELLER_ID, user_id="212600000000")
            else:
                await chat_with_agent(ChatRequest(seller_id=SELLER_ID, user_id="212600000000", message=message.content))
        escalate.assert_awaited_once()
        assert escalate.await_args.args[3] == "RuntimeError"
        assert escalate.await_args.args[2] == failure.value.correlation_id
        response = await inference_engine_error_handler(Request({"type": "http"}), failure.value)
    assert response.status_code == 500
    assert b'"error_code":"INFERENCE_ERROR"' in response.body
    assert CREDENTIAL_MARKER.encode() not in response.body
    assert PROVIDER_DETAIL.encode() not in response.body
    assert_safe_logs(caplog)


@pytest.mark.parametrize("failure", [gateway_failure(), httpx.ConnectError(FAILURE_MESSAGE)])
async def test_worker_dispatch_failure_keeps_managed_reply_without_raw_diagnostics(caplog, failure):
    caplog.set_level(logging.INFO)
    message = BufferedMessage(type="text", content="Hello", timestamp=1, seller_id=SELLER_ID,
                              sender_phone="212600000000", message_id="msg-safe")
    with patch.object(chat_worker, "_log_customer_message_to_gateway", new_callable=AsyncMock), \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock,
                      return_value={"id": "conv-safe", "status": "AI_HANDLING"}), \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock, return_value=""), \
         patch.object(chat_worker, "_post", new_callable=AsyncMock, side_effect=failure), \
         patch("app.main.chat_with_agent", new_callable=AsyncMock, return_value={"agent_reply": "Hello"}), \
         patch.object(chat_worker, "_send_managed_error_reply", new_callable=AsyncMock) as managed_reply:
        await chat_worker._execute_batch([message.model_dump_json()])
    managed_reply.assert_awaited_once_with(SELLER_ID, "212600000000")
    assert "Delivery Desync Panic" in caplog.text
    assert_safe_logs(caplog)


async def test_debounce_failure_does_not_attach_traceback(caplog):
    caplog.set_level(logging.INFO)
    with patch("app.chat_worker.asyncio.sleep", new_callable=AsyncMock), \
         patch.object(chat_worker, "redis", new=MagicMock(get=AsyncMock(side_effect=RuntimeError(FAILURE_MESSAGE)))):
        await chat_worker._debounce_task(SELLER_ID, "212600000000", "generation")
    assert "Error in debounce task: RuntimeError" in caplog.text
    assert_safe_logs(caplog)


async def test_ingestion_failure_handler_omits_stderr_traceback(caplog, capsys):
    caplog.set_level(logging.INFO)
    redis = MagicMock(xadd=AsyncMock(side_effect=RuntimeError(FAILURE_MESSAGE)))
    with patch.object(ingestion_worker, "redis", new=redis):
        await ingestion_worker._handle_failure("1-0", {"retries": "3", "productId": "product-safe"}, "RuntimeError")
    assert "Critical error in failure handler" in caplog.text
    assert_safe_logs(caplog)
    assert CREDENTIAL_MARKER not in capsys.readouterr().err


async def test_private_dlq_diagnostic_is_preserved_without_logging_failed_persistence(caplog):
    caplog.set_level(logging.INFO)
    message = BufferedMessage(type="text", content="Hello", timestamp=1, seller_id=SELLER_ID,
                              sender_phone="212600000000", message_id="msg-safe")
    raw_messages = [message.model_dump_json()]
    redis = MagicMock(xadd=AsyncMock(side_effect=RuntimeError(FAILURE_MESSAGE)))
    with patch.object(chat_worker, "_log_customer_message_to_gateway", new_callable=AsyncMock), \
         patch.object(chat_worker, "_upsert_conversation", new_callable=AsyncMock,
                      return_value={"id": "conv-safe", "status": "AI_HANDLING"}), \
         patch.object(chat_worker, "_fetch_custom_prompt", new_callable=AsyncMock, return_value=""), \
         patch("app.main.chat_with_agent", new_callable=AsyncMock,
               side_effect=InferenceEngineError(FAILURE_MESSAGE, "ERR-SAFE")), \
         patch.object(chat_worker, "redis", new=redis), \
         patch.object(chat_worker, "_sync_terminal_failure", new_callable=AsyncMock) as sync:
        await chat_worker._execute_batch(raw_messages)
    redis.xadd.assert_awaited_once()
    assert redis.xadd.await_args.args[1]["final_error"] == FAILURE_MESSAGE
    sync.assert_awaited_once_with(SELLER_ID, "212600000000")
    assert "Failed to write batch failure to DLQ: RuntimeError" in caplog.text
    assert_safe_logs(caplog)


def test_failed_observation_exports_safe_error_without_traceback():
    observation = MagicMock()
    try:
        raise RuntimeError(FAILURE_MESSAGE)
    except RuntimeError as failure:
        exit_langfuse_observation(observation, failure)
    error_type, error, traceback = observation.__exit__.call_args.args
    assert error_type is RuntimeError
    assert str(error) == "RuntimeError"
    assert traceback is None


def test_rejected_media_url_is_not_written_to_logs(caplog):
    caplog.set_level(logging.INFO)
    with patch("app.main.is_safe_public_https_url", return_value=False):
        result = validate_media_url_against_products(f"https://example.invalid/media?token={CREDENTIAL_MARKER}")
    assert result == (None, None)
    assert "Rejected unsafe media_url" in caplog.text
    assert_safe_logs(caplog)
