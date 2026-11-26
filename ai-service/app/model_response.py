"""Normalize model output without executing tools or repairing business arguments."""
from __future__ import annotations

from dataclasses import dataclass, field
import json
import math
import re
from typing import Any, Optional
import uuid


_UNSUPPORTED_PART_FIELDS = (
    "function_response",
    "inline_data",
    "file_data",
    "executable_code",
    "code_execution_result",
    "video_metadata",
)
_ALLOWED_ENVELOPE_KEYS = frozenset({
    "reply_text", "product_id", "media_url", "media_type", "media_mode", "browse_product_ids",
})
_MEDIA_MODES = frozenset({"NONE", "COVER", "GALLERY"})
_OPTIONAL_ENVELOPE_STRINGS = ("product_id", "media_url", "media_type")
_ENVELOPE_KEY_HINT = re.compile(r'"(?:reply_text|product_id|media_url|media_type)"\s*:')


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


@dataclass
class _InspectionState:
    candidate_count: int = 0
    part_count: int = 0
    text_part_count: int = 0
    finish_state: str = "UNAVAILABLE"
    calls: list[ModelFunctionCall] = field(default_factory=list)
    texts: list[str] = field(default_factory=list)
    seen_ids: set[str] = field(default_factory=set)

    def invalid(self, reason: str) -> ModelResponse:
        return ModelResponse(
            reason=reason,
            candidate_count=self.candidate_count,
            part_count=self.part_count,
            text_part_count=self.text_part_count,
            finish_state=self.finish_state,
        )


def _value(value: Any, name: str, default: Any = None) -> Any:
    if isinstance(value, dict):
        if value.get(name) is not None:
            return value[name]
        segments = name.split("_")
        alias = segments[0] + "".join(segment.capitalize() for segment in segments[1:])
        return value.get(alias, default)
    return getattr(value, name, default)


def _is_json_primitive(value: Any) -> bool:
    if value is None or type(value) is int:
        return True
    if isinstance(value, (str, bool)):
        return True
    return type(value) is float and math.isfinite(value)


def _json_value(value: Any, depth: int = 0) -> bool:
    if depth > 32:
        return False
    if _is_json_primitive(value):
        return True
    if isinstance(value, list):
        return all(_json_value(item, depth + 1) for item in value)
    if isinstance(value, dict):
        return all(isinstance(key, str) and _json_value(item, depth + 1) for key, item in value.items())
    return False


def _validate_candidates(response: Any, state: _InspectionState) -> tuple[Any, Optional[str]]:
    candidates = _value(response, "candidates")
    state.candidate_count = len(candidates) if isinstance(candidates, (list, tuple)) else 0
    if not isinstance(candidates, (list, tuple)) or not candidates:
        return None, "EMPTY_CANDIDATES"
    if len(candidates) != 1:
        return None, "MULTIPLE_CANDIDATES"
    return candidates[0], None


_FINISH_STATE_MAP = {
    "STOP": (None, "COMPLETE"),
    None: (None, "UNAVAILABLE"),
    "FINISH_REASON_UNSPECIFIED": (None, "UNAVAILABLE"),
    "MAX_TOKENS": ("INCOMPLETE_OUTPUT", "TRUNCATED"),
}


def _classify_finish_state(candidate: Any, state: _InspectionState) -> Optional[str]:
    finish = _value(candidate, "finish_reason")
    finish = getattr(finish, "value", finish)
    if finish is not None and not isinstance(finish, str):
        return "INVALID_FINISH_REASON"
    error, finish_state = _FINISH_STATE_MAP.get(finish, ("BLOCKED_OUTPUT", "BLOCKED"))
    state.finish_state = finish_state
    return error


def _validate_content_container(candidate: Any) -> tuple[Any, Optional[str]]:
    content = _value(candidate, "content")
    if content is None:
        return None, "MISSING_CONTENT"
    if _value(content, "role") not in (None, "model", "assistant"):
        return None, "INVALID_CONTENT_ROLE"
    return content, None


def _extract_content_parts(candidate: Any, state: _InspectionState) -> tuple[Any, Any, Optional[str]]:
    content, error = _validate_content_container(candidate)
    if error is not None:
        return None, None, error
    parts = _value(content, "parts")
    if not isinstance(parts, (list, tuple)):
        return None, None, "INVALID_PARTS"
    state.part_count = len(parts)
    if not parts:
        return None, None, "EMPTY_PARTS"
    return content, parts, None


def _is_valid_call_name(name: Any) -> bool:
    return isinstance(name, str) and bool(name.strip()) and name == name.strip()


def _is_valid_call_id(identifier: Any, seen_ids: set[str]) -> bool:
    if identifier is None:
        return True
    if not isinstance(identifier, str) or not identifier.strip():
        return False
    return identifier not in seen_ids


def _parse_function_call(call: Any, seen_ids: set[str]) -> tuple[Optional[ModelFunctionCall], Optional[str]]:
    name, arguments, identifier = _value(call, "name"), _value(call, "args"), _value(call, "id")
    if not _is_valid_call_name(name):
        return None, "MALFORMED_FUNCTION_CALL"
    if not isinstance(arguments, dict) or not _json_value(arguments):
        return None, "INVALID_FUNCTION_ARGUMENTS"
    if not _is_valid_call_id(identifier, seen_ids):
        return None, "INVALID_FUNCTION_CALL_ID"
    if identifier is not None:
        seen_ids.add(identifier)
    return ModelFunctionCall(name=name, args=arguments, id=identifier), None


def _is_unsupported_part_payload(part: Any) -> bool:
    if isinstance(part, (str, int, float, bool, list, tuple)):
        return True
    return any(_value(part, name) is not None for name in _UNSUPPORTED_PART_FIELDS)


def _record_call_part(call: Any, text: Any, state: _InspectionState) -> Optional[str]:
    if text is not None:
        return "MALFORMED_FUNCTION_CALL"
    parsed_call, error = _parse_function_call(call, state.seen_ids)
    if error is not None:
        return error
    state.calls.append(parsed_call)
    return None


def _record_text_part(text: Any, state: _InspectionState) -> Optional[str]:
    if not isinstance(text, str):
        return "INVALID_TEXT"
    state.texts.append(text)
    state.text_part_count += 1
    return None


def _inspect_nonempty_part(part: Any, call: Any, text: Any, state: _InspectionState) -> Optional[str]:
    thought = _value(part, "thought")
    if thought not in (None, False, True):
        return "UNSUPPORTED_PART"
    if thought:
        return "MALFORMED_FUNCTION_CALL" if call is not None else None
    if call is not None:
        return _record_call_part(call, text, state)
    return _record_text_part(text, state)


def _inspect_part(part: Any, state: _InspectionState) -> Optional[str]:
    if part is None:
        return None
    if _is_unsupported_part_payload(part):
        return "UNSUPPORTED_PART"
    call, text = _value(part, "function_call"), _value(part, "text")
    if not call and text is None:
        return None
    return _inspect_nonempty_part(part, call, text, state)


def _validate_response_envelope(response: Any, state: _InspectionState) -> tuple[Any, Any, Optional[str]]:
    candidate, error = _validate_candidates(response, state)
    if error is not None:
        return None, None, error
    error = _classify_finish_state(candidate, state)
    if error is not None:
        return None, None, error
    return _extract_content_parts(candidate, state)


def _inspect_parts_collection(parts: Any, state: _InspectionState) -> Optional[str]:
    for part in parts:
        error = _inspect_part(part, state)
        if error is not None:
            return error
    return None


def inspect_model_response(response: Any) -> ModelResponse:
    """Accept one complete native response; reasons contain no provider/customer data."""
    state = _InspectionState()
    content, parts, error = _validate_response_envelope(response, state)
    if error is not None:
        return state.invalid(error)
    parts_error = _inspect_parts_collection(parts, state)
    if parts_error is not None:
        return state.invalid(parts_error)
    text = "".join(state.texts).strip() or None
    if not state.calls and text is None:
        return state.invalid("EMPTY_TEXT")
    return ModelResponse(
        content=content,
        function_calls=tuple(state.calls),
        text=text,
        candidate_count=state.candidate_count,
        part_count=state.part_count,
        text_part_count=state.text_part_count,
        finish_state=state.finish_state,
    )


def _unique_object(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate response key")
        result[key] = value
    return result


def _unwrap_fenced_json(cleaned: str) -> tuple[bool, Optional[str], Optional[str]]:
    if not cleaned.startswith("```"):
        return False, cleaned, None
    if not cleaned.endswith("```"):
        return True, None, "MALFORMED_JSON"
    opening, separator, body = cleaned.partition("\n")
    if not separator or opening.lower() not in {"```", "```json"}:
        return True, None, "MALFORMED_JSON"
    return True, body[:-3].strip(), None


def _looks_like_json_attempt(cleaned: str, fenced: bool) -> bool:
    if fenced or cleaned.startswith(("{", "[", '"')):
        return True
    if cleaned in {"NaN", "Infinity", "-Infinity"}:
        return True
    return _ENVELOPE_KEY_HINT.search(cleaned) is not None


def _reject_json_constant(_: str) -> Any:
    raise ValueError("Invalid constant")


def _validate_envelope_schema(value: Any) -> Optional[str]:
    if not isinstance(value, dict) or "reply_text" not in value:
        return "INVALID_REPLY_SCHEMA"
    if set(value) - _ALLOWED_ENVELOPE_KEYS:
        return "INVALID_REPLY_SCHEMA"
    return None


def _is_non_blank_str(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _has_valid_optional_strings(value: dict[str, Any]) -> bool:
    for name in _OPTIONAL_ENVELOPE_STRINGS:
        field_value = value.get(name)
        if field_value is not None and not isinstance(field_value, str):
            return False
    return True


def _is_canonical_uuid_str(item: Any) -> bool:
    if not isinstance(item, str):
        return False
    try:
        return str(uuid.UUID(item)) == item
    except (ValueError, TypeError, AttributeError):
        return False


def _has_valid_browse_ids(browse_ids: Any) -> bool:
    if browse_ids is None:
        return True
    if not isinstance(browse_ids, list) or len(browse_ids) > 3:
        return False
    return all(_is_canonical_uuid_str(item) for item in browse_ids)


def _has_valid_media_mode(media_mode: Any) -> bool:
    return media_mode is None or media_mode in _MEDIA_MODES


def _validate_envelope_fields(value: dict[str, Any]) -> Optional[str]:
    if not _is_non_blank_str(value["reply_text"]):
        return "INVALID_REPLY_FIELDS"
    if not _has_valid_optional_strings(value):
        return "INVALID_REPLY_FIELDS"
    if not _has_valid_media_mode(value.get("media_mode")):
        return "INVALID_REPLY_FIELDS"
    if not _has_valid_browse_ids(value.get("browse_product_ids")):
        return "INVALID_REPLY_FIELDS"
    return None


def _validate_envelope_object(value: Any) -> Optional[str]:
    schema_error = _validate_envelope_schema(value)
    if schema_error is not None:
        return schema_error
    return _validate_envelope_fields(value)


def validate_reply_envelope(text: Any) -> str | None:
    """Validate structured replies strictly, preserving existing plain-prose support."""
    if not isinstance(text, str) or not text.strip():
        return "EMPTY_TEXT"
    fenced, cleaned, fence_error = _unwrap_fenced_json(text.strip())
    if fence_error is not None:
        return fence_error
    try:
        value = json.loads(cleaned, object_pairs_hook=_unique_object, parse_constant=_reject_json_constant)
    except (ValueError, TypeError, RecursionError):
        return "MALFORMED_JSON" if _looks_like_json_attempt(cleaned, fenced) else None
    return _validate_envelope_object(value)
