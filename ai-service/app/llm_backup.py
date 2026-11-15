"""Backup LLM (OpenAI-compatible / Anthropic) request translation and response parsing."""
from __future__ import annotations

import json
import logging
import os
import sys
import time
from typing import Any, Optional

from google.genai import types

from app.reply_guardrails import content_first_text

log = logging.getLogger("app.main")

_FORBIDDEN_BACKUP_PART_FIELDS = (
    "inline_data",
    "file_data",
    "executable_code",
    "code_execution_result",
    "video_metadata",
)


def _collab(name: str, default: Any = None) -> Any:
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and hasattr(main_mod, name):
        return getattr(main_mod, name)
    return default


def _field(value: Any, name: str, default: Any = None) -> Any:
    return value.get(name, default) if isinstance(value, dict) else getattr(value, name, default)


def _lowercase_schema_dict(value: dict[str, Any]) -> dict[str, Any]:
    result = {key: _lowercase_schema_value(item) for key, item in value.items()}
    if isinstance(result.get("type"), str):
        result["type"] = result["type"].lower()
    return result


def _lowercase_schema_value(value: Any) -> Any:
    if hasattr(value, "model_dump"):
        value = value.model_dump(mode="json", by_alias=True, exclude_none=True)
    if isinstance(value, list):
        return [_lowercase_schema_value(item) for item in value]
    if isinstance(value, dict):
        return _lowercase_schema_dict(value)
    return value


def _unique_tool_arguments(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    arguments: dict[str, Any] = {}
    for key, value in pairs:
        if key in arguments:
            raise ValueError("Duplicate tool argument")
        arguments[key] = value
    return arguments


def _encode_backup_json(value: Any, error_cls: Any) -> str:
    try:
        return json.dumps(value, ensure_ascii=False, allow_nan=False)
    except (TypeError, ValueError):
        raise error_cls("INVALID_REQUEST", 400) from None


def _invalid_backup_part(part: Any) -> bool:
    return part is None or any(_field(part, name) is not None for name in _FORBIDDEN_BACKUP_PART_FIELDS)


def _is_nonempty_str(value: Any) -> bool:
    return isinstance(value, str) and bool(value)


def _is_valid_call_fields(name: Any, arguments: Any, call_id: Any, call_ids: set[str]) -> bool:
    if not _is_nonempty_str(name) or not isinstance(arguments, dict):
        return False
    return _is_nonempty_str(call_id) and call_id not in call_ids


def _translate_backup_call(part: Any, part_index: int, turn_ctx: dict[str, Any], state: dict[str, Any]) -> dict[str, Any]:
    error_cls = state["error_cls"]
    if state["is_anthropic"] or turn_ctx["role"] != "assistant":
        raise error_cls("INVALID_REQUEST", 400)
    call = _field(part, "function_call")
    name, arguments = _field(call, "name"), _field(call, "args")
    call_id = _field(call, "id")
    if call_id is None:
        call_id = f"gemini_call_{turn_ctx['index']}_{part_index}"
    if not _is_valid_call_fields(name, arguments, call_id, state["call_ids"]):
        raise error_cls("INVALID_REQUEST", 400)
    state["call_ids"].add(call_id)
    return {
        "id": call_id,
        "type": "function",
        "function": {"name": name, "arguments": _encode_backup_json(arguments, error_cls)},
    }


def _is_valid_response_fields(name: Any, response_body: Any, response_id: Any) -> bool:
    if not _is_nonempty_str(name) or not isinstance(response_body, dict):
        return False
    return response_id is None or _is_nonempty_str(response_id)


def _pop_matching_pending_call(name: str, response_id: Optional[str], pending_calls: list[dict[str, Any]], error_cls: Any) -> dict[str, Any]:
    for item in pending_calls:
        if item["function"]["name"] != name:
            continue
        if response_id is not None and item["id"] != response_id:
            continue
        pending_calls.remove(item)
        return item
    raise error_cls("INVALID_REQUEST", 400)


def _translate_backup_response(part: Any, turn_ctx: dict[str, Any], state: dict[str, Any]) -> dict[str, Any]:
    error_cls = state["error_cls"]
    if state["is_anthropic"] or turn_ctx["role"] not in {"user", "tool"}:
        raise error_cls("INVALID_REQUEST", 400)
    response = _field(part, "function_response")
    name, response_id, response_body = _field(response, "name"), _field(response, "id"), _field(response, "response")
    if not _is_valid_response_fields(name, response_body, response_id):
        raise error_cls("INVALID_REQUEST", 400)
    matching = _pop_matching_pending_call(name, response_id, state["pending_calls"], error_cls)
    return {"role": "tool", "tool_call_id": matching["id"], "content": _encode_backup_json(response_body, error_cls)}


def _extract_single_part_kind(part: Any, error_cls: Any) -> tuple[str, Any]:
    if _invalid_backup_part(part):
        raise error_cls("INVALID_REQUEST", 400)
    candidates = [(kind, _field(part, kind)) for kind in ("text", "function_call", "function_response")]
    present = [(kind, val) for kind, val in candidates if val is not None]
    if len(present) != 1:
        raise error_cls("INVALID_REQUEST", 400)
    return present[0]


def _collect_backup_part(part: Any, part_index: int, turn_ctx: dict[str, Any], state: dict[str, Any]) -> None:
    error_cls = state["error_cls"]
    kind, value = _extract_single_part_kind(part, error_cls)
    if kind == "text":
        if not isinstance(value, str):
            raise error_cls("INVALID_REQUEST", 400)
        turn_ctx["text_parts"].append(value)
    elif kind == "function_call":
        turn_ctx["calls"].append(_translate_backup_call(part, part_index, turn_ctx, state))
    else:
        turn_ctx["responses"].append(_translate_backup_response(part, turn_ctx, state))


def _flush_responses_turn(turn_ctx: dict[str, Any], state: dict[str, Any]) -> None:
    if turn_ctx["text_parts"] or turn_ctx["calls"]:
        raise state["error_cls"]("INVALID_REQUEST", 400)
    state["messages"].extend(turn_ctx["responses"])


def _flush_calls_turn(turn_ctx: dict[str, Any], state: dict[str, Any]) -> None:
    if state["pending_calls"]:
        raise state["error_cls"]("INVALID_REQUEST", 400)
    content = "\n".join(turn_ctx["text_parts"]) or None
    state["messages"].append({"role": "assistant", "content": content, "tool_calls": turn_ctx["calls"]})
    state["pending_calls"].extend(turn_ctx["calls"])


def _flush_text_turn(turn_ctx: dict[str, Any], state: dict[str, Any]) -> None:
    if state["pending_calls"] or turn_ctx["role"] == "tool":
        raise state["error_cls"]("INVALID_REQUEST", 400)
    state["messages"].append({"role": turn_ctx["role"], "content": "\n".join(turn_ctx["text_parts"])})


def _flush_backup_turn(turn_ctx: dict[str, Any], state: dict[str, Any]) -> None:
    if turn_ctx["responses"]:
        _flush_responses_turn(turn_ctx, state)
        return
    if turn_ctx["calls"]:
        _flush_calls_turn(turn_ctx, state)
        return
    if turn_ctx["text_parts"]:
        _flush_text_turn(turn_ctx, state)
        return
    raise state["error_cls"]("INVALID_REQUEST", 400)


def _normalize_turn_role(content: Any, error_cls: Any) -> str:
    raw_role = _field(content, "role")
    role = "assistant" if raw_role == "model" else raw_role
    if role not in {"assistant", "user", "tool"}:
        raise error_cls("INVALID_REQUEST", 400)
    return role


def _collect_content_turn(content: Any, content_index: int, state: dict[str, Any]) -> None:
    role = _normalize_turn_role(content, state["error_cls"])
    parts = _field(content, "parts", [])
    if not isinstance(parts, (list, tuple)):
        raise state["error_cls"]("INVALID_REQUEST", 400)
    turn_ctx = {"index": content_index, "role": role, "text_parts": [], "calls": [], "responses": []}
    for part_index, part in enumerate(parts):
        _collect_backup_part(part, part_index, turn_ctx, state)
    _flush_backup_turn(turn_ctx, state)


def _append_system_instruction(messages: list[dict[str, Any]], config: Any) -> None:
    system_instruction = getattr(config, "system_instruction", None)
    if not system_instruction:
        return
    if isinstance(system_instruction, str):
        messages.append({"role": "system", "content": system_instruction})
        return
    text = content_first_text(system_instruction) or getattr(system_instruction, "text", None)
    if text:
        messages.append({"role": "system", "content": text})


def _translate_backup_contents(contents: Any, config: Any, is_anthropic: bool, error_cls: Any) -> tuple[list[dict[str, Any]], set[str]]:
    if is_anthropic and getattr(config, "tools", None):
        raise error_cls("INVALID_REQUEST", 400)
    state: dict[str, Any] = {"is_anthropic": is_anthropic, "messages": [], "pending_calls": [], "call_ids": set(), "error_cls": error_cls}
    _append_system_instruction(state["messages"], config)
    for content_index, content in enumerate(contents):
        _collect_content_turn(content, content_index, state)
    if state["pending_calls"]:
        raise error_cls("INVALID_REQUEST", 400)
    return state["messages"], state["call_ids"]


def _config_value(config: Any, attr: str, default: Any) -> Any:
    val = getattr(config, attr, None)
    return default if val is None else val


def _base_backup_body(model: str, messages: list[dict[str, Any]], config: Any) -> dict[str, Any]:
    return {
        "model": model,
        "messages": messages,
        "max_tokens": _config_value(config, "max_output_tokens", 300) or 300,
        "temperature": _config_value(config, "temperature", 0.1) or 0.1,
    }


def _build_anthropic_payload(api_key: str, model: str, messages: list[dict[str, Any]], config: Any) -> tuple[dict[str, str], dict[str, Any]]:
    headers = {"Content-Type": "application/json", "x-api-key": api_key, "anthropic-version": "2023-06-01"}
    system_text = next((m["content"] for m in messages if m["role"] == "system"), "")
    filtered = [m for m in messages if m["role"] != "system"]
    body = _base_backup_body(model or "claude-3-haiku-20240307", filtered, config)
    if system_text:
        body["system"] = system_text
    return headers, body


def _build_openai_tools_list(config: Any) -> list[dict[str, Any]]:
    tools = getattr(config, "tools", None)
    if not tools:
        return []
    return [
        {"type": "function", "function": {"name": fd.name, "description": fd.description, "parameters": _lowercase_schema_value(fd.parameters)}}
        for tool in tools
        for fd in getattr(tool, "function_declarations", [])
    ]


def _build_openai_payload(api_key: str, model: str, messages: list[dict[str, Any]], config: Any) -> tuple[dict[str, str], dict[str, Any]]:
    headers = {"Content-Type": "application/json"}
    if api_key:
        headers["Authorization"] = f"Bearer {api_key}"
    body = _base_backup_body(model, messages, config)
    openai_tools = _build_openai_tools_list(config)
    if openai_tools:
        body["tools"] = openai_tools
        body["tool_choice"] = "auto"
    return headers, body


def _collect_anthropic_text_blocks(blocks: list[dict[str, Any]], error_cls: Any) -> str:
    text_content = ""
    for block in blocks:
        if block.get("type") == "tool_use":
            raise error_cls("INVALID_RESPONSE")
        if block.get("type") == "text":
            text_content += block.get("text", "")
    return text_content


def _parse_anthropic_backup_response(resp_data: dict[str, Any], runtime: dict[str, Any]) -> Any:
    text_content = _collect_anthropic_text_blocks(resp_data.get("content", []), runtime["ProviderGenerationError"])
    content = runtime["MockGeminiContent"](parts=[runtime["MockGeminiPart"](text=text_content)])
    return runtime["MockGeminiResponse"](text=text_content, candidate_content=content)


def _require_nonempty_str(value: Any, error_cls: Any) -> str:
    if not isinstance(value, str) or not value:
        raise error_cls("INVALID_RESPONSE")
    return value


def _parse_openai_tool_arguments(function: Any, error_cls: Any) -> tuple[str, dict[str, Any]]:
    if not isinstance(function, dict):
        raise error_cls("INVALID_RESPONSE")
    name = _require_nonempty_str(function.get("name"), error_cls)
    try:
        arguments = json.loads(function.get("arguments"), object_pairs_hook=_unique_tool_arguments)
    except (TypeError, ValueError):
        raise error_cls("INVALID_RESPONSE") from None
    if not isinstance(arguments, dict):
        raise error_cls("INVALID_RESPONSE")
    return name, arguments


def _resolve_openai_call_id(tool_call: dict[str, Any], call_index: int, state: dict[str, Any], error_cls: Any) -> str:
    call_id = tool_call.get("id")
    if call_id is None:
        call_id = f"backup_call_{state['contents_len']}_{call_index}"
    _require_nonempty_str(call_id, error_cls)
    if call_id in state["call_ids"] or call_id in state["response_call_ids"]:
        raise error_cls("INVALID_RESPONSE")
    state["response_call_ids"].add(call_id)
    return call_id


def _parse_single_openai_tool_call(tool_call: Any, call_index: int, state: dict[str, Any], runtime: dict[str, Any]) -> Any:
    error_cls = runtime["ProviderGenerationError"]
    if not isinstance(tool_call, dict) or tool_call.get("type", "function") != "function":
        raise error_cls("INVALID_RESPONSE")
    name, arguments = _parse_openai_tool_arguments(tool_call.get("function"), error_cls)
    call_id = _resolve_openai_call_id(tool_call, call_index, state, error_cls)
    return runtime["MockGeminiPart"](function_call=types.FunctionCall(id=call_id, name=name, args=arguments))


def _collect_openai_parts(tool_calls: Any, text_content: str, state: dict[str, Any], runtime: dict[str, Any]) -> list[Any]:
    parts = [_parse_single_openai_tool_call(tc, idx, state, runtime) for idx, tc in enumerate(tool_calls or [])]
    if text_content or not parts:
        parts.append(runtime["MockGeminiPart"](text=text_content))
    return parts


def _parse_openai_backup_response(resp_data: dict[str, Any], contents_len: int, call_ids: set[str], runtime: dict[str, Any]) -> Any:
    error_cls = runtime["ProviderGenerationError"]
    message = resp_data.get("choices", [{}])[0].get("message", {})
    text_content = message.get("content") or ""
    tool_calls = message.get("tool_calls")
    if tool_calls is not None and not isinstance(tool_calls, list):
        raise error_cls("INVALID_RESPONSE")
    state = {"contents_len": contents_len, "call_ids": call_ids, "response_call_ids": set()}
    parts = _collect_openai_parts(tool_calls, text_content, state, runtime)
    content = runtime["MockGeminiContent"](parts=parts)
    return runtime["MockGeminiResponse"](text=text_content, candidate_content=content)


def _default_backup_runtime() -> dict[str, Any]:
    return {
        "http_post": _collab("http_post"),
        "ai_provider_slot": _collab("ai_provider_slot"),
        "ProviderGenerationError": _collab("ProviderGenerationError"),
        "MockGeminiPart": _collab("MockGeminiPart"),
        "MockGeminiContent": _collab("MockGeminiContent"),
        "MockGeminiResponse": _collab("MockGeminiResponse"),
    }


def _resolve_backup_timeout(deadline: Optional[float]) -> float:
    return max(1.0, deadline - time.time()) if deadline else 10.0


async def _post_backup_request(
    url: str, body: dict[str, Any], headers: dict[str, str], ctx: dict[str, Any]
) -> dict[str, Any]:
    deadline, rt = ctx["deadline"], ctx["runtime"]
    timeout = _resolve_backup_timeout(deadline)
    async with rt["ai_provider_slot"]("backup", deadline or (time.time() + timeout)):
        resp = await rt["http_post"](url, json=body, headers=headers, timeout=_resolve_backup_timeout(deadline))
        resp.raise_for_status()
        return resp.json()


async def execute_backup_llm(
    contents: Any, config: Any, *, deadline: Optional[float] = None, runtime: Optional[dict[str, Any]] = None
) -> Any:
    """Fallback LLM caller using OpenAI-compatible or Anthropic API."""
    rt = runtime or _default_backup_runtime()
    url = os.getenv("BACKUP_LLM_URL", "http://host.docker.internal:8081/v1/chat/completions")
    api_key = os.getenv("BACKUP_LLM_API_KEY", "")
    model = os.getenv("BACKUP_LLM_MODEL", "llama3")
    is_anthropic = "anthropic.com" in url

    log.info(f"Using Backup LLM failover. Target URL: {url}, Model: {model}")
    messages, call_ids = _translate_backup_contents(contents, config, is_anthropic, rt["ProviderGenerationError"])
    payload_builder = _build_anthropic_payload if is_anthropic else _build_openai_payload
    headers, body = payload_builder(api_key, model, messages, config)
    resp_data = await _post_backup_request(url, body, headers, {"deadline": deadline, "runtime": rt})
    if is_anthropic:
        return _parse_anthropic_backup_response(resp_data, rt)
    return _parse_openai_backup_response(resp_data, len(contents), call_ids, rt)
