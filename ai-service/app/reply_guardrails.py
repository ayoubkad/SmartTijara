"""Reply JSON parsing, media URL validation, catalog formatting, and message intent heuristics."""
from __future__ import annotations

import json
import logging
import re
import sys
from typing import Any, Dict, List, Optional

from app.catalog_retrieval import has_catalog_discovery_intent
from app.customer_messages import sanitize_customer_message
from app.url_validator import is_safe_public_https_url

log = logging.getLogger("app.main")

DEFAULT_HARD_FALLBACK_REPLY = "مرحبا بك! كيف نقدر نعاونك اليوم؟ واش كتقلب على شي منتج معين؟"
ALLOWED_MEDIA_TYPES = frozenset({"image", "video", "audio", "document", "sticker"})
NULL_SYNONYMS = frozenset({"null", "none", "undefined", "n/a", "na", "nil", "false", ""})

PRODUCT_KEYWORDS = [
    "شنو", "عندكم", "وريني", "نصوف", "نشوف", "نقلب", "كنقلب", "محتاج", "خاصني",
    "chno", "chnoo", "andkom", "3andkom", "werini", "nchouf", "nchof", "knqlb", "bghit", "بغيت",
    "بشحال", "شحال", "ثمن", "التمن", "بشال", "بثمن", "بيشحال",
    "bchhal", "chhal", "taman", "themen", "prix", "prx", "bch7al", "ch7al",
    "كاين", "واش", "متوفر", "موجود", "كاينين", "واش كاين", "موجودين",
    "kayn", "wash", "wach", "kin", "dispo", "available", "kaynin",
    "منتجات", "سلعة", "السلعة", "سلع", "موديل", "موديلات", "برودوي", "برودويات", "آرتيكل",
    "produit", "produits", "article", "articles", "model", "models", "سلعتكم",
    "تصاور", "تصويرة", "فيديو", "الوان", "طاي", "مقاس", "شكل", "شكيلات",
    "tsawer", "photo", "photos", "taille", "size", "couleur", "color",
]

LATIN_TOKEN_RE = re.compile(r"[a-zA-Z]+")
ARABIC_LETTER_RE = re.compile(r"[\u0600-\u06ff]")
ALNUM_RE = re.compile(r"[\W_]+", re.UNICODE)
LATIN_VOWELS = set("aeiouy")

CLEAR_SOCIAL_KEYWORDS = [
    "سلام", "salam", "slm", "hello", "bonjour", "bonsoir", "hi",
    "شكرا", "شكراً", "merci", "thanks", "ok", "okay", "واخا",
    "اه", "إيه", "نعم", "لا", "لا لا",
]

ESCALATION_MARKERS = [
    "مول", "صاحب", "المحل", "محال", "محل", "مو محل", "نهضر", "نهدر",
    "عيط", "مشكل", "إدارة", "ادارة", "شي حد", "شكون هنا", "بنادم", "شي واحد", "شي وحد", "شي وحدا", "شي وحدي",
    "تواصلو معايا", "تواصل معايا",
]

_MEDIA_SUFFIX_GROUPS = (
    ((".pdf",), "document"),
    ((".mp4", ".mov", ".avi", ".webm"), "video"),
    ((".mp3", ".ogg", ".wav", ".m4a", ".aac"), "audio"),
)


def _collab(name: str, default: Any) -> Any:
    main_mod = sys.modules.get("app.main")
    return getattr(main_mod, name, default) if main_mod is not None else default


def _sanitize(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")


def detects_escalation_request(text: str) -> bool:
    if not text:
        return False
    lower = text.lower()
    return any(marker in lower for marker in ESCALATION_MARKERS)


def has_product_intent(message: str) -> bool:
    if not message:
        return False
    msg_lower = message.lower()
    if any(keyword in msg_lower for keyword in PRODUCT_KEYWORDS):
        return True
    return has_catalog_discovery_intent(message)


def _longest_latin_consonant_run(token: str) -> int:
    longest = 0
    current = 0
    for char in token.lower():
        if "a" <= char <= "z" and char not in LATIN_VOWELS:
            current += 1
            longest = max(longest, current)
        else:
            current = 0
    return longest


def _has_meaningful_message_cue(text: str, lower: str) -> bool:
    if _collab("detects_escalation_request", detects_escalation_request)(lower):
        return True
    if _collab("has_product_intent", has_product_intent)(lower):
        return True
    if any(keyword in lower for keyword in CLEAR_SOCIAL_KEYWORDS):
        return True
    return bool(ARABIC_LETTER_RE.search(text))


def _is_gibberish_latin_token(token: str) -> bool:
    if len(token) < 6:
        return False
    vowel_ratio = sum(1 for char in token if char in LATIN_VOWELS) / len(token)
    if vowel_ratio < 0.15:
        return True
    return _longest_latin_consonant_run(token) >= 6


def _has_low_signal_latin_tokens(lower: str) -> bool:
    tokens = LATIN_TOKEN_RE.findall(lower)
    if not tokens:
        return False
    if len(tokens) == 1 and _is_gibberish_latin_token(tokens[0]):
        return True
    if not all(len(token) <= 2 for token in tokens):
        return False
    return len("".join(tokens)) >= 6


def is_low_signal_text_message(message: str) -> bool:
    text = (message or "").strip()
    if not text:
        return True
    lower = text.lower()
    if _has_meaningful_message_cue(text, lower):
        return False
    compact = ALNUM_RE.sub("", lower)
    if not compact:
        return True
    if any(char.isdigit() for char in compact):
        return False
    return _has_low_signal_latin_tokens(lower)


def _stock_availability_label(stock: Any) -> str:
    if stock is None:
        return "UnknownStock"
    try:
        if stock > 0:
            return "InStock"
        return "OutOfStock" if stock == 0 else "UnknownStock"
    except TypeError:
        return "UnknownStock"


def _format_catalog_product_line(product: Dict[str, Any]) -> str:
    name = product.get("name") or product.get("title") or "Unknown"
    price = product.get("price", "N/A")
    stock = product.get("stock")
    availability = _stock_availability_label(stock)
    image_url = product.get("cover_image_url") or product.get("image_url") or ""
    image_text = image_url or "غير متوفرة (لا توجد صورة لهذا المنتج)"
    stock_text = stock if stock is not None else "unknown"
    details_text = product.get("description") or "بدون تفاصيل إضافية"
    return (
        f"الاسم: {name} (ID: {product.get('id', '')}) | الثمن: {price}MAD | الصنف: {product.get('category', '')} "
        f"| الحالة: {availability} | stock: {stock_text} "
        f"| التفاصيل: {details_text} | صورة_المنتج: {image_text} "
        f"| gallery_images: {product.get('image_count', 1 if image_url else 0)} "
        f"| has_video: {str(bool(product.get('has_video') or product.get('video'))).lower()} "
        f"| match_scope: {product.get('matched_by', 'search')}"
    )


def format_catalog_tool_result(products: List[Dict[str, Any]]) -> str:
    """Give the model current database facts and the scope of broad matches."""
    if not products:
        return "NO_PRODUCT_MATCH: عذراً، لم يتم العثور على أي منتجات مطابقة في الكتالوج."
    header = "PRODUCT_MATCH: Current catalog facts. Category/browse candidates do not prove unlisted attributes."
    return "\n".join([header, *(_format_catalog_product_line(product) for product in products)])


def history_text_for_buffered_message(msg: Any) -> str:
    if msg.type == "audio":
        return "[رسالة صوتية]"
    if msg.type == "image":
        return "[صورة]"
    return msg.content


def content_first_text(content: Any) -> Optional[str]:
    parts = getattr(content, "parts", None) or []
    if not parts:
        return None
    first_part = parts[0]
    return first_part.get("text") if isinstance(first_part, dict) else getattr(first_part, "text", None)


def _content_matches_expected(content: Any, expected_text: Optional[str]) -> bool:
    actual = (content_first_text(content) or "").strip()
    expected = (expected_text or "").strip()
    return actual == expected


def history_tail_matches(history: List[Any], expected_texts: List[str]) -> bool:
    if not expected_texts or len(history) < len(expected_texts):
        return False
    tail = history[-len(expected_texts):]
    return all(_content_matches_expected(content, expected) for content, expected in zip(tail, expected_texts))


def _safe_decode_json_string(value: str) -> str:
    """Safely decode unicode escape sequences without mojibake on UTF-8 Arabic characters."""
    if not value:
        return ""
    if "\\u" not in value and "\\" not in value:
        return value
    try:
        return re.sub(r"\\u([0-9a-fA-F]{4})", lambda match: chr(int(match.group(1), 16)), value)
    except Exception:
        return value


def _strip_json_syntax_artifacts(text: str) -> str:
    cleaned = re.sub(r'^\s*[\{\[\"\']+\s*', "", text)
    cleaned = re.sub(r'\s*[\}\]\"\'\,]+\s*$', "", cleaned)
    cleaned = re.sub(r'["\']?(?:reply_text|product_id|media_url|media_type)["\']?\s*:\s*', "", cleaned)
    return cleaned.strip().strip('"').strip("'")


def _first_dict_value(data: dict, keys: tuple[str, ...]) -> Any:
    for key in keys:
        value = data.get(key)
        if value:
            return value
    return None


def _extract_reply_fields_from_dict(data: dict, *, include_message: bool = True) -> Optional[tuple[str, Any, Any, Any]]:
    reply_keys = ("reply_text", "reply", "text", "message") if include_message else ("reply_text", "reply", "text")
    reply_text = _first_dict_value(data, reply_keys)
    if not isinstance(reply_text, str):
        return None
    product_id = _first_dict_value(data, ("product_id", "productId"))
    media_url = _first_dict_value(data, ("media_url", "mediaUrl", "image_url"))
    media_type = _first_dict_value(data, ("media_type", "mediaType"))
    return reply_text, product_id, media_url, media_type


def _try_parse_json_reply(cleaned: str) -> Optional[tuple[str, Any, Any, Any]]:
    try:
        data = json.loads(cleaned)
    except Exception:
        return None
    if isinstance(data, dict):
        return _extract_reply_fields_from_dict(data, include_message=True)
    return None


def _try_repair_json_reply(cleaned: str) -> Optional[tuple[str, Any, Any, Any]]:
    json_start = cleaned.find("{")
    if json_start == -1:
        return None
    repaired = re.sub(r',\s*"(?:[^"\\]|\\.)*"?\s*$', "", cleaned[json_start:])
    repaired = re.sub(r",\s*$", "", repaired)
    if not repaired.endswith("}"):
        repaired += "}"
    try:
        data = json.loads(repaired)
    except Exception:
        return None
    if isinstance(data, dict):
        return _extract_reply_fields_from_dict(data, include_message=False)
    return None


def _extract_regex_reply_text(cleaned: str) -> Optional[str]:
    boundary_match = re.search(
        r'["\'](?:reply_text|reply|text|message)["\']\s*:\s*"(.*?)'
        r'(?="\s*,\s*"(?:product_id|productId|media_url|mediaUrl|media_type|mediaType)"\s*:'
        r'|"\s*,\s*"[A-Za-z_][A-Za-z0-9_]*"\s*:'
        r'|"\s*\}'
        r'|\s*$)',
        cleaned,
        re.DOTALL,
    )
    if boundary_match:
        return _safe_decode_json_string(boundary_match.group(1))
    reply_match = re.search(
        r'["\'](?:reply_text|reply|text|message)["\']\s*:\s*["\']((?:[^"\'\\]|\\.)*)["\']', cleaned
    ) or re.search(
        r'["\'](?:reply_text|reply|text|message)["\']\s*:\s*["\']([^"\'\n\r]*)', cleaned
    )
    return _safe_decode_json_string(reply_match.group(1)) if reply_match else None


def _extract_regex_reply(cleaned: str) -> Optional[tuple[str, Optional[str], Optional[str], Optional[str]]]:
    reply_text = _extract_regex_reply_text(cleaned)
    if not reply_text:
        return None
    pid_match = re.search(r'["\'](?:product_id|productId)["\']\s*:\s*["\']([a-zA-Z0-9_-]+)["\']?', cleaned)
    media_match = re.search(
        r'["\'](?:media_url|mediaUrl|image_url)["\']\s*:\s*["\'](https?://[^"\'\s\\]+)["\']', cleaned
    )
    media_type_match = re.search(r'["\'](?:media_type|mediaType)["\']\s*:\s*["\']([a-zA-Z0-9_\-\/]+)["\']', cleaned)
    return (
        reply_text,
        pid_match.group(1).strip() if pid_match else None,
        media_match.group(1).strip() if media_match else None,
        media_type_match.group(1).strip() if media_type_match else None,
    )


def _infer_media_type_from_url(lower_url: str) -> str:
    for suffixes, kind in _MEDIA_SUFFIX_GROUPS:
        if any(lower_url.endswith(ext) for ext in suffixes):
            return kind
    return "image"


def _infer_media_type(media_url: str, media_type: Any) -> str:
    raw_type = str(media_type).strip().lower() if media_type is not None else ""
    if raw_type in ALLOWED_MEDIA_TYPES:
        return raw_type
    if raw_type in ("photo", "picture", "img") or raw_type.startswith("image/"):
        return "image"
    return _infer_media_type_from_url(media_url.lower())


def _clean_optional_reply_value(value: Any) -> Optional[str]:
    if value is None:
        return None
    text = str(value).strip()
    return None if text.lower() in NULL_SYNONYMS else text


def _finalize_parsed_reply(
    reply_fields: tuple[Any, Any, Any, Any],
    raw_for_log: str = "",
) -> tuple[str, Optional[str], Optional[str], Optional[str]]:
    raw_reply, product_id, media_url, media_type = reply_fields
    reply_str = raw_reply if isinstance(raw_reply, str) else str(raw_reply)
    cleaned_reply = sanitize_customer_message(_strip_json_syntax_artifacts(reply_str.strip()))

    clean_alphanumeric = re.sub(r"[^\w\s\u0600-\u06FF]", "", cleaned_reply).strip()
    if not cleaned_reply or len(clean_alphanumeric) < 3:
        snippet = _sanitize(raw_for_log[:200] if raw_for_log else "N/A")
        log.error("🚨 All reply parsing/recovery stages yielded empty/garbled text. Triggering hard Darija fallback. Raw snippet=%s", snippet)
        return (DEFAULT_HARD_FALLBACK_REPLY, None, None, None)

    pid = _clean_optional_reply_value(product_id)
    m_url = _clean_optional_reply_value(media_url)
    m_type = _infer_media_type(m_url, media_type) if m_url else None

    if m_url and not _collab("is_safe_public_https_url", is_safe_public_https_url)(m_url):
        log.warning("SSRF Guard: Rejected unsafe media_url from LLM: %s", _sanitize(m_url))
        return (cleaned_reply, pid, None, None)
    return (cleaned_reply, pid, m_url, m_type)


def _strip_markdown_fence(raw_text: str) -> str:
    cleaned = raw_text.strip()
    if not cleaned.startswith("```"):
        return cleaned
    fence_match = re.match(r"^```(?:json)?\s*([\s\S]*?)\s*```$", cleaned, re.IGNORECASE)
    return fence_match.group(1).strip() if fence_match else cleaned


def parse_agent_reply(raw_text: str) -> tuple[str, Optional[str], Optional[str], Optional[str]]:
    """Parse model output into (reply_text, product_id, media_url, media_type) with layered fallback recovery."""
    if not raw_text or not isinstance(raw_text, str):
        return (DEFAULT_HARD_FALLBACK_REPLY, None, None, None)
    cleaned = _strip_markdown_fence(raw_text)
    for stage_label, parser in (
        ("Reply parsed via direct json.loads (Stage 1)", _try_parse_json_reply),
        ("Reply parsed via auto-repair (Stage 2)", _try_repair_json_reply),
        ("Reply parsed via regex lookahead boundary (Stage 3)", _extract_regex_reply),
    ):
        parsed = parser(cleaned)
        if parsed is not None:
            log.debug(stage_label)
            return _finalize_parsed_reply(parsed, raw_for_log=cleaned)
    fallback_text = _strip_json_syntax_artifacts(cleaned)
    log.warning("Reply parsed via raw text fallback sanitizer (Stage 4)")
    return _finalize_parsed_reply((fallback_text, None, None, None), raw_for_log=cleaned)


def _product_image_url(product: Dict[str, Any]) -> str:
    return (product.get("cover_image_url") or product.get("image_url") or "").strip()


def _matches_name_or_title(product: Dict[str, Any], pid_clean: str) -> bool:
    name = (product.get("name") or "").strip().lower()
    title = (product.get("title") or "").strip().lower()
    return name == pid_clean or title == pid_clean


def _match_product_by_id_or_name(products_list: List[Dict[str, Any]], product_id: str) -> Optional[Dict[str, Any]]:
    pid_clean = str(product_id).strip().lower()
    by_id = next((p for p in products_list if str(p.get("id", "")).lower() == pid_clean), None)
    if by_id is not None:
        return by_id
    return next((p for p in products_list if _matches_name_or_title(p, pid_clean)), None)


def _validate_explicit_product_media(
    products_list: List[Dict[str, Any]], product_id: str, cleaned_url: str
) -> tuple[Optional[str], Optional[str]]:
    target_product = _match_product_by_id_or_name(products_list, product_id)
    if not target_product:
        log.warning("Image Guard: product_id %s not found in available products", _sanitize(product_id))
        return None, None
    expected_img = _product_image_url(target_product)
    if expected_img and expected_img == cleaned_url:
        return cleaned_url, "image"
    log.warning(
        "Image Guard: Product %s image mismatch (expected '%s', got '%s')",
        _sanitize(product_id), _sanitize(expected_img), _sanitize(cleaned_url),
    )
    return None, None


def _is_product_mentioned_in_reply(product: Dict[str, Any], reply_lower: str) -> bool:
    name = (product.get("name") or "").strip().lower()
    title = (product.get("title") or "").strip().lower()
    if name and name in reply_lower:
        return True
    return bool(title and title in reply_lower)


def _validate_fallback_product_media(
    products_list: List[Dict[str, Any]], cleaned_url: str, reply_text: Optional[str]
) -> tuple[Optional[str], Optional[str]]:
    matching_products = [p for p in products_list if _product_image_url(p) == cleaned_url]
    if not matching_products:
        log.warning("Image Leak Guard: media_url does not belong to any available product in this turn: %s", _sanitize(cleaned_url))
        return None, None
    if reply_text and len(products_list) > 1:
        reply_lower = reply_text.lower()
        if not any(_is_product_mentioned_in_reply(p, reply_lower) for p in matching_products):
            log.warning("Image Leak Guard: media_url belongs to a product not mentioned in reply: %s", _sanitize(cleaned_url))
            return None, None
    return cleaned_url, "image"


def validate_media_url_against_products(
    media_url: Optional[str],
    product_id: Optional[str] = None,
    available_products: Optional[List[Dict[str, Any]]] = None,
    reply_text: Optional[str] = None,
) -> tuple[Optional[str], Optional[str]]:
    """Verify media URL is a safe public HTTPS URL belonging to a grounded turn product."""
    if not media_url or not isinstance(media_url, str):
        return None, None
    cleaned_url = media_url.strip()
    if not _collab("is_safe_public_https_url", is_safe_public_https_url)(cleaned_url):
        log.warning("SSRF Guard: Rejected unsafe media_url from LLM: %s", _sanitize(cleaned_url))
        return None, None
    products_list = available_products or []
    if not products_list:
        log.warning("Image Guard: No products available in turn; suppressing media_url: %s", _sanitize(cleaned_url))
        return None, None
    if product_id:
        return _validate_explicit_product_media(products_list, product_id, cleaned_url)
    return _validate_fallback_product_media(products_list, cleaned_url, reply_text)
