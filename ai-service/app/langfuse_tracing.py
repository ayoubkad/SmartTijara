from __future__ import annotations

from contextlib import contextmanager, nullcontext
from dataclasses import dataclass
import hashlib
import os
import re
from typing import Any, Optional

from langfuse import Langfuse, propagate_attributes

_CLIENT: Optional[Langfuse] = None

_EMAIL_RE = re.compile(r"\b[\w.\-+]+@[\w.\-]+\.\w+\b")
_PHONE_RE = re.compile(r"\b\d{7,15}\b")  # WhatsApp-style digits-only phone numbers
_TRUTHY_FLAGS = frozenset({"1", "true", "yes", "y"})


@dataclass(frozen=True)
class LangfuseTraceAttributes:
    session_id: Optional[str] = None
    user_id: Optional[str] = None
    tags: Optional[list[str]] = None
    trace_name: Optional[str] = None


def _sha256(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def safe_user_id(raw_phone: Optional[str]) -> Optional[str]:
    """Stable pseudonymous user identifier for Langfuse."""
    if not raw_phone:
        return None
    normalized = re.sub(r"\D+", "", raw_phone)
    return f"wa:{_sha256(normalized)[:24]}" if normalized else None


def safe_seller_id(raw_seller_id: Optional[str]) -> Optional[str]:
    return f"seller:{_sha256(raw_seller_id)[:24]}" if raw_seller_id else None


def propagate_langfuse_attributes(
    langfuse: Any,
    attributes: Optional[LangfuseTraceAttributes] = None,
    **kwargs: Any,
) -> Any:
    if not langfuse:
        return nullcontext()
    attrs = attributes if attributes is not None and not kwargs else LangfuseTraceAttributes(**kwargs)
    try:
        payload: dict[str, Any] = {
            "session_id": attrs.session_id,
            "user_id": attrs.user_id,
            "tags": attrs.tags,
        }
        if attrs.trace_name:
            payload["trace_name"] = attrs.trace_name
        return propagate_attributes(**payload)
    except Exception:
        return nullcontext()


@contextmanager
def _observation_with_attributes(langfuse: Any, observation_cm: Any, trace_attributes: dict[str, Any]):
    with observation_cm as observation:
        with propagate_langfuse_attributes(langfuse, **trace_attributes):
            yield observation


def start_langfuse_observation(
    langfuse: Any, *, trace_attributes: Optional[dict[str, Any]] = None, **kwargs: Any
) -> Any:
    if not langfuse:
        return None
    try:
        observation_cm = langfuse.start_as_current_observation(**kwargs)
        if trace_attributes:
            return _observation_with_attributes(langfuse, observation_cm, trace_attributes)
        return observation_cm
    except Exception:
        return None


def _usage_count(usage: Any, name: str) -> Optional[int]:
    value = usage.get(name) if isinstance(usage, dict) else getattr(usage, name, None)
    if isinstance(value, bool) or not isinstance(value, int):
        return None
    return value if value >= 0 else None


def _int_or_zero(value: Optional[int]) -> int:
    return 0 if value is None else value


def _derived_total_gap(prompt: Optional[int], total: Optional[int]) -> Optional[int]:
    if prompt is None or total is None:
        return None
    return total - prompt


def _output_token_count(usage: Any, prompt: Optional[int], total: Optional[int]) -> Optional[int]:
    candidates = _usage_count(usage, "candidates_token_count")
    thoughts = _usage_count(usage, "thoughts_token_count")
    derived = _derived_total_gap(prompt, total)
    if all(val is None for val in (candidates, thoughts, derived)):
        return None
    # Gemini bills both answer and thinking tokens at the output rate.
    output = _int_or_zero(candidates) + _int_or_zero(thoughts)
    if thoughts is None and derived is not None:
        # Older google-genai clients omit thinking usage but retain the total.
        return max(output, derived)
    return output


def _input_usage_details(usage: Any) -> tuple[dict[str, int], Optional[int]]:
    details: dict[str, int] = {}
    prompt = _usage_count(usage, "prompt_token_count")
    cached = _usage_count(usage, "cached_content_token_count")
    if prompt is not None:
        details["input"] = max(0, prompt - _int_or_zero(cached))
    if cached is not None:
        details["input_cached_tokens"] = cached
    return details, prompt


def gemini_usage_details(response: Any) -> Optional[dict[str, int]]:
    """Read provider usage without capturing content or counting cached tokens twice."""
    usage = response.get("usage_metadata") if isinstance(response, dict) else getattr(response, "usage_metadata", None)
    if usage is None:
        return None
    details, prompt = _input_usage_details(usage)
    total = _usage_count(usage, "total_token_count")
    output = _output_token_count(usage, prompt, total)
    if output is not None:
        details["output"] = output
    if total is not None:
        details["total"] = total
    elif details:
        details["total"] = sum(details.values())
    return details or None


def enter_langfuse_observation(observation_cm: Any) -> Any:
    if not observation_cm:
        return None
    try:
        return observation_cm.__enter__()
    except Exception:
        return None


def exit_langfuse_observation(observation_cm: Any, exc: Optional[BaseException] = None) -> None:
    if not observation_cm:
        return
    try:
        if exc is None:
            observation_cm.__exit__(None, None, None)
        else:
            observation_cm.__exit__(type(exc), exc, exc.__traceback__)
    except Exception:
        pass


def update_langfuse_observation(observation: Any, **kwargs: Any) -> None:
    if not observation:
        return
    try:
        observation.update(**kwargs)
    except Exception:
        pass


def _is_valid_http_status(status_code: Any) -> bool:
    if not isinstance(status_code, int) or isinstance(status_code, bool):
        return False
    return 100 <= status_code <= 599


def mark_langfuse_observation_error(
    observation: Any, *, status_message: str, status_code: Optional[int] = None
) -> None:
    """Use a fixed error category and optional HTTP code, without provider error content."""
    if _is_valid_http_status(status_code):
        status_message = f"{status_message} (HTTP {status_code})"
    update_langfuse_observation(observation, level="ERROR", status_message=status_message)


def _capture_content_enabled() -> bool:
    return os.getenv("LANGFUSE_CAPTURE_CONTENT", "false").strip().lower() in _TRUTHY_FLAGS


def _mask_string(data: str) -> Any:
    if not _capture_content_enabled():
        if not data.strip():
            return ""
        return {"_redacted": True, "len": len(data), "sha256": _sha256(data)[:24]}
    masked = _EMAIL_RE.sub("[REDACTED_EMAIL]", data)
    return _PHONE_RE.sub("[REDACTED_PHONE]", masked)


def _masking_function(data: Any, **_kwargs: Any) -> Any:
    """Masking is a last line of defense for PII; callers also avoid sending raw content."""
    if isinstance(data, str):
        return _mask_string(data)
    if isinstance(data, dict):
        return {k: _masking_function(v) for k, v in data.items()}
    if isinstance(data, list):
        return [_masking_function(v) for v in data]
    return data


def _read_langfuse_credentials() -> Optional[tuple[str, str, str]]:
    public_key = os.getenv("LANGFUSE_PUBLIC_KEY")
    secret_key = os.getenv("LANGFUSE_SECRET_KEY")
    host = os.getenv("LANGFUSE_HOST") or os.getenv("LANGFUSE_BASE_URL")
    if not all((public_key, secret_key, host)):
        return None
    return public_key, secret_key, host


def init_langfuse() -> Optional[Langfuse]:
    """Initialize a singleton Langfuse client if keys are present."""
    global _CLIENT
    if _CLIENT is not None:
        return _CLIENT
    credentials = _read_langfuse_credentials()
    if credentials is None:
        _CLIENT = None
        return None
    public_key, secret_key, host = credentials
    _CLIENT = Langfuse(
        public_key=public_key,
        secret_key=secret_key,
        host=host,
        flush_at=int(os.getenv("LANGFUSE_FLUSH_AT", "32")),
        flush_interval=float(os.getenv("LANGFUSE_FLUSH_INTERVAL", "1.0")),
        mask=_masking_function,
    )
    return _CLIENT


def get_langfuse() -> Optional[Langfuse]:
    return _CLIENT or init_langfuse()


def shutdown_langfuse() -> None:
    client = _CLIENT
    if client is None:
        return
    try:
        client.shutdown()
    except Exception:
        # Never fail shutdown for observability plumbing
        pass
