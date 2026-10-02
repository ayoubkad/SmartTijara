import hashlib
import os
import re
from typing import Any, Optional

from langfuse import Langfuse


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
) -> None:
    if not langfuse:
        return

    try:
        kwargs = {
            "session_id": session_id,
            "user_id": user_id,
            "tags": tags,
        }
        if trace_name:
            kwargs["trace_name"] = trace_name
        langfuse.propagate_attributes(**kwargs)
    except Exception:
        pass


def start_langfuse_observation(langfuse: Any, **kwargs: Any) -> Any:
    if not langfuse:
        return None
    try:
        return langfuse.start_as_current_observation(**kwargs)
    except Exception:
        return None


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
            # Mark the observation failed without exporting provider messages or URLs.
            safe_exception = RuntimeError(type(exc).__name__)
            observation_cm.__exit__(type(safe_exception), safe_exception, None)
    except Exception:
        pass


def update_langfuse_observation(observation: Any, **kwargs: Any) -> None:
    if not observation:
        return
    try:
        observation.update(**kwargs)
    except Exception:
        pass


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
