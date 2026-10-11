"""Semantic policy for authoritative Instagram sources, not a provider parser.

Kinds are persisted by the gateway from documented webhook structures. This
module never downloads URLs, guesses contact cards, or derives a phone from an
Instagram identifier. The provider-failure fallback policy remains separate.
"""
from dataclasses import dataclass
import re

from app.ai_fallback import safe_fallback_reply

KINDS = frozenset({"SUPPORTED_TEXT", "SUPPORTED_MEDIA", "AUXILIARY_EVENT",
                   "UNSUPPORTED_MEDIA", "IGNORED_EVENT", "UNKNOWN_EVENT"})
LEGACY_ATTACHMENT = "[Pièce jointe Instagram — consultez Instagram pour la lire]"
UNREAD_INSTRUCTION = (
    "Machine context: additional Instagram content accompanied this turn, but "
    "it was NOT interpreted. You have NOT seen or heard any attachment, shared "
    "post, story or unknown rich event. Use only the customer-authored text and "
    "the admissible conversation history. Never infer attachment contents, "
    "colours, products, quantities or delivery details. If the question depends "
    "on unavailable content, ask for a written product name, reference, colour "
    "or description. Do not submit or amend an order using that content."
)
CLARIFICATIONS = {
    "fr": "Je ne peux pas interpréter ce contenu Instagram. Peux-tu décrire ta demande par écrit, avec le nom du produit ou sa référence ?",
    "ar": "ما قدرتش نقرا هاد المحتوى فـ إنستغرام. عافاك وصف ليا شنو بغيتي بالكتابة، وذكر اسم المنتج ولا المرجع ديالو.",
    "en": "I can't interpret this Instagram content. Please describe your request in writing, including the product name or reference.",
}


def authoritative_kind(source):
    kind = source.get("sourceKind")
    if kind is None:
        # Compatibility with old SQL claims. Their generic label has lost its
        # real provider type; never promote it into a known image/media.
        content = source.get("content")
        return "SUPPORTED_TEXT" if isinstance(content, str) and content.strip() and content != LEGACY_ATTACHMENT else "UNKNOWN_EVENT"
    if kind not in KINDS:
        return "UNKNOWN_EVENT"
    if kind == "SUPPORTED_TEXT" and not str(source.get("content") or "").strip():
        return "UNKNOWN_EVENT"
    return kind


@dataclass
class InstagramBatch:
    text_sources: list
    counts: dict
    uninterpreted_source_count: int


def partition_sources(sources):
    text = []
    counts = {kind: 0 for kind in KINDS}
    unread = 0
    for source in sources:
        kind = authoritative_kind(source)
        counts[kind] += 1
        if kind == "SUPPORTED_TEXT":
            text.append(source)
            count = source.get("attachmentCount") or 0
            if (isinstance(count, int) and count > 0) or source.get("sourceSubtype") in {"META_UNSUPPORTED", "MIXED", "UNKNOWN", "STORY_REPLY"}:
                unread += 1
        elif kind in {"UNSUPPORTED_MEDIA", "UNKNOWN_EVENT", "SUPPORTED_MEDIA"}:
            # No Instagram media reader is implemented. A future capability
            # must be added explicitly, rather than silently treating it as text.
            unread += 1
    return InstagramBatch(text, counts, unread)


def media_dependent_question(text):
    """Conservative explicit references to unavailable content, not a media detector.

    This never classifies provider events or recognizes a phone number. A
    question about 'this colour' next to unread content receives clarification
    instead of an ungrounded product/colour answer or a checkout tool call.
    """
    return bool(re.search(
        r"\b(?:this|that)\s+(?:colou?r|picture|photo|image|video|audio)\b"
        r"|\b(?:cette|cet|ce)\s+(?:couleur|photo|image|vidéo|video|audio)\b"
        r"|(?:هاد|هذا|هذه|هاذ)\s*(?:اللون|الصورة|الصوت|الفيديو)",
        text or "", re.IGNORECASE))


def clarification_language(text_sources, history, seller_instructions):
    text = " ".join(source["content"] for source in text_sources)
    if not text:
        text = next((item.get("content", "") for item in reversed(history)
                     if item.get("role") == "CUSTOMER" and isinstance(item.get("content"), str)), "")
    _, language = safe_fallback_reply(text, seller_instructions=seller_instructions)
    return language


def safe_clarification(text_sources, history, seller_instructions):
    return CLARIFICATIONS[clarification_language(text_sources, history, seller_instructions)]
