"""Hybrid browse versus inspect media directives. Gateway resolves the actual assets."""
from __future__ import annotations

import json
import re
import uuid
from typing import Any


_VISUAL = re.compile(
    r"(?:فيديو|ڤيديو|vidéo|video|تصويرة|تصاور|صور[ةه]?|tswira|tsawer|photo|image|picture)",
    re.IGNORECASE,
)
_VIDEO_CUE = re.compile(r"(?:فيديو|ڤيديو|\bvidéo\b|\bvideo\b)", re.IGNORECASE)
_MODES = {"NONE", "COVER", "GALLERY"}


def explicit_visual_request(text: str | None) -> bool:
    if not isinstance(text, str) or not text.strip():
        return False
    from app.instagram_reply import explicit_image_request
    if explicit_image_request(text):
        return True
    return _has_video_visual_cue(text)


def _has_video_visual_cue(text: str) -> bool:
    if _VISUAL.search(text) is None:
        return False
    return _VIDEO_CUE.search(text) is not None


def _uuid(value: Any) -> str | None:
    try:
        parsed = uuid.UUID(str(value))
    except (ValueError, TypeError, AttributeError):
        return None
    return str(parsed)


def _image_count(product: dict[str, Any]) -> int:
    images = product.get("images")
    if isinstance(images, list) and images:
        return len(images)
    has_cover = bool(product.get("cover_image_url") or product.get("image_url"))
    return 1 if has_cover else 0


def _has_video_dict(product: dict[str, Any]) -> bool:
    video = product.get("video")
    return isinstance(video, dict) and bool(video)


def _stats(product: dict[str, Any] | None) -> tuple[int, bool]:
    if not isinstance(product, dict):
        return 0, False
    return _image_count(product), _has_video_dict(product)


def _extract_json_dict(raw_text: str | None) -> dict[str, Any] | None:
    if not isinstance(raw_text, str) or "media_mode" not in raw_text:
        return None
    try:
        payload = json.loads(raw_text[raw_text.find("{") : raw_text.rfind("}") + 1])
    except (ValueError, TypeError):
        return None
    return payload if isinstance(payload, dict) else None


def _parse_browse_uuid_list(raw_browse: Any) -> list[str]:
    if not isinstance(raw_browse, list):
        return []
    result: list[str] = []
    for item in raw_browse[:3]:
        parsed = _uuid(item)
        if parsed is not None:
            result.append(parsed)
    return result


def parse_model_media_mode(raw_text: str | None) -> tuple[str | None, list[str]]:
    payload = _extract_json_dict(raw_text)
    if payload is None:
        return None, []
    mode = payload.get("media_mode")
    if mode not in _MODES:
        return None, []
    return mode, _parse_browse_uuid_list(payload.get("browse_product_ids"))


def _none_directive() -> dict[str, Any]:
    return {
        "media_mode": "NONE",
        "browse_product_ids": [],
        "focused_product_id": None,
        "media_asset_count": 0,
        "media_has_video": False,
    }


def _normalize_catalog(products: list[dict[str, Any]] | None) -> list[dict[str, Any]]:
    if not products:
        return []
    return [product for product in products if isinstance(product, dict)]


def _known_catalog_ids(catalog: list[dict[str, Any]]) -> set[str]:
    ids = {_uuid(product.get("id")) for product in catalog}
    ids.discard(None)
    return ids  # type: ignore[return-value]


def _catalog_top_ids(catalog: list[dict[str, Any]]) -> list[str]:
    return [str(product.get("id")) for product in catalog[:3]]


def _infer_visual_directive_inputs(
    focused: str | None,
    known: set[str],
    catalog: list[dict[str, Any]],
) -> tuple[str | None, str | None, list[str]]:
    if focused and focused in known:
        return "GALLERY", focused, []
    if 2 <= len(catalog) <= 3:
        return "COVER", focused, _catalog_top_ids(catalog)
    if len(catalog) == 1:
        return "GALLERY", _uuid(catalog[0].get("id")), []
    return None, focused, []


def _resolve_browse_directive(
    browse: list[str],
    known: set[str],
    catalog: list[dict[str, Any]],
) -> dict[str, Any]:
    valid_browse = [item for item in browse if item in known][:3]
    if not valid_browse and 2 <= len(catalog) <= 3:
        valid_browse = _catalog_top_ids(catalog)
    if not valid_browse:
        return _none_directive()
    return {
        "media_mode": "COVER",
        "browse_product_ids": valid_browse,
        "focused_product_id": None,
        "media_asset_count": len(valid_browse),
        "media_has_video": False,
    }


def _find_product_by_id(focused: str, catalog: list[dict[str, Any]]) -> dict[str, Any] | None:
    for product in catalog:
        if _uuid(product.get("id")) == focused:
            return product
    return None


def _resolve_inspect_directive(focused: str, catalog: list[dict[str, Any]]) -> dict[str, Any]:
    selected = _find_product_by_id(focused, catalog)
    count, has_video = _stats(selected)
    return {
        "media_mode": "GALLERY",
        "browse_product_ids": [],
        "focused_product_id": focused,
        "media_asset_count": count,
        "media_has_video": has_video,
    }


def hybrid_media_directive(
    message_text: str | None,
    product_id: str | None,
    products: list[dict[str, Any]] | None,
    model_text: str | None = None,
) -> dict[str, Any]:
    """COVER for a 2-3 product browse, GALLERY when one product is inspected."""
    catalog = _normalize_catalog(products)
    known = _known_catalog_ids(catalog)
    mode, browse = parse_model_media_mode(model_text)
    focused = _uuid(product_id)
    if mode is None and explicit_visual_request(message_text):
        mode, focused, browse = _infer_visual_directive_inputs(focused, known, catalog)
    if mode == "COVER":
        return _resolve_browse_directive(browse, known, catalog)
    if mode == "GALLERY" and focused in known:
        return _resolve_inspect_directive(focused, catalog)
    return _none_directive()


def uses_gateway_media_fanout(directive: dict[str, Any]) -> bool:
    mode = directive.get("media_mode")
    if mode == "COVER":
        return bool(directive.get("browse_product_ids"))
    if mode == "GALLERY":
        return directive.get("media_asset_count", 0) > 1 or bool(directive.get("media_has_video"))
    return False
