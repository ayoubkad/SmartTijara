"""Small shared checkout/receipt contract; no order persistence or confirmation inference.

The gateway owns the draft, source binding, confirmation, stock and prices.
This adapter consumes its canonical context and classifies one transport result.
It never derives a phone from a platform identifier or retries an ambiguous POST.
"""
from __future__ import annotations

from dataclasses import dataclass
import re
from typing import Any, Optional
import uuid

from app.channel_capabilities import OrderToolOutcome, order_reply_language
from app.trusted_basket import money_text

CHECKOUT_STATES = frozenset({"NONE", "AWAITING_CONFIRMATION", "READY", "CONSUMED"})
_ORDER_NUMBER_RE = re.compile(r"CMD-[0-9]{1,20}")
_REQUIRED_COMMAND_STR_KEYS = ("deliveryName", "deliveryPhone", "shippingCity", "shippingAddress", "idempotencyKey")
_EXISTING_STATUSES = frozenset({"CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED"})


def gateway_json(response):
    """Preserve numeric monetary lexemes before binary floating-point parsing."""
    return response.json(parse_float=str)


BUSINESS_REASONS = frozenset({
    "INSTAGRAM_AI_ORDER_UNSUPPORTED", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED", "INVALID_PHONE",
    "CHECKOUT_PHONE_REQUIRED", "CHECKOUT_PHONE_NOT_PROVIDED", "CHECKOUT_FIELDS_REQUIRED",
    "CHECKOUT_CONFIRMATION_REQUIRED", "CHECKOUT_NOT_READY", "CHECKOUT_EXPIRED",
    "CHECKOUT_CONTEXT_INVALID", "CHECKOUT_SOURCE_INVALID", "CHECKOUT_SUMMARY_NOT_SENT",
    "CHECKOUT_NEW_PURCHASE_REQUIRED", "CHECKOUT_ALREADY_CONFIRMED", "CHECKOUT_PRICE_CHANGED",
    "CHECKOUT_STATE_CHANGED", "INVALID_PRODUCT", "PRODUCT_NOT_FOUND", "UNCATALOGED_ITEM",
    "CHECKOUT_NAME_REQUIRED", "CHECKOUT_CITY_REQUIRED", "CHECKOUT_ADDRESS_REQUIRED",
    "CHECKOUT_SOURCE_UNAVAILABLE", "CHECKOUT_CONNECTION_CHANGED", "CHECKOUT_SOURCE_SUPERSEDED",
    "CHECKOUT_PURCHASE_INTENT_REQUIRED", "CHECKOUT_SUMMARY_TOO_LONG", "CHECKOUT_RECEIPT_INVALID",
    "CHECKOUT_SUMMARY_UNAVAILABLE", "CHECKOUT_CANCELLED", "CHECKOUT_READY", "CHECKOUT_REVIEW_CHANGED",
    "CHECKOUT_CART_INCOMPLETE", "CHECKOUT_CART_UNCERTAIN", "CHECKOUT_CART_REVIEW_UNAVAILABLE",
    "AMBIGUOUS_PRODUCT", "OUT_OF_STOCK", "INSUFFICIENT_STOCK", "INVALID_QUANTITY",
    "PRICE_CHANGED", "DISCOUNT_EXCEEDED", "DISCOUNT_NOT_ALLOWED", "LOCK_TIMEOUT",
    "VALIDATION_REJECTED", "VALIDATION_ERROR", "NO_AMENDABLE_ORDER", "ORDER_NOT_AMENDABLE",
    "PURCHASE_INVALID_SOURCE", "PURCHASE_STALE_SOURCE", "PURCHASE_INVALID_BASKET",
    "PURCHASE_CONSUMED", "PURCHASE_STATE_CHANGED", "PURCHASE_NEW_ID_REQUIRED",
    "PURCHASE_CONFIRMATION_REQUIRED", "PURCHASE_SOURCE_GAP", "PURCHASE_INVALID_DECISION",
    "PURCHASE_APPROVAL_NOT_ELIGIBLE", "PURCHASE_DELIVERY_CHANGED", "PURCHASE_PRICE_OR_BASKET_CHANGED",
    "PURCHASE_SOURCE_REQUIRED", "PURCHASE_OWNER_MISMATCH",
    "PURCHASE_EXPIRED", "PURCHASE_PROOF_REQUIRED", "PURCHASE_STATE_LIMIT", "PURCHASE_SUMMARY_LIMIT",
    "PURCHASE_NEW_ID_SERVER_GENERATED",
})
TECHNICAL_REASONS = frozenset({
    "PURCHASE_STATE_UNAVAILABLE", "PURCHASE_AUTH_UNAVAILABLE", "RATE_LIMIT_BACKEND_UNAVAILABLE",
})

_REJECTION_CATEGORY_MAP = {
    "CHECKOUT_CART_INCOMPLETE": "CART",
    "CHECKOUT_CART_UNCERTAIN": "CART",
    "CHECKOUT_NAME_REQUIRED": "NAME",
    "CHECKOUT_CITY_REQUIRED": "CITY",
    "CHECKOUT_ADDRESS_REQUIRED": "ADDRESS",
    "INSUFFICIENT_STOCK": "STOCK",
    "OUT_OF_STOCK": "STOCK",
    "PRICE_CHANGED": "PRICE",
    "CHECKOUT_PRICE_CHANGED": "PRICE",
    "PURCHASE_PRICE_OR_BASKET_CHANGED": "PRICE",
    "CHECKOUT_CONFIRMATION_REQUIRED": "CONFIRMATION",
    "CHECKOUT_SUMMARY_NOT_SENT": "CONFIRMATION",
    "CHECKOUT_NOT_READY": "CONFIRMATION",
    "PURCHASE_CONFIRMATION_REQUIRED": "CONFIRMATION",
    "PURCHASE_PROOF_REQUIRED": "CONFIRMATION",
    "PURCHASE_DELIVERY_CHANGED": "CONFIRMATION",
    "PURCHASE_APPROVAL_NOT_ELIGIBLE": "CONFIRMATION",
}

_REPLIES = {
    "CART": {
        "ar": "خاصني نتأكد من اختيارك. شنو المنتجات اللي بغيتي وشحال من وحدة من كل منتج؟",
        "fr": "Précisez les produits choisis et la quantité de chacun pour vérifier le panier.",
        "en": "Please clarify the selected products and the quantity of each so I can check the basket.",
    },
    "SUCCESS": {
        "ar": "تم تسجيل طلبك بنجاح. سيتم التواصل معك قريباً لتأكيد التوصيل.",
        "fr": "Votre commande a été enregistrée et confirmée. Le vendeur vous contactera pour la livraison.",
        "en": "Your order has been recorded and confirmed. The seller will contact you about delivery.",
    },
    "DUPLICATE": {
        "ar": "هذا الطلب مسجل ومأكد بالفعل مسبقاً. لم يتم تكرار الطلب، وسيتم شحن المنتجات المحددة معاً.",
        "fr": "Cette commande est déjà enregistrée et confirmée. Aucune commande supplémentaire n’a été créée.",
        "en": "This order is already recorded and confirmed. No additional order was created.",
    },
    "PHONE": {
        "ar": "ما تسجلاتش الطلبية. عافاك عطيني رقم هاتف صحيح ديال التوصيل، ماشي معرف حساب Instagram.",
        "fr": "La commande n’a pas été enregistrée. Indiquez un numéro de téléphone de livraison valide.",
        "en": "The order was not recorded. Please provide a valid delivery phone number.",
    },
    "STOCK": {
        "ar": "ما تسجلاتش الطلبية حيث الكمية المطلوبة ما متوفراش. واش بغيتي تعدل الكمية أو تختار منتج آخر؟",
        "fr": "La commande n’a pas été enregistrée : la quantité demandée est indisponible. Souhaitez-vous modifier la quantité ou choisir un autre produit ?",
        "en": "The order was not recorded because the requested stock is unavailable. Would you like to change the quantity or choose another product?",
    },
    "PRICE": {
        "ar": "ما تسجلاتش الطلبية حيث الثمن تبدل. خاصنا ملخص جديد بالثمن الحالي وتأكيد جديد منك.",
        "fr": "La commande n’a pas été enregistrée : le prix a changé. Il faut un nouveau récapitulatif au prix actuel et votre confirmation.",
        "en": "The order was not recorded because the price changed. A new summary with the current price and your confirmation is required.",
    },
    "CONFIRMATION": {
        "ar": "ما تسجلات حتى طلبية جديدة. خاصك تأكد ملخص الطلب اللي توصلك قبل التسجيل.",
        "fr": "Aucune nouvelle commande n’a été enregistrée. Confirmez d’abord le récapitulatif reçu.",
        "en": "No new order was recorded. Please confirm the checkout summary you received first.",
    },
    "NAME": {
        "ar": "ما تسجلاتش الطلبية. عافاك عطيني الاسم ديال الشخص اللي غادي يتوصل بالطلب.",
        "fr": "La commande n’a pas été enregistrée. Indiquez le nom du destinataire pour la livraison.",
        "en": "The order was not recorded. Please provide the delivery recipient’s name.",
    },
    "CITY": {
        "ar": "ما تسجلاتش الطلبية. عافاك عطيني المدينة ديال التوصيل.",
        "fr": "La commande n’a pas été enregistrée. Dans quelle ville souhaitez-vous être livré ?",
        "en": "The order was not recorded. Which city should it be delivered to?",
    },
    "ADDRESS": {
        "ar": "ما تسجلاتش الطلبية. عافاك عطيني العنوان ديال التوصيل.",
        "fr": "La commande n’a pas été enregistrée. Indiquez l’adresse de livraison.",
        "en": "The order was not recorded. Please provide the delivery address.",
    },
    "BUSINESS_REJECTION": {
        "ar": "ما تسجلاتش الطلبية. خاصنا نراجعو المنتجات والكمية ومعلومات التوصيل قبل ملخص وتأكيد جديد.",
        "fr": "La commande n’a pas été enregistrée. Vérifions les produits, la quantité et les informations de livraison avant un nouveau récapitulatif et votre confirmation.",
        "en": "The order was not recorded. Let us check the products, quantity and delivery details before a new summary and your confirmation.",
    },
    "TRANSIENT_FAILURE": {
        "ar": "خدمة الطلبات ما متوفراش دابا. ما تأكدات حتى طلبية بهاد العملية. عافاك حاول من بعد شوية.",
        "fr": "Le service de commandes est actuellement indisponible. Aucune commande n’est confirmée par cette action. Réessayez plus tard.",
        "en": "The order service is currently unavailable. This action has not confirmed an order. Please try again later.",
    },
    "AMBIGUOUS": {
        "ar": "ما قدرناش نتحققو واش تسجلات الطلبية. ما غاديش نعاودو نسجلوها باش ما تتكررش. خاص البائع يتحقق من النتيجة.",
        "fr": "Je ne peux pas vérifier si la commande a été enregistrée. Je ne la soumets pas à nouveau pour éviter un doublon. Le vendeur doit vérifier le résultat.",
        "en": "I cannot verify whether the order was recorded. I will not submit it again and risk a duplicate. The seller needs to check the result.",
    },
}

_WHATSAPP_REPLIES = {
    "SUCCESS": "تسجلات الطلبية ديالك بنجاح!\nغادي نتواصلو معاك قريباً باش نأكدو التوصيل.",
    "DUPLICATE": "الطلبية ديالك راه مسجلة ومأكدة من قبل. ما تسجلات حتى طلبية جديدة.",
    "PHONE": "ما تسجلاتش الطلبية. عافاك عطيني رقم هاتف صحيح ديال التوصيل.",
    "TRANSIENT_FAILURE": "ما قدرناش نتاصلو بخدمة الطلبيات دابا. ما تأكدات حتى طلبية بهاد العملية. عافاك حاول من بعد شوية.",
}

_EXISTING_STATUS_REPLIES = {
    "CONFIRMED": _REPLIES["DUPLICATE"],
    "SHIPPED": {
        "fr": "Votre commande existante est expédiée. Aucune nouvelle commande n’a été créée.",
        "ar": "الطلبية اللي تسجلات من قبل راه تصيفطات. ما تسجلات حتى طلبية جديدة.",
        "en": "Your existing order has shipped. No new order was created.",
    },
    "DELIVERED": {
        "fr": "Votre commande existante est livrée. Aucune nouvelle commande n’a été créée.",
        "ar": "الطلبية اللي تسجلات من قبل راه توصلات. ما تسجلات حتى طلبية جديدة.",
        "en": "Your existing order is delivered. No new order was created.",
    },
    "CANCELLED": {
        "fr": "Votre commande existante est annulée. Aucune nouvelle commande n’a été créée.",
        "ar": "الطلبية اللي تسجلات من قبل راه تلغات. ما تسجلات حتى طلبية جديدة.",
        "en": "Your existing order is cancelled. No new order was created.",
    },
}


@dataclass(frozen=True)
class ReceiptValidationRequest:
    data: Any
    http_status: int
    seller_id: Any
    conversation_id: Any
    existing: bool = False
    detailed: bool = False


@dataclass(frozen=True)
class OrderReplyContext:
    current_text: str = ""
    history: Any = None
    custom_prompt: Any = None
    reply_language: Any = None
    channel: Any = None


@dataclass(frozen=True)
class OrderOutcomeRequest:
    outcome: str
    reason: Any = None
    receipt: Any = None
    current_text: str = ""
    history: Any = None
    custom_prompt: Any = None
    reply_language: Any = None
    channel: Any = None


def _coerce_dataclass(args: tuple, kwargs: dict, cls: Any) -> Any:
    if not kwargs and len(args) == 1:
        if isinstance(args[0], cls):
            return args[0]
    return cls(*args, **kwargs)


def gateway_reason(value):
    """Retain recognized machine codes, never arbitrary downstream error text."""
    if not isinstance(value, str):
        return None
    return value if value in BUSINESS_REASONS or value in TECHNICAL_REASONS else None


def gateway_failure_outcome(http_status, data):
    """Classify the shared domain contract, never infer a commit from an error."""
    if http_status == 429:
        return "TRANSIENT_FAILURE", None
    code = gateway_reason(data.get("errorCode") or data.get("code")) if isinstance(data, dict) else None
    if code in TECHNICAL_REASONS:
        return "TRANSIENT_FAILURE", code
    if code in BUSINESS_REASONS:
        return ("TRANSIENT_FAILURE" if code == "LOCK_TIMEOUT" else "BUSINESS_REJECTION"), code
    return "AMBIGUOUS", code


def canonical_uuid(value):
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError):
        return None


def _is_valid_order_number(number: Any) -> bool:
    return isinstance(number, str) and _ORDER_NUMBER_RE.fullmatch(number) is not None


def _receipt_owner_matches(data: dict, seller_id: Any, conversation_id: Any) -> bool:
    seller_uuid = canonical_uuid(seller_id)
    conv_uuid = canonical_uuid(conversation_id)
    if seller_uuid is None or conv_uuid is None:
        return False
    return canonical_uuid(data.get("sellerId")) == seller_uuid and canonical_uuid(data.get("conversationId")) == conv_uuid


def _receipt_shape_valid(req: ReceiptValidationRequest) -> bool:
    data = req.data
    if not isinstance(data, dict) or req.http_status not in {200, 201}:
        return False
    if not canonical_uuid(data.get("id")) or not _is_valid_order_number(data.get("orderNumber")):
        return False
    allowed_statuses = _EXISTING_STATUSES if req.existing else {"CONFIRMED"}
    if data.get("status") not in allowed_statuses:
        return False
    if not _receipt_owner_matches(data, req.seller_id, req.conversation_id):
        return False
    duplicate = data.get("duplicate")
    return type(duplicate) is bool and duplicate == (req.http_status == 200)


def validated_receipt_amount(value, currency):
    return money_text(value) if currency == "MAD" else None


def validated_order_receipt(*args, **kwargs):
    """A 201 or tool completion is insufficient without the persisted domain receipt."""
    req = _coerce_dataclass(args, kwargs, ReceiptValidationRequest)
    if not _receipt_shape_valid(req):
        return None
    receipt = {key: req.data[key] for key in ("id", "orderNumber", "sellerId", "conversationId", "status", "duplicate")}
    if req.detailed:
        amount = validated_receipt_amount(req.data.get("totalAmount"), req.data.get("currency"))
        if amount is None:
            return None
        receipt.update(totalAmount=amount, currency="MAD")
    return receipt


def instagram_receipt_reply(receipt, language, prefix):
    amount = validated_receipt_amount(receipt.get("totalAmount"), receipt.get("currency"))
    number = receipt.get("orderNumber")
    if amount is None or not _is_valid_order_number(number):
        return _REPLIES["AMBIGUOUS"][language]
    labels = {"fr": ("Commande", "Total"), "ar": ("رقم الطلب", "المجموع"), "en": ("Order", "Total")}
    number_label, amount_label = labels[language]
    return f"{prefix}\n{number_label} : #{number}\n{amount_label} : {amount} MAD"


def _resolve_reply_language(ctx: OrderReplyContext) -> str:
    if ctx.channel == "WHATSAPP":
        return "ar"
    return order_reply_language(ctx.current_text, ctx.history, ctx.custom_prompt, ctx.reply_language)


def existing_order_reply(receipt, context: Optional[OrderReplyContext] = None, **kwargs):
    ctx = context if context is not None and not kwargs else OrderReplyContext(**kwargs)
    language = _resolve_reply_language(ctx)
    status = receipt["status"]
    if ctx.channel == "WHATSAPP" and status == "CONFIRMED":
        reply = _WHATSAPP_REPLIES["DUPLICATE"]
    else:
        reply = _EXISTING_STATUS_REPLIES[status][language]
    return instagram_receipt_reply(receipt, language, reply) if ctx.channel == "INSTAGRAM" else reply


def _valid_command_item(item: Any) -> bool:
    if not isinstance(item, dict) or not canonical_uuid(item.get("productId")):
        return False
    quantity = item.get("quantity")
    if type(quantity) is not int or not 1 <= quantity <= 99:
        return False
    return item.get("agreedUnitPrice") is not None


def _has_valid_delivery_fields(command: dict) -> bool:
    for key in _REQUIRED_COMMAND_STR_KEYS:
        value = command.get(key)
        if not isinstance(value, str) or not value.strip():
            return False
    return True


def _valid_ready_command(command: Any, checkout_id: Any) -> bool:
    if not isinstance(command, dict) or not _has_valid_delivery_fields(command):
        return False
    if command["idempotencyKey"] != f"checkout:{checkout_id}":
        return False
    items = command.get("items")
    return isinstance(items, list) and bool(items) and all(_valid_command_item(item) for item in items)


def canonical_checkout_context(value):
    """Fail closed for absent/stale legacy response shapes; gateway rechecks before mutation."""
    if not isinstance(value, dict) or value.get("status") not in CHECKOUT_STATES:
        return {"status": "NONE"}
    result = dict(value)
    status = result["status"]
    if status != "NONE" and not canonical_uuid(result.get("checkoutId")):
        return {"status": "NONE"}
    if status == "READY" and not _valid_ready_command(result.get("orderCommand"), result.get("checkoutId")):
        return {"status": "NONE"}
    return result


def _classify_rejection_category(reason: Optional[str]) -> str:
    if not reason:
        return "BUSINESS_REJECTION"
    if "PHONE" in reason:
        return "PHONE"
    return _REJECTION_CATEGORY_MAP.get(reason, "BUSINESS_REJECTION")


def _resolve_outcome_category(outcome: str, reason: Optional[str], receipt: Any) -> str:
    if outcome == "SUCCESS":
        if receipt is None:
            raise ValueError("Authoritative order receipt required")
        return "DUPLICATE" if receipt["duplicate"] else "SUCCESS"
    if outcome == "BUSINESS_REJECTION":
        return _classify_rejection_category(reason)
    return outcome


def _format_instagram_success(receipt: dict, language: str, reply: str) -> Optional[str]:
    http_status = 200 if receipt.get("duplicate") is True else 201
    verified = validated_order_receipt(receipt, http_status, receipt.get("sellerId"), receipt.get("conversationId"), detailed=True)
    if verified is None:
        return None
    return instagram_receipt_reply(verified, language, reply)


def order_outcome(*args, **kwargs):
    req = _coerce_dataclass(args, kwargs, OrderOutcomeRequest)
    if req.outcome not in {"SUCCESS", "BUSINESS_REJECTION", "TRANSIENT_FAILURE", "AMBIGUOUS"}:
        raise ValueError("Invalid order outcome")
    reason = gateway_reason(req.reason)
    category = _resolve_outcome_category(req.outcome, reason, req.receipt)
    reply_ctx = OrderReplyContext(req.current_text, req.history, req.custom_prompt, req.reply_language, req.channel)
    language = _resolve_reply_language(reply_ctx)
    reply = _WHATSAPP_REPLIES.get(category, _REPLIES[category][language]) if req.channel == "WHATSAPP" else _REPLIES[category][language]
    if req.channel == "INSTAGRAM" and req.outcome == "SUCCESS":
        formatted = _format_instagram_success(req.receipt, language, reply)
        if formatted is None:
            return OrderToolOutcome(_REPLIES["AMBIGUOUS"][language], outcome="AMBIGUOUS")
        reply = formatted
    return OrderToolOutcome(reply, outcome=req.outcome, rejection_code=reason, receipt=req.receipt)
