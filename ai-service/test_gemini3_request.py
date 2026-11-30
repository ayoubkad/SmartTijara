"""Gemini 3 request shape: thinking level, sampling, thought signatures, final turn."""
import json
import time
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import httpx
import pytest
from google import genai
from google.genai import types

from app import main
from app.chat_orchestration import TurnExecutionContext, _build_turn_generation_config
from app.checkout_response_policy import _build_json_review_config
from app.gemini_request import model_turn_preserving_signatures
from app.model_response import inspect_model_response
from app.order_confirmation import confirmation_review_config
from app.turn_tool_runner import TurnToolContext, TurnToolRunner, _private_model_calls
from app.whatsapp_purchase import _build_decision_review_config


SIGNATURE = b"sig-a"
USER = types.Content(role="user", parts=[types.Part(text="SYNTHETIC_CUSTOMER")])


@asynccontextmanager
async def _slot(*_args, **_kwargs):
    yield


@pytest.fixture(autouse=True)
def _isolated_provider(monkeypatch):
    monkeypatch.setenv("MOCK_DELIVERY_MODE", "false")
    monkeypatch.delenv("BACKUP_LLM_API_KEY", raising=False)
    monkeypatch.delenv("BACKUP_LLM_URL", raising=False)
    with patch.object(main, "check_and_increment_daily_quota", AsyncMock()), \
         patch.object(main, "ai_provider_slot", _slot):
        yield


def _level(config):
    level = config.thinking_config.thinking_level
    return getattr(level, "value", level)


def _dirty_config(**thinking):
    return types.GenerateContentConfig(
        temperature=0.1, top_p=0.8, top_k=20, max_output_tokens=64,
        system_instruction="SYNTHETIC_SYSTEM",
        thinking_config=types.ThinkingConfig(**thinking),
    )


def _signed_model_turn():
    return types.Content(role="model", parts=[
        types.Part(
            function_call=types.FunctionCall(name="search_store", args={"query": "oil"}),
            thought_signature=SIGNATURE,
        ),
        types.Part(text="SYNTHETIC_THOUGHT", thought=True),
        types.Part(function_call=types.FunctionCall(name="search_store", args={"query": "dates"})),
    ])


def _function_responses():
    return types.Content(role="user", parts=[
        types.Part(function_response=types.FunctionResponse(name="search_store", response={"result": "oil"})),
        types.Part(function_response=types.FunctionResponse(name="search_store", response={"result": "dates"})),
    ])


def _text_answer():
    return SimpleNamespace(candidates=[SimpleNamespace(
        finish_reason="STOP",
        content=types.Content(role="model", parts=[types.Part(text='{"reply_text":"SYNTHETIC_REPLY"}')]),
    )])


async def _capture_sdk(monkeypatch, model_name, contents, config):
    captured = {}

    async def sdk(**kwargs):
        captured.update(kwargs)
        return _text_answer()

    monkeypatch.setattr(main, "GEMINI_MODEL", model_name)
    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=sdk)):
        await main.call_gemini_with_retry(contents, config, deadline=time.time() + 5)
    return captured


def test_dict_model_turn_keeps_camel_case_thought_signature():
    preserved = model_turn_preserving_signatures({
        "role": "user",
        "parts": [{
            "functionCall": {"name": "search_store", "args": {"query": "oil"}},
            "thoughtSignature": "c2lnLWE=",
        }],
    })
    assert preserved.role == "model"
    assert preserved.parts[0].function_call.name == "search_store"
    assert preserved.parts[0].thought_signature == SIGNATURE


def test_review_builders_use_minimal_thinking_and_omit_sampling_for_rerouted_flash():
    confirmation = confirmation_review_config("SYNTHETIC_SUMMARY")
    purchase = _build_decision_review_config("SYNTHETIC_INSTRUCTION", ["CONTINUE", "UNCLEAR"], 128)
    checkout = _build_json_review_config("SYNTHETIC_INSTRUCTION", {"INFORMATIONAL", "UNCERTAIN"})
    for config in (confirmation, purchase, checkout):
        assert _level(config) == "MINIMAL"
        assert config.thinking_config.thinking_budget is None
        assert config.temperature is None and config.top_p is None and config.top_k is None


def test_review_builders_keep_budget_and_temperature_for_gemini_25_flash_lite(monkeypatch):
    monkeypatch.setattr(main, "GEMINI_MODEL", "gemini-2.5-flash-lite")
    confirmation = confirmation_review_config("SYNTHETIC_SUMMARY")
    purchase = _build_decision_review_config("SYNTHETIC_INSTRUCTION", ["CONTINUE", "UNCLEAR"], 128)
    checkout = _build_json_review_config("SYNTHETIC_INSTRUCTION", {"INFORMATIONAL", "UNCERTAIN"})
    assert confirmation.temperature == 0.1
    assert purchase.temperature == 0 and checkout.temperature == 0
    for config in (confirmation, purchase, checkout):
        assert config.thinking_config.thinking_budget == 0
        assert config.thinking_config.thinking_level is None


@pytest.mark.asyncio
async def test_turn_config_omits_sampling_only_for_gemini3_shape(monkeypatch):
    ctx = TurnExecutionContext(
        req_like=None, seller_id="seller", user_id="user", conversation_id=None, seller_name="shop",
        custom_prompt="", channel="WHATSAPP", session_key="session", message_text="hi", history=[],
        user_content=USER, customer_context_str="", checkout_context={}, deadline=None, batch_mode=False,
    )
    with patch("app.chat_orchestration._build_turn_tools", return_value=[]), \
         patch("app.chat_orchestration._assemble_turn_system_instruction", AsyncMock(return_value="SYS")):
        monkeypatch.setattr(main, "GEMINI_MODEL", "gemini-3.5-flash-lite")
        gemini3 = await _build_turn_generation_config(ctx, None, "", None)
        monkeypatch.setattr(main, "GEMINI_MODEL", "gemini-2.5-flash-lite")
        gemini25 = await _build_turn_generation_config(ctx, None, "", None)
    assert gemini3.temperature is None and gemini3.thinking_config is None
    assert gemini25.temperature == 0.1 and gemini25.thinking_config is None


@pytest.mark.asyncio
@pytest.mark.parametrize("model_name", ["gemini-2.5-flash", "gemini-3.5-flash-lite", "gemini-2.5-pro"])
async def test_sdk_request_replaces_thinking_budget_and_drops_sampling(monkeypatch, model_name):
    contents = [USER]
    captured = await _capture_sdk(monkeypatch, model_name, contents, _dirty_config(thinking_budget=0))
    config = captured["config"]
    assert captured["model"] == model_name
    assert captured["contents"] is contents
    assert _level(config) == "MINIMAL"
    assert config.thinking_config.thinking_budget is None
    assert config.temperature is None and config.top_p is None and config.top_k is None
    assert config.max_output_tokens == 64 and config.system_instruction == "SYNTHETIC_SYSTEM"


@pytest.mark.asyncio
async def test_explicit_thinking_level_wins_over_budget(monkeypatch):
    captured = await _capture_sdk(
        monkeypatch, "gemini-3.5-flash-lite", [USER],
        _dirty_config(thinking_level="low", thinking_budget=0, include_thoughts=False),
    )
    config = captured["config"]
    assert _level(config) == "LOW"
    assert config.thinking_config.thinking_budget is None
    assert config.thinking_config.include_thoughts is False


@pytest.mark.asyncio
async def test_gemini_25_flash_lite_request_keeps_sampling_and_thinking_budget(monkeypatch):
    contents = [USER, types.Content(role="model", parts=[types.Part(text="prefill")])]
    config = _dirty_config(thinking_budget=0)
    captured = await _capture_sdk(monkeypatch, "gemini-2.5-flash-lite", contents, config)
    assert captured["contents"] is contents
    assert captured["config"] is config
    assert captured["config"].temperature == 0.1
    assert captured["config"].thinking_config.thinking_budget == 0


@pytest.mark.asyncio
async def test_trailing_model_prefill_is_removed_when_a_user_turn_remains(monkeypatch):
    prefill = types.Content(role="model", parts=[types.Part(text="Translation:")])
    tool_turn = _signed_model_turn()
    responses = _function_responses()
    contents = [USER, tool_turn, responses, prefill]
    captured = await _capture_sdk(
        monkeypatch, "gemini-3.5-flash-lite", contents, types.GenerateContentConfig(max_output_tokens=32),
    )
    sent = captured["contents"]
    assert sent == [USER, tool_turn, responses]
    assert sent[-1].role == "user"
    assert sent[-1].parts[0].function_response.name == "search_store"
    assert sent[1].parts[0].thought_signature == SIGNATURE
    assert sent[1].parts[1].thought is True


@pytest.mark.asyncio
async def test_model_only_contents_are_not_rewritten_into_an_empty_request(monkeypatch):
    contents = [types.Content(role="model", parts=[types.Part(text="prefill")])]
    captured = await _capture_sdk(
        monkeypatch, "gemini-3.5-flash-lite", contents, types.GenerateContentConfig(max_output_tokens=32),
    )
    assert captured["contents"] is contents


@pytest.mark.asyncio
async def test_tool_continuation_preserves_signatures_and_ends_on_function_response(monkeypatch):
    _private_model_calls.set(0)
    monkeypatch.setattr(main, "GEMINI_MODEL", "gemini-3.5-flash-lite")
    model_turn = _signed_model_turn()
    response = SimpleNamespace(candidates=[SimpleNamespace(content=model_turn, finish_reason="STOP")])
    inspected = inspect_model_response(response)
    runner = TurnToolRunner(TurnToolContext(
        req=SimpleNamespace(history=[], custom_prompt="", reply_language=None, channel="WHATSAPP"),
        config=_dirty_config(thinking_budget=0),
        contents=[USER],
        session_key="session",
        message_text="price",
        active_orders_ctx=None,
        available_products=[],
        deadline=time.time() + 5,
    ))
    captured = {}

    async def sdk(**kwargs):
        captured.update(kwargs)
        return _text_answer()

    with patch.object(main.gemini_client.aio.models, "generate_content", AsyncMock(side_effect=sdk)):
        continued, terminal = await runner._continue_after_tools(
            response, inspected,
            list(_function_responses().parts),
            {"keep_tools": False, "eligible_tools": []},
        )
    assert continued is None and terminal is not None and terminal.terminal is None
    sent = captured["contents"]
    assert [item.role for item in sent] == ["user", "model", "user"]
    assert sent[1] is not model_turn
    assert sent[1].parts[0].thought_signature == SIGNATURE
    assert sent[1].parts[0].function_call.name == "search_store"
    assert sent[1].parts[1].text == "SYNTHETIC_THOUGHT" and sent[1].parts[1].thought is True
    assert sent[1].parts[2].function_call.args == {"query": "dates"}
    assert sent[1].parts[2].thought_signature is None
    assert [part.function_response.response["result"] for part in sent[2].parts] == ["oil", "dates"]
    assert _level(captured["config"]) == "MINIMAL"
    assert captured["config"].temperature is None and captured["config"].top_p is None and captured["config"].top_k is None
    assert model_turn.parts[0].thought_signature == SIGNATURE


@pytest.mark.asyncio
async def test_wire_payload_omits_sampling_keeps_signature_and_model_id(monkeypatch):
    monkeypatch.setattr(main, "GEMINI_MODEL", "gemini-2.5-flash")
    captured = {}

    def handler(request):
        captured["url"] = str(request.url)
        captured["body"] = json.loads(request.content.decode())
        return httpx.Response(200, json={
            "candidates": [{"content": {"role": "model", "parts": [{"text": "ok"}]}, "finishReason": "STOP"}],
        })

    contents = [USER, _signed_model_turn(), _function_responses(), types.Content(
        role="model", parts=[types.Part(text="prefill")],
    )]
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        client = genai.Client(api_key="synthetic", http_options=types.HttpOptions(
            httpx_async_client=http, retry_options=types.HttpRetryOptions(attempts=1), timeout=20,
        ))
        try:
            with patch.object(main, "gemini_client", client):
                await main.call_gemini_with_retry(contents, _dirty_config(thinking_budget=0), deadline=time.time() + 5)
        finally:
            await client.aio.aclose()
            client.close()
    body = captured["body"]
    generation = body["generationConfig"]
    assert captured["url"].endswith("/models/gemini-2.5-flash:generateContent")
    assert "temperature" not in generation and "topP" not in generation and "topK" not in generation
    assert generation["thinkingConfig"] == {"thinking_level": "MINIMAL"}
    assert [turn["role"] for turn in body["contents"]] == ["user", "model", "user"]
    signed = body["contents"][1]["parts"]
    assert signed[0]["functionCall"]["name"] == "search_store"
    assert signed[0]["thoughtSignature"]
    assert signed[1]["thought"] is True and signed[1]["text"] == "SYNTHETIC_THOUGHT"
    assert "thoughtSignature" not in signed[2]
    assert [part["functionResponse"]["response"]["result"] for part in body["contents"][2]["parts"]] == ["oil", "dates"]
