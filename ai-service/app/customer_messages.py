"""Presentation rules for customer text; internal order references stay intact."""
import re


_BIDI = r"[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]*"
_REFERENCE_BODY = (
    rf"{_BIDI}(?:[#№][ \t]*|n[°º][ \t]*)?CMD-(?:[0-9]+|PENDING){_BIDI}"
)
_ORDER_REFERENCE = re.compile(
    rf"(?<![\w-]){_BIDI}(?:(?P<markup>[*_`~]{{1,2}}){_REFERENCE_BODY}(?P=markup)"
    rf"|{_REFERENCE_BODY}){_BIDI}(?![\w-])",
    re.IGNORECASE,
)
CUSTOMER_ORDER_REPLY_FALLBACK = "واش نقدر نعاونك بشي تفاصيل على الطلبية ديالك؟"


def sanitize_customer_message(text: str) -> str:
    """Remove technical order references only from final text and media captions.

    Do not apply this to tool results, order models, incoming customer messages,
    media URLs, or product IDs. Ordinary product names and codes are deliberately preserved.
    """
    if not _ORDER_REFERENCE.search(text):
        return text
    cleaned = _ORDER_REFERENCE.sub("", text)
    cleaned = re.sub(r"\([ \t]*\)|\[[ \t]*\]|\{[ \t]*\}", "", cleaned)
    cleaned = re.sub(r"[ \t]{2,}", " ", cleaned)
    cleaned = re.sub(r"[ \t]+([.,،])", r"\1", cleaned)
    cleaned = re.sub(r"(?m)^[ \t]+|[ \t]+$", "", cleaned).strip()
    if not re.search(r"[\w\u0600-\u06ff]", cleaned):
        return CUSTOMER_ORDER_REPLY_FALLBACK
    return cleaned
