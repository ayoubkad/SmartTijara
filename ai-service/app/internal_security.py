"""Internal service-to-service secret validation and gateway header injection."""
from __future__ import annotations

import hmac
import os
import sys
from typing import Any, Optional

from fastapi import HTTPException, Request

_LEGACY_DEFAULT_INTERNAL_SECRET = "smarttijara-internal-service-secret-at-least-32-chars-2026!"
_DEFAULT_INTERNAL_HEADER = "X-SmartTijara-Internal-Secret"
_GATEWAY_STRIP_SUFFIXES = ("/api/internal/chat/send-reply", "/api/internal/chat/get-media")
_PLACEHOLDER_PREFIXES = ("default-",)
_PLACEHOLDER_SUBSTRINGS = ("change-me", "example-")
_PLACEHOLDER_EXACT = frozenset({"", "secret", _LEGACY_DEFAULT_INTERNAL_SECRET})


def _main_override(name: str, default: Any) -> Any:
    main_mod = sys.modules.get("app.main")
    return getattr(main_mod, name, default) if main_mod is not None else default


def resolve_internal_service_config() -> tuple[str, str]:
    header_name = os.getenv("SMARTTIJARA_INTERNAL_API_HEADER", _DEFAULT_INTERNAL_HEADER)
    secret = os.getenv("SMARTTIJARA_INTERNAL_API_SECRET") or os.getenv("INTERNAL_SERVICE_SECRET") or ""
    return header_name, secret


def get_gateway_internal_base_url() -> str:
    gateway_url = os.getenv("GATEWAY_INTERNAL_URL", "http://api-gateway:8080").rstrip("/")
    for suffix in _GATEWAY_STRIP_SUFFIXES:
        if gateway_url.endswith(suffix):
            return gateway_url[:-len(suffix)]
    return gateway_url


def _has_placeholder_marker(lowered: str) -> bool:
    if lowered in _PLACEHOLDER_EXACT:
        return True
    if any(lowered.startswith(prefix) for prefix in _PLACEHOLDER_PREFIXES):
        return True
    return any(marker in lowered for marker in _PLACEHOLDER_SUBSTRINGS)


def _is_placeholder_internal_secret(secret: str) -> bool:
    if len(secret.encode("utf-8")) < 32:
        return True
    return _has_placeholder_marker(secret.strip().lower())


def get_gateway_internal_headers() -> dict[str, str]:
    header_name, secret = resolve_internal_service_config()
    return {header_name: secret} if secret else {}


def _secrets_match(expected: str, supplied: str) -> bool:
    if _is_placeholder_internal_secret(expected) or not supplied:
        return False
    return hmac.compare_digest(expected.encode("utf-8"), supplied.encode("utf-8"))


def require_internal_service_secret(request: Request) -> None:
    header_name, raw_secret = resolve_internal_service_config()
    supplied = (request.headers.get(header_name) or "").strip()
    if not _secrets_match(raw_secret.strip(), supplied):
        raise HTTPException(
            status_code=401,
            detail="Internal service authentication is required.",
            headers={"Cache-Control": "no-store"},
        )


def _append_list_header(merged: list[tuple[str, str]], key: str, value: str) -> None:
    target = key.lower()
    if not any(existing_key.lower() == target for existing_key, _ in merged):
        merged.append((key, value))


def _merge_dict_headers(headers: dict[str, str], internal_headers: dict[str, str]) -> dict[str, str]:
    merged = dict(headers)
    for key, value in internal_headers.items():
        merged.setdefault(key, value)
    return merged


def _merge_list_headers(headers: list[tuple[str, str]], internal_headers: dict[str, str]) -> list[tuple[str, str]]:
    merged = list(headers)
    for key, value in internal_headers.items():
        _append_list_header(merged, key, value)
    return merged


def _merge_gateway_headers(headers: Any, internal_headers: dict[str, str]) -> Any:
    if headers is None:
        return dict(internal_headers)
    if isinstance(headers, dict):
        return _merge_dict_headers(headers, internal_headers)
    if isinstance(headers, list):
        return _merge_list_headers(headers, internal_headers)
    return headers


def _is_gateway_url(url: str, gateway_base: str) -> bool:
    return url == gateway_base or url.startswith(gateway_base + "/")


def _inject_internal_auth_headers(
    url: str,
    kwargs: dict,
    *,
    base_url: Optional[str] = None,
) -> dict:
    gateway_base = base_url if base_url is not None else _main_override("get_gateway_internal_base_url", get_gateway_internal_base_url)()
    if not _is_gateway_url(url, gateway_base):
        return kwargs
    internal_headers = _main_override("get_gateway_internal_headers", get_gateway_internal_headers)()
    if internal_headers:
        kwargs["headers"] = _merge_gateway_headers(kwargs.get("headers"), internal_headers)
    return kwargs
