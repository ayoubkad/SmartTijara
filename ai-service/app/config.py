import os
import re
from typing import Dict, Any
from urllib.parse import urlsplit

# Embedding & Search
EMBEDDING_MODEL_VERSION = "multilingual-e5-base-v1"
EMBEDDING_DIMENSIONS = 768
VECTOR_SEARCH_MAX_DISTANCE = float(os.getenv("VECTOR_SEARCH_MAX_DISTANCE", "0.45"))
SMALL_CATALOG_THRESHOLD = int(os.getenv("SMALL_CATALOG_THRESHOLD", "35"))
HYBRID_SEARCH_CACHE_KEY_PREFIX = "smarttijara:search:cache:"
HYBRID_SEARCH_CACHE_TTL_SEC = 60

# Redis & Network Timeouts
REDIS_SOCKET_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_TIMEOUT_SECONDS", "10.0"))
REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS = float(os.getenv("REDIS_SOCKET_CONNECT_TIMEOUT_SECONDS", "5.0"))
REDIS_RETRY_ON_TIMEOUT = os.getenv("REDIS_RETRY_ON_TIMEOUT", "false").lower() == "true"
INTERNAL_HTTP_TIMEOUT_SECONDS = float(os.getenv("INTERNAL_HTTP_TIMEOUT_SECONDS", "15.0"))

# Media & Sanitization
ALLOWED_MEDIA_TYPES = frozenset({"image", "video", "audio", "document", "sticker"})
NULL_SYNONYMS = frozenset({"null", "none", "undefined", "n/a", "na", "nil", "false", ""})

# Regex Patterns
SELLER_UUID_REGEX = r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
WHATSAPP_REGEX = r"^\d{7,16}$"

# Fallback & Takeover Phrases
DEFAULT_HARD_FALLBACK_REPLY = "مرحبا بك! كيف نقدر نعاونك اليوم؟ واش كتقلب على شي منتج معين؟"
DEFAULT_FALLBACK_REPLY = "مرحبا بك! كيف نقدر نعاونك اليوم؟ واش كتقلب على شي منتج معين؟"
TAKEOVER_PHRASE = "غادي يتواصل معاك أحد ممثلي الخدمة في أقرب وقت."

# Internal Authentication
def get_gateway_internal_base_url() -> str:
    return os.getenv("GATEWAY_INTERNAL_BASE_URL", "http://api-gateway:8080").rstrip("/")


def get_gateway_internal_headers() -> Dict[str, str]:
    # Legacy environment names remain accepted, but never a public fallback.
    secret = (os.getenv("SMARTTIJARA_INTERNAL_API_SECRET")
              or os.getenv("INTERNAL_SERVICE_SECRET") or os.getenv("INTERNAL_API_SECRET"))
    lowered = (secret or "").lower()
    if (not secret or len(secret.encode("utf-8")) < 32 or len(set(secret)) < 8
            or "change-me" in lowered or "changeme" in lowered or "change-in-prod" in lowered
            or lowered.startswith(("example-", "default-", "your-"))
            or lowered == "smarttijara-internal-service-secret-at-least-32-chars-2026!"):
        # Rejected secret values must never be part of diagnostics.
        raise RuntimeError("SMARTTIJARA_INTERNAL_API_SECRET must be an explicit, non-default secret of at least 32 bytes")
    header = os.getenv("SMARTTIJARA_INTERNAL_API_HEADER", "X-SmartTijara-Internal-Secret")
    return {header: secret}


def is_gateway_internal_url(url: str, gateway_base: str) -> bool:
    """Send service credentials only to the configured gateway origin."""
    destination = urlsplit(url)
    gateway = urlsplit(gateway_base)
    return (destination.scheme in ("http", "https")
            and destination.scheme == gateway.scheme and destination.netloc == gateway.netloc
            and destination.username is None
            and (destination.path.startswith("/api/internal/")
                 or destination.path == "/api/webhook/notify-seller"))


def sanitize_log_value(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")
