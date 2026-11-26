"""Bounded shared provider retry decisions; no provider, tools, or live sends."""
import logging
import time
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import pytest

from app import main
from test_instagram_ai import ai_request
from test_retry_metadata import failure, info


@asynccontextmanager
async def slot(*args):
    yield


@pytest.fixture(autouse=True)
def isolated_provider(monkeypatch):
    monkeypatch.setenv("MOCK_DELIVERY_MODE", "false")
    monkeypatch.delenv("BACKUP_LLM_API_KEY", raising=False)
    monkeypatch.delenv("BACKUP_LLM_URL", raising=False)
    with patch.object(main, "check_and_increment_daily_quota", AsyncMock()), \
         patch.object(main, "ai_provider_slot", slot):
        yield


@pytest.mark.parametrize("header,metadata,expected,source", [
    ("12", "3.500s", 12, "RETRY_AFTER"),
    ("3", "12.500s", 12.5, "RETRY_INFO"),
    (None, "0.500s", 0.5, "RETRY_INFO"),
    ("86400", None, 86400, "RETRY_AFTER"),
])
def test_provider_retry_wait_honors_official_minimum_without_truncation(header, metadata, expected, source):
    error = failure(header, [info(metadata)] if metadata is not None else None)
    with patch.object(main.random, "uniform") as jitter:
        assert main._provider_retry_wait(error, 0) == (expected, source)
    jitter.assert_not_called()


@pytest.mark.parametrize("jitter", [0, 0.125, 0.25])
@pytest.mark.parametrize("attempt,base", [(0, 1), (1, 2), (4, 8)])
def test_missing_provider_hint_uses_bounded_exponential_backoff_and_jitter(jitter, attempt, base):
    with patch.object(main.random, "uniform", return_value=jitter) as random_value:
        delay, source = main._provider_retry_wait(failure(), attempt)
    assert delay == base + jitter
    if attempt == 0:
        assert 1 <= delay <= 1.25
    assert source == "EXPONENTIAL_BACKOFF"
    random_value.assert_called_once_with(0.0, 0.25)


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
@pytest.mark.parametrize("official_hint,budget", [("86400", 2), (None, 0.5)])
async def test_retry_that_cannot_fit_budget_degrades_immediately_without_waiting(channel, official_hint,
                                                                               budget, caplog):
    caplog.set_level(logging.INFO)
    sdk = AsyncMock(side_effect=failure(official_hint))

    async def generate(deadline):
        return await main.call_gemini_with_retry([], None, deadline=deadline)

    started = time.monotonic()
    with patch.object(main.gemini_client.aio.models, "generate_content", sdk), \
         patch.object(main.asyncio, "sleep", AsyncMock()) as sleep, \
         patch.object(main.random, "uniform", return_value=0.125):
        result = await main._run_chat_generation(ai_request(channel=channel), generate, time.time() + budget)
    assert time.monotonic() - started < budget
    assert result["generation_outcome"] == "DEGRADED"
    assert result["failure_category"] == "QUOTA_OR_RATE_LIMIT"
    assert sdk.await_count == 1
    sleep.assert_not_awaited()
    assert "AI_MODEL_RETRY_SKIPPED" in caplog.text
    assert "AI_GENERATION_DEGRADED" in caplog.text
    assert "AI_MODEL_RETRY_SCHEDULED" not in caplog.text
    assert "AI_GENERATION_COMPLETED" not in caplog.text
    assert "PRIVATE_PROVIDER_BODY_SENTINEL" not in caplog.text


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
async def test_large_requested_retry_count_still_attempts_sdk_exactly_twice(channel, caplog):
    caplog.set_level(logging.INFO)
    sdk = AsyncMock(side_effect=failure("0"))

    async def generate(deadline):
        return await main.call_gemini_with_retry([], None, max_retries=100, deadline=deadline)

    with patch.object(main.gemini_client.aio.models, "generate_content", sdk), \
         patch.object(main.asyncio, "sleep", AsyncMock()) as sleep:
        result = await main._run_chat_generation(ai_request(channel=channel), generate, time.time() + 2)
    assert result["generation_outcome"] == "DEGRADED"
    assert sdk.await_count == 2
    sleep.assert_awaited_once_with(0.0)
    assert "retry_attempt=1" in caplog.text
    assert "retry_attempt=2" not in caplog.text
    assert main.gemini_client._api_client._http_options.retry_options.attempts == 1


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
async def test_retry_success_preserves_same_model_contents_and_normal_outcome(channel):
    contents = ["SYNTHETIC_CURRENT_INVOCATION_WITH_TOOL_RESULT"]
    config = object()
    sdk = AsyncMock(side_effect=[failure("0"), SimpleNamespace(text="SYNTHETIC_REPLY")])

    async def generate(deadline):
        response = await main.call_gemini_with_retry(contents, config, deadline=deadline)
        return {"agent_reply": response.text}

    with patch.object(main.gemini_client.aio.models, "generate_content", sdk), \
         patch.object(main.asyncio, "sleep", AsyncMock()) as sleep:
        result = await main._run_chat_generation(ai_request(channel=channel), generate, time.time() + 2)
    assert result["generation_outcome"] == "SUCCESS"
    assert result["agent_reply"] == "SYNTHETIC_REPLY"
    assert sdk.await_count == 2
    first, retry = sdk.await_args_list
    assert first.kwargs["contents"] is retry.kwargs["contents"] is contents
    assert first.kwargs["config"] is retry.kwargs["config"] is config
    sleep.assert_awaited_once_with(0.0)
