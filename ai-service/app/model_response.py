"""Normalize model output without executing tools or repairing business arguments."""
from __future__ import annotations

from dataclasses import dataclass
import json
import math
import re
from typing import Any


@dataclass(frozen=True)
class ModelFunctionCall:
    name: str
    args: dict[str, Any]
    id: str | None = None


@dataclass(frozen=True)
class ModelResponse:
    content: Any = None
    function_calls: tuple[ModelFunctionCall, ...] = ()
    text: str | None = None
    reason: str | None = None
    candidate_count: int = 0
    part_count: int = 0
    text_part_count: int = 0
    finish_state: str = "UNAVAILABLE"

    @property
    def safe_diagnostics(self) -> dict[str, str | int | bool]:
        return {
            "response_reason": self.reason or "VALID",
            "response_candidate_count": self.candidate_count,
            "response_part_count": self.part_count,
            "response_text_part_count": self.text_part_count,
            "response_tool_call_count": len(self.function_calls),
            "response_has_text": self.text is not None,
            "response_finish_state": self.finish_state,
        }


def _value(value: Any, name: str, default: Any = None) -> Any:
    if isinstance(value, dict):
        if value.get(name) is not None:
            return value[name]
        segments = name.split("_")
        alias = segments[0] + "".join(segment.capitalize() for segment in segments[1:])
        return value.get(alias, default)
    return getattr(value, name, default)


def _json_value(value: Any, depth: int = 0) -> bool:
    if depth > 32:
        return False
    if value is None or isinstance(value, (str, bool)) or type(value) is int:
        return True
    if type(value) is float:
        return math.isfinite(value)
    if isinstance(value, list):
        return all(_json_value(item, depth + 1) for item in value)
    if isinstance(value, dict):
        return all(isinstance(key, str) and _json_value(item, depth + 1)
                   for key, item in value.items())
    return False


def inspect_model_response(response: Any) -> ModelResponse:
    """Accept one complete native response; reasons contain no provider/customer data."""
    candidates = _value(response, "candidates")
    candidate_count = len(candidates) if isinstance(candidates, (list, tuple)) else 0
    part_count, text_part_count, finish_state = 0, 0, "UNAVAILABLE"

    def invalid(reason: str) -> ModelResponse:
        return ModelResponse(reason=reason, candidate_count=candidate_count, part_count=part_count,
                             text_part_count=text_part_count, finish_state=finish_state)

    if not isinstance(candidates, (list, tuple)) or not candidates:
        return invalid("EMPTY_CANDIDATES")
    if len(candidates) != 1:
        return invalid("MULTIPLE_CANDIDATES")
    candidate = candidates[0]
    finish = _value(candidate, "finish_reason")
    finish = getattr(finish, "value", finish)
    if finish is not None and not isinstance(finish, str):
        return invalid("INVALID_FINISH_REASON")
    finish_state = ("COMPLETE" if finish == "STOP" else "UNAVAILABLE" if finish is None
                    or finish == "FINISH_REASON_UNSPECIFIED" else "TRUNCATED" if finish == "MAX_TOKENS"
                    else "BLOCKED")
    if finish_state in {"TRUNCATED", "BLOCKED"}:
        return invalid("INCOMPLETE_OUTPUT" if finish_state == "TRUNCATED" else "BLOCKED_OUTPUT")
    content = _value(candidate, "content")
    if content is None:
        return invalid("MISSING_CONTENT")
    if _value(content, "role") not in (None, "model", "assistant"):
        return invalid("INVALID_CONTENT_ROLE")
    parts = _value(content, "parts")
    if not isinstance(parts, (list, tuple)):
        return invalid("INVALID_PARTS")
    part_count = len(parts)
    if not parts:
        return invalid("EMPTY_PARTS")
    calls, texts, seen_ids = [], [], set()
    for part in parts:
        if part is None:
            continue
        if isinstance(part, (str, int, float, bool, list, tuple)):
            return invalid("UNSUPPORTED_PART")
        if any(_value(part, name) is not None for name in (
                "function_response", "inline_data", "file_data", "executable_code",
                "code_execution_result", "video_metadata")):
            return invalid("UNSUPPORTED_PART")
        call, text = _value(part, "function_call"), _value(part, "text")
        if not call and text is None:
            continue
        if _value(part, "thought") not in (None, False, True):
            return invalid("UNSUPPORTED_PART")
        if _value(part, "thought"):
            if call is not None:
                return invalid("MALFORMED_FUNCTION_CALL")
            continue
        if call is not None:
            if text is not None:
                return invalid("MALFORMED_FUNCTION_CALL")
            name, arguments, identifier = _value(call, "name"), _value(call, "args"), _value(call, "id")
            if not isinstance(name, str) or not name.strip() or name != name.strip():
                return invalid("MALFORMED_FUNCTION_CALL")
            if not isinstance(arguments, dict) or not _json_value(arguments):
                return invalid("INVALID_FUNCTION_ARGUMENTS")
            if identifier is not None:
                if (not isinstance(identifier, str) or not identifier.strip()
                        or identifier in seen_ids):
                    return invalid("INVALID_FUNCTION_CALL_ID")
                seen_ids.add(identifier)
            calls.append(ModelFunctionCall(name=name, args=arguments, id=identifier))
        elif text is not None:
            if not isinstance(text, str):
                return invalid("INVALID_TEXT")
            texts.append(text)
            text_part_count += 1
        else:
            return invalid("UNSUPPORTED_PART")
    text = "".join(texts).strip() or None
    if not calls and text is None:
        return invalid("EMPTY_TEXT")
    return ModelResponse(content=content, function_calls=tuple(calls), text=text,
                         candidate_count=candidate_count, part_count=part_count,
                         text_part_count=text_part_count, finish_state=finish_state)


def _unique_object(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate response key")
        result[key] = value
    return result


def validate_reply_envelope(text: Any) -> str | None:
    """Validate structured replies strictly, preserving existing plain-prose support."""
    if not isinstance(text, str) or not text.strip():
        return "EMPTY_TEXT"
    cleaned = text.strip()
    fenced = cleaned.startswith("```")
    if fenced:
        if not cleaned.endswith("```"):
            return "MALFORMED_JSON"
        opening, separator, body = cleaned.partition("\n")
        if not separator or opening.lower() not in {"```", "```json"}:
            return "MALFORMED_JSON"
        cleaned = body[:-3].strip()
    try:
        value = json.loads(cleaned, object_pairs_hook=_unique_object,
                           parse_constant=lambda value: (_ for _ in ()).throw(ValueError("Invalid constant")))
    except (ValueError, TypeError, RecursionError):
        return ("MALFORMED_JSON" if fenced or cleaned.startswith(("{", "[", '"'))
                or cleaned in {"NaN", "Infinity", "-Infinity"}
                or re.search(r'"(?:reply_text|product_id|media_url|media_type)"\s*:', cleaned) else None)
    if (not isinstance(value, dict) or "reply_text" not in value
            or set(value) - {"reply_text", "product_id", "media_url", "media_type"}):
        return "INVALID_REPLY_SCHEMA"
    if not isinstance(value["reply_text"], str) or not value["reply_text"].strip():
        return "INVALID_REPLY_FIELDS"
    if any(value.get(name) is not None and not isinstance(value[name], str)
           for name in ("product_id", "media_url", "media_type")):
        return "INVALID_REPLY_FIELDS"
    return None
