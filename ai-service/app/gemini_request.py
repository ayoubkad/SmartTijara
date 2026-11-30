"""Normalize generateContent requests for Gemini 3 and the 2.5 aliases rerouted onto it.

Gemini 3.5 Flash-Lite rejects ``thinking_budget`` (including 0) and, together with
later Gemini models, ignores ``temperature`` / ``top_p`` / ``top_k`` and rejects a
request whose last non-empty turn is a model turn. Function-call turns must be
replayed with their original parts so ``thought_signature`` survives.

See:
https://ai.google.dev/gemini-api/docs/changelog (2026-11-02 reroute)
https://ai.google.dev/gemini-api/docs/gemini-3 (3.5 Flash-Lite migration)
https://docs.cloud.google.com/gemini-enterprise-agent-platform/models/thinking/thought-signatures
"""
from __future__ import annotations

import re
import sys
from typing import Any, Optional

from google.genai import types

# Exact model ids the Gemini API reroutes on 2026-12-01. Suffixes such as
# ``gemini-2.5-flash-lite`` are a different model and are not in this set.
_REROUTED_GEMINI3_ALIASES = frozenset({
    "gemini-2.5-flash",
    "gemini-2.5-pro",
})
_GEMINI_MAJOR = re.compile(r"^gemini-(\d+)(?:\.\d+)?(?:-.+)?$")
_SAMPLING_FIELDS = ("temperature", "top_p", "top_k")


def canonical_gemini_model_name(model_name: Optional[str]) -> str:
    name = (model_name or "").strip()
    if name.lower().startswith("models/"):
        name = name.split("/", 1)[1]
    return name


def configured_gemini_model() -> str:
    """Model id the process will actually send. ``GEMINI_MODEL`` stays the default."""
    main_mod = sys.modules.get("app.main")
    if main_mod is not None and getattr(main_mod, "GEMINI_MODEL", None):
        return str(main_mod.GEMINI_MODEL)
    clients = sys.modules.get("app.llm_clients")
    if clients is not None and getattr(clients, "GEMINI_MODEL", None):
        return str(clients.GEMINI_MODEL)
    return "gemini-2.5-flash"


def uses_gemini3_request_shape(model_name: Optional[str]) -> bool:
    """True for Gemini 3+ and for 2.5 ids that the API reroutes onto Gemini 3."""
    name = canonical_gemini_model_name(model_name).lower()
    if name in _REROUTED_GEMINI3_ALIASES:
        return True
    match = _GEMINI_MAJOR.fullmatch(name)
    return bool(match and int(match.group(1)) >= 3)


def _active_model(model_name: Optional[str]) -> str:
    return configured_gemini_model() if model_name is None else model_name


def thinking_config_for_disabled_reasoning(model_name: Optional[str] = None) -> Optional[types.ThinkingConfig]:
    """Closest equivalent of Gemini 2.5 ``thinking_budget=0`` for the active model."""
    fields = types.ThinkingConfig.model_fields
    if uses_gemini3_request_shape(_active_model(model_name)):
        if "thinking_level" not in fields:
            return None
        return types.ThinkingConfig(thinking_level="minimal")
    if "thinking_budget" in fields:
        return types.ThinkingConfig(thinking_budget=0)
    return None


def sampling_kwargs(temperature: float, model_name: Optional[str] = None) -> dict[str, float]:
    """Sampling fields still honored by Gemini 2.5. Gemini 3 requests omit them."""
    if uses_gemini3_request_shape(_active_model(model_name)):
        return {}
    return {"temperature": temperature}


def _explicit_thinking_level(thinking: Any) -> Optional[str]:
    level = getattr(thinking, "thinking_level", None)
    value = getattr(level, "value", level)
    if value in (None, "", "THINKING_LEVEL_UNSPECIFIED"):
        return None
    return str(value)


def _level_replacing_budget(thinking: Any) -> str:
    explicit = _explicit_thinking_level(thinking)
    if explicit is not None:
        return explicit
    budget = getattr(thinking, "thinking_budget", None)
    try:
        numeric = 0 if budget is None else int(budget)
    except (TypeError, ValueError):
        numeric = 0
    # ``0`` disables thinking on Gemini 2.5. Flash-Lite's matching level is minimal.
    return "minimal" if numeric <= 0 else "low"


def _thinking_replacement(thinking: Any) -> Optional[types.ThinkingConfig]:
    """A budget-free Gemini 3 thinking config, or None when nothing must change."""
    if thinking is None or "thinking_level" not in types.ThinkingConfig.model_fields:
        return None
    if getattr(thinking, "thinking_budget", None) is None:
        return None
    kwargs: dict[str, Any] = {"thinking_level": _level_replacing_budget(thinking).lower()}
    include_thoughts = getattr(thinking, "include_thoughts", None)
    if include_thoughts is not None:
        kwargs["include_thoughts"] = include_thoughts
    return types.ThinkingConfig(**kwargs)


def prepare_gemini_config(model_name: Optional[str], config: Any) -> Any:
    """Drop sampling params and ``thinking_budget`` before a Gemini 3 request."""
    if config is None or not isinstance(config, types.GenerateContentConfig):
        return config
    if not uses_gemini3_request_shape(model_name):
        return config
    updates: dict[str, Any] = {}
    replacement = _thinking_replacement(getattr(config, "thinking_config", None))
    if replacement is not None:
        updates["thinking_config"] = replacement
    for field in _SAMPLING_FIELDS:
        if getattr(config, field, None) is not None:
            updates[field] = None
    if not updates:
        return config
    return config.model_copy(update=updates)


def _content_role(content: Any) -> Optional[str]:
    role = content.get("role") if isinstance(content, dict) else getattr(content, "role", None)
    if role is None:
        return None
    return str(role).strip().lower()


def _content_parts(content: Any) -> list[Any]:
    parts = content.get("parts") if isinstance(content, dict) else getattr(content, "parts", None)
    if not isinstance(parts, (list, tuple)):
        return []
    return list(parts)


def _part_field(part: Any, name: str) -> Any:
    if isinstance(part, dict):
        if part.get(name) is not None:
            return part[name]
        camel = "".join(segment.capitalize() if index else segment for index, segment in enumerate(name.split("_")))
        return part.get(camel)
    return getattr(part, name, None)


def _is_function_response_turn(content: Any) -> bool:
    return any(_part_field(part, "function_response") is not None for part in _content_parts(content))


def _is_model_prefill(content: Any) -> bool:
    return _content_role(content) == "model" and not _is_function_response_turn(content)


def _is_accepted_final_turn(content: Any) -> bool:
    if _is_function_response_turn(content):
        return True
    return _content_role(content) in {None, "user"}


def _eligible_gemini3_contents(model_name: Optional[str], contents: Any) -> bool:
    if not isinstance(contents, list):
        return False
    if not contents:
        return False
    return uses_gemini3_request_shape(model_name)


def _index_after_trailing_prefills(contents: list[Any]) -> int:
    end = len(contents)
    while end > 0:
        if not _is_model_prefill(contents[end - 1]):
            return end
        end -= 1
    return end


def _prefix_can_end_the_request(contents: list[Any], end: int) -> bool:
    if end == 0:
        return False
    return any(_is_accepted_final_turn(item) for item in contents[:end])


def prepare_gemini_contents(model_name: Optional[str], contents: Any) -> Any:
    """Drop a trailing model prefill when an earlier user or function response remains."""
    if not _eligible_gemini3_contents(model_name, contents):
        return contents
    end = _index_after_trailing_prefills(contents)
    if end == len(contents):
        return contents
    if not _prefix_can_end_the_request(contents, end):
        return contents
    return contents[:end]


def prepare_gemini_request(model_name: Optional[str], contents: Any, config: Any) -> tuple[Any, Any]:
    return prepare_gemini_contents(model_name, contents), prepare_gemini_config(model_name, config)


def model_turn_preserving_signatures(content: Any) -> Any:
    """Replay the model's own content, including thought signatures and thought parts."""
    if isinstance(content, dict):
        preserved: Any = types.Content.model_validate(content)
    elif isinstance(content, types.Content):
        preserved = content.model_copy(deep=True)
    else:
        preserved = content
    if isinstance(preserved, dict):
        preserved["role"] = "model"
        return preserved
    try:
        preserved.role = "model"
    except (AttributeError, TypeError, ValueError):
        return content
    return preserved
