"""Shared, non-commercial fallback policy and safe provider retry hints."""
import math
import re
import time
from datetime import timezone
from email.utils import parsedate_to_datetime
from enum import Enum


class AiGenerationOutcome(str, Enum):
    SUCCESS = "SUCCESS"
    DEGRADED = "DEGRADED"
    FAILED = "FAILED"


TRANSIENT_FAILURES = frozenset({"QUOTA_OR_RATE_LIMIT", "TEMPORARY_PROVIDER_ERROR", "TIMEOUT"})
SAFE_REPLIES = {
    "fr": "Désolé, je ne peux pas te répondre avec précision pour le moment. Renvoie-moi ta question un peu plus tard 🙏",
    "ar": "سمح ليا، ما قدرتش نجاوبك بدقة دابا. عاود صيفط ليا السؤال من بعد شوية 🙏",
    "en": "Sorry, I can't answer accurately right now. Please send your question again a little later 🙏",
}


def safe_fallback_reply(text, preferred_language=None, seller_instructions=""):
    """Use small explicit language cues; ambiguous text keeps seller/default language.

    The existing sales prompt defaults to Darija. There is no existing language
    detector or seller locale column, so this does not introduce a classifier.
    """
    value = str(text or "").casefold()
    if re.search(r"[\u0600-\u06ff]", value) or re.search(r"\b(salam|bghit|wach|ch7al|chhal|3afak|ach|fin|kayn)\b", value):
        language = "ar"
    elif re.search(r"\b(bonjour|salut|voudrais|pouvez|quel|quelle|quels|quelles|disponible|prix|taille|couleur|merci|produit)\b", value):
        language = "fr"
    elif re.search(r"\b(hello|please|would|price|available|colour|color|size)\b", value):
        language = "en"
    else:
        preference = str(preferred_language or "").casefold()
        if preference in {"darija", "ar", "arabic"}: preference = "ar"
        if preference not in SAFE_REPLIES:
            instructions = str(seller_instructions or "").casefold()
            if re.search(r"(?:langue|language)\s*[:=]\s*(?:fr|français|french)\b|(?:réponds|répondre|respond)\s+(?:toujours\s+)?en\s+français", instructions):
                preference = "fr"
            elif re.search(r"(?:langue|language)\s*[:=]\s*(?:en|english)\b", instructions):
                preference = "en"
            else:
                preference = "ar"
        language = preference
    return SAFE_REPLIES[language], language


def provider_retry_delay(error, now=None):
    """Read only official headers/typed durations; never stringify provider errors.

    A provider minimum is not clamped to a local budget. The caller skips the
    retry if it cannot wait that long safely. Full provider bodies are not logged.
    """
    now = time.time() if now is None else now
    candidates = []
    response = getattr(error, "response", None)
    headers = getattr(response, "headers", None)
    header = headers.get("Retry-After") if headers is not None else None
    if isinstance(header, str):
        value = header.strip()
        if re.fullmatch(r"[0-9]+", value):
            # Extremely long valid integers still exceed any local turn budget.
            candidates.append((float(value) if len(value) < 300 else math.inf, "RETRY_AFTER"))
        else:
            try:
                date = parsedate_to_datetime(value)
                if date.tzinfo is None: date = date.replace(tzinfo=timezone.utc)
                candidates.append((max(0.0, date.timestamp()-now), "RETRY_AFTER"))
            except (TypeError, ValueError, OverflowError):
                pass
    details = getattr(error, "details", None)
    if isinstance(details, dict):
        nested = details.get("error", details)
        entries = nested.get("details", []) if isinstance(nested, dict) else []
    else:
        entries = []
    if isinstance(entries, list):
        for item in entries:
            if not isinstance(item, dict) or item.get("@type") != "type.googleapis.com/google.rpc.RetryInfo":
                continue
            value = item.get("retryDelay")
            if isinstance(value, str) and re.fullmatch(r"[0-9]+(?:\.[0-9]{1,9})?s", value):
                number = value[:-1]
                candidates.append((float(number) if len(number) < 300 else math.inf, "RETRY_INFO"))
    return max(candidates, key=lambda candidate: candidate[0]) if candidates else (None, "NONE")
