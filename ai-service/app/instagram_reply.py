"""Instagram delivery candidates; provider acceptance remains gateway-owned."""
import re
import uuid
from urllib.parse import urlsplit

from app.ai_fallback import safe_fallback_reply
from app.checkout_context import validated_order_receipt


IMAGE_UNAVAILABLE = {
    "fr": "Je ne peux pas envoyer cette image pour le moment. Je peux t'aider avec les informations du produit.",
    "ar": "ما قدرتش نصيفط هاد الصورة دابا. نقدر نعاونك بالمعلومات ديال المنتج.",
    "en": "I can't send this image right now. I can help with the product information.",
}


_IMAGE_REQUEST = re.compile(
    r"(?:ورّ?يني|صيفط\w*|رسل\w*|أرسل|ارسل|إرسال|ارسال|أرني|اعرض|بغيت|عطيني).{0,120}(?:تصويرة|تصاور|صور[ةه]?)"
    r"|بغيت\s+نشوف(?:ها|و)|\b(?:sift\w*|wrini|warini|bghite?|baghit|3tini)\b.{0,120}(?:tswira|tsawer|photos?)\b"
    r"|\bbghit\s+nchof(?:ha|o)\b"
    r"|\b(?:taswira|tswira|tsawer)\b.{0,80}\b(?:baghit|bghit)\s+(?:nashufu|nchouf|nchuf|nchof)(?:ha|o|u)?\b"
    r"|\b(?:montre\w*|envoi\w*|voir).{0,120}\b(?:photos?|images?)\b"
    r"|\b(?:veux|voudrais|souhaite|avoir)\s+(?:(?:bien|aussi|voir|une?|la|les|des|cette|ces)\s+){0,4}(?:photos?|images?)\b"
    r"|\bquel(?:le)?s?\b.{0,120}\b(?:photos?|images?)\b"
    r"|^\s*(?:une?\s+|la\s+|des\s+)?(?:photos?|images?|pictures?)\s*$"
    r"|\b(?:show|send|see).{0,120}\b(?:photos?|pictures?|images?)\b"
    r"|\b(?:have|want|need)\s+(?:(?:to|see|a|an|the|some|another|this|that|please)\s+){0,4}(?:photos?|pictures?|images?)\b",
    re.IGNORECASE,
)
_NO_IMAGE = re.compile(
    r"\b(?:pas|sans)\s+(?:(?:de|un|une|des)\s+)?(?:photos?|images?)\b|\b(?:no|without)\s+(?:(?:a|an|any|the)\s+)?(?:photos?|pictures?|images?)\b"
    r"|\bpas\s+(?:voir|recevoir).{0,80}\b(?:photos?|images?)\b"
    r"|\b(?:don't|don’t|do not)\s+(?:send|show|see|have|want|need).{0,80}\b(?:photos?|pictures?|images?)\b"
    r"|\bbla\s+(?:taswira|tswira|tsawer)\b"
    r"|\bma\s*(?:(?:bghit|baghit)(?:ch|sh)|tsift\w*)\s+(?:(?:chi|nchof|nchouf|lia|li)\s+){0,2}(?:taswira|tswira|tsawer|photos?|images?)\b"
    r"|بلا\s*(?:تصويرة|تصاور|صور[ةه]?)|(?:ما\s*|مت|مات)(?:تصيفط|توريني|ترسل)\w*"
    r"|ما\s*بغيتش.{0,80}(?:تصويرة|تصاور|صور[ةه]?)",
    re.IGNORECASE,
)


def explicit_image_request(text):
    """Conservative existing media cues; catalog URLs never establish intent."""
    if not isinstance(text, str):
        return False
    # A refusal of delivery or purchase in another clause is not image refusal.
    # The latest actual image request/refusal controls corrections in this turn.
    for clause in reversed(re.split(r"[.!?;,\n،؛؟]+", text)):
        if _NO_IMAGE.search(clause):
            return False
        if _IMAGE_REQUEST.search(clause):
            return True
    return False


def image_unavailable_reply(text, preferred_language=None):
    _, language = safe_fallback_reply(text, preferred_language=preferred_language)
    return IMAGE_UNAVAILABLE[language]


def instagram_product_image(result):
    if result.get("generation_outcome", "SUCCESS") != "SUCCESS" or result.get("media_type") != "image":
        return None
    reference = result.get("product_reference")
    if not isinstance(reference, dict) or set(reference) != {"product_id", "product_name"}:
        return None
    try:
        product_id = reference["product_id"]
        if not isinstance(product_id, str) or str(uuid.UUID(product_id)) != product_id:
            return None
        name = reference["product_name"]
        if not isinstance(name, str) or not name.strip() or len(name) > 255:
            return None
        media_url = result.get("media_url")
        if not isinstance(media_url, str) or not 1 <= len(media_url) <= 2000 or media_url != media_url.strip():
            return None
        parsed = urlsplit(media_url)
        if parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password or parsed.fragment:
            return None
        if parsed.port not in {None, 443}:
            return None
    except (ValueError, TypeError, AttributeError):
        return None
    return {"productId": product_id, "mediaUrl": media_url, "mediaType": "image"}


def instagram_order_receipt(result, seller_id, conversation_id):
    receipt = result.get("order_receipt")
    if not isinstance(receipt, dict) or receipt.get("status") != "CONFIRMED":
        return None
    status = 200 if receipt.get("duplicate") is True else 201
    return validated_order_receipt(receipt, status, seller_id, conversation_id, existing=True, detailed=True)


def instagram_image_delivery_content(response):
    if response.headers.get("X-SmartTijara-Reply-Media-Type") != "image":
        return None
    try:
        body = response.json()
    except (ValueError, TypeError):
        return None
    delivery = body.get("delivery") if isinstance(body, dict) else None
    if not isinstance(delivery, dict) or delivery.get("messageType") != "image":
        return None
    content = delivery.get("content")
    return content if isinstance(content, str) and content.strip() and len(content) <= 8000 else None


def instagram_image_not_attempted(response, payload):
    """Only the Gateway can prove and finalize a source-bound pre-send rejection."""
    if (response.status_code != 200
            or response.headers.get("X-SmartTijara-Reply-Outcome") != "NOT_ATTEMPTED"
            or payload.get("mediaType") != "image" or not payload.get("productId")):
        return False
    try:
        body = response.json()
    except (ValueError, TypeError):
        return False
    proof = body.get("dispatch") if isinstance(body, dict) else None
    if not isinstance(proof, dict):
        return False
    expected = {"outcome": "NOT_ATTEMPTED", "channel": "INSTAGRAM", "intent": "PRODUCT_IMAGE",
                "reason": "MEDIA_PRE_SEND_REJECTED"}
    expected.update({key: payload.get(key) for key in (
        "sellerId", "conversationId", "sourceMessageId", "requestId", "productId", "mediaUrl", "mediaType")})
    return all(value is not None and proof.get(key) == value for key, value in expected.items())
