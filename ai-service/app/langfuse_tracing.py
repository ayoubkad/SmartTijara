import hashlib
import os
import re
from contextlib import contextmanager, nullcontext
from typing import Any, Optional

from langfuse import Langfuse, propagate_attributes


_CLIENT: Optional[Langfuse] = None


_EMAIL_RE = re.compile(r"\b[\w.\-+]+@[\w.\-]+\.\w+\b")
_PHONE_RE = re.compile(r"\b\d{7,15}\b")  # WhatsApp-style digits-only phone numbers


def _sha256(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def safe_user_id(raw_phone: Optional[str]) -> Optional[str]:
    """Stable pseudonymous user identifier for Langfuse."""
    if not raw_phone:
        return None
    normalized = re.sub(r"\D+", "", raw_phone)
    if not normalized:
        return None
    return f"wa:{_sha256(normalized)[:24]}"


def safe_seller_id(raw_seller_id: Optional[str]) -> Optional[str]:
    if not raw_seller_id:
        return None
    return f"seller:{_sha256(raw_seller_id)[:24]}"


def propagate_langfuse_attributes(
    langfuse: Any,
    *,
    session_id: Optional[str] = None,
    user_id: Optional[str] = None,
    tags: Optional[list[str]] = None,
    trace_name: Optional[str] = None,
) -> Any:
    if not langfuse:
        return nullcontext()

    try:
        kwargs = {
            "session_id": session_id,
            "user_id": user_id,
            "tags": tags,
        }
        if trace_name:
            kwargs["trace_name"] = trace_name
        return propagate_attributes(**kwargs)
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


def gemini_usage_details(response: Any) -> Optional[dict[str, int]]:
    """Read provider usage without capturing content or counting cached tokens twice."""
    usage = response.get("usage_metadata") if isinstance(response, dict) else getattr(response, "usage_metadata", None)
    if usage is None:
        return None

    def count(name: str) -> Optional[int]:
        value = usage.get(name) if isinstance(usage, dict) else getattr(usage, name, None)
        return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else None

    details = {}
    prompt = count("prompt_token_count")
    cached = count("cached_content_token_count")
    if prompt is not None:
        details["input"] = max(0, prompt - (cached or 0))
    if cached is not None:
        details["input_cached_tokens"] = cached

    candidates = count("candidates_token_count")
    thoughts = count("thoughts_token_count")
    total = count("total_token_count")
    if candidates is not None or thoughts is not None or (total is not None and prompt is not None):
        # Gemini bills both answer and thinking tokens at the output rate.
        output = (candidates or 0) + (thoughts or 0)
        if thoughts is None and total is not None and prompt is not None:
            # Older google-genai clients omit thinking usage but retain the total.
            output = max(output, total - prompt)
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


def mark_langfuse_observation_error(
    observation: Any, *, status_message: str, status_code: Optional[int] = None
) -> None:
    """Use a fixed error category and optional HTTP code, without provider error content."""
    if isinstance(status_code, int) and not isinstance(status_code, bool) and 100 <= status_code <= 599:
        status_message = f"{status_message} (HTTP {status_code})"
    update_langfuse_observation(observation, level="ERROR", status_message=status_message)


def _capture_content_enabled() -> bool:
    return os.getenv("LANGFUSE_CAPTURE_CONTENT", "false").strip().lower() in {"1", "true", "yes", "y"}


def _masking_function(data: Any, **_kwargs: Any) -> Any:
    """
    Masking is a last line of defense for PII.
    We also avoid sending raw content by default at the call-site.
    """
    if data is None:
        return None

    if isinstance(data, str):
        if not _capture_content_enabled():
            # Replace raw strings with a bounded fingerprint.
            trimmed = data.strip()
            if not trimmed:
                return ""
            return {"_redacted": True, "len": len(data), "sha256": _sha256(data)[:24]}

        masked = _EMAIL_RE.sub("[REDACTED_EMAIL]", data)
        masked = _PHONE_RE.sub("[REDACTED_PHONE]", masked)
        return masked

    if isinstance(data, dict):
        return {k: _masking_function(v) for k, v in data.items()}
    if isinstance(data, list):
        return [_masking_function(v) for v in data]

    return data


def init_langfuse() -> Optional[Langfuse]:
    """Initialize a singleton Langfuse client if keys are present."""
    global _CLIENT
    if _CLIENT is not None:
        return _CLIENT

    public_key = os.getenv("LANGFUSE_PUBLIC_KEY")
    secret_key = os.getenv("LANGFUSE_SECRET_KEY")
    host = os.getenv("LANGFUSE_HOST") or os.getenv("LANGFUSE_BASE_URL")

    if not (public_key and secret_key and host):
        _CLIENT = None
        return None

    flush_at = int(os.getenv("LANGFUSE_FLUSH_AT", "32"))
    flush_interval = float(os.getenv("LANGFUSE_FLUSH_INTERVAL", "1.0"))

    _CLIENT = Langfuse(
        public_key=public_key,
        secret_key=secret_key,
        host=host,
        flush_at=flush_at,
        flush_interval=flush_interval,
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
