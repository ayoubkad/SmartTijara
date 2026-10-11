"""Small shared checkout/receipt contract; no order persistence or confirmation inference.

The gateway owns the draft, source binding, confirmation, stock and prices.
This adapter consumes its canonical context and classifies one transport result.
It never derives a phone from a platform identifier or retries an ambiguous POST.
"""
import re
import uuid

from app.channel_capabilities import OrderToolOutcome, order_reply_language


CHECKOUT_STATES = frozenset({"NONE", "AWAITING_CONFIRMATION", "READY", "CONSUMED"})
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
    "AMBIGUOUS_PRODUCT", "OUT_OF_STOCK", "INSUFFICIENT_STOCK", "INVALID_QUANTITY",
    "PRICE_CHANGED", "DISCOUNT_EXCEEDED", "DISCOUNT_NOT_ALLOWED", "LOCK_TIMEOUT",
    "VALIDATION_REJECTED", "NO_AMENDABLE_ORDER", "ORDER_NOT_AMENDABLE",
})


def gateway_failure_outcome(http_status, data):
    """Classify the shared domain contract, never infer a commit from an error.

    Provider status alone does not prove that a domain transaction rolled back.
    Only fixed, recognized business codes permit a recoverable rejection; an
    opaque conflict/server error remains uncertain and must not be resubmitted.
    """
    if http_status == 429:
        return "TRANSIENT_FAILURE", None
    code = (data.get("errorCode") or data.get("code")) if isinstance(data, dict) else None
    if isinstance(code, str) and code in BUSINESS_REASONS:
        return ("TRANSIENT_FAILURE" if code == "LOCK_TIMEOUT" else "BUSINESS_REJECTION"), code
    if http_status in {400, 422}:
        return "BUSINESS_REJECTION", "VALIDATION_REJECTED"
    return "AMBIGUOUS", None


def canonical_uuid(value):
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError):
        return None


def validated_order_receipt(data, http_status, seller_id, conversation_id, *, existing=False):
    """A 201 or tool completion is insufficient without the persisted domain receipt."""
    if not isinstance(data, dict) or http_status not in {200, 201}:
        return None
    if (not canonical_uuid(data.get("id"))
            or not isinstance(data.get("orderNumber"), str)
            or not re.fullmatch(r"CMD-[0-9]{1,20}", data["orderNumber"])
            or data.get("status") not in ({"CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED"} if existing else {"CONFIRMED"})
            or canonical_uuid(data.get("sellerId")) != canonical_uuid(seller_id)
            or canonical_uuid(data.get("conversationId")) != canonical_uuid(conversation_id)
            or canonical_uuid(seller_id) is None or canonical_uuid(conversation_id) is None
            or type(data.get("duplicate")) is not bool
            or data["duplicate"] != (http_status == 200)):
        return None
    # The receipt carried into reply guards contains no name, phone or address.
    return {key: data[key] for key in ("id", "orderNumber", "sellerId", "conversationId", "status", "duplicate")}


def existing_order_reply(receipt, *, current_text="", history=None, custom_prompt=None, reply_language=None):
    language = order_reply_language(current_text, history, custom_prompt, reply_language)
    status = receipt["status"]
    messages = {
        "CONFIRMED": _REPLIES["DUPLICATE"],
        "SHIPPED": {"fr": "Votre commande existante est expédiée. Aucune nouvelle commande n’a été créée.",
                    "ar": "الطلبية اللي تسجلات من قبل راه تصيفطات. ما تسجلات حتى طلبية جديدة.",
                    "en": "Your existing order has shipped. No new order was created."},
        "DELIVERED": {"fr": "Votre commande existante est livrée. Aucune nouvelle commande n’a été créée.",
                      "ar": "الطلبية اللي تسجلات من قبل راه توصلات. ما تسجلات حتى طلبية جديدة.",
                      "en": "Your existing order is delivered. No new order was created."},
        "CANCELLED": {"fr": "Votre commande existante est annulée. Aucune nouvelle commande n’a été créée.",
                      "ar": "الطلبية اللي تسجلات من قبل راه تلغات. ما تسجلات حتى طلبية جديدة.",
                      "en": "Your existing order is cancelled. No new order was created."},
    }
    return messages[status][language]


def canonical_checkout_context(value):
    """Fail closed for absent/stale legacy response shapes; gateway rechecks before mutation."""
    if not isinstance(value, dict) or value.get("status") not in CHECKOUT_STATES:
        return {"status": "NONE"}
    result = dict(value)
    if result["status"] in {"READY", "AWAITING_CONFIRMATION", "CONSUMED"}:
        if not canonical_uuid(result.get("checkoutId")):
            return {"status": "NONE"}
    if result["status"] == "READY":
        command = result.get("orderCommand")
        if not isinstance(command, dict):
            return {"status": "NONE"}
        for key in ("deliveryName", "deliveryPhone", "shippingCity", "shippingAddress", "idempotencyKey"):
            if not isinstance(command.get(key), str) or not command[key].strip():
                return {"status": "NONE"}
        if command["idempotencyKey"] != "checkout:" + str(result["checkoutId"]):
            return {"status": "NONE"}
        if not isinstance(command.get("items"), list) or not command["items"]:
            return {"status": "NONE"}
        for item in command["items"]:
            if (not isinstance(item, dict) or not canonical_uuid(item.get("productId"))
                    or type(item.get("quantity")) is not int or not 1 <= item["quantity"] <= 99
                    or item.get("agreedUnitPrice") is None):
                return {"status": "NONE"}
    return result


_REPLIES = {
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
        "ar": "تعذر الاتصال بخدمة الطلبات قبل الإرسال. ما تأكدات حتى طلبية بهاد العملية. عافاك حاول من بعد شوية.",
        "fr": "Le service de commandes était indisponible avant l’envoi. Aucune commande n’est confirmée par cette action. Réessayez plus tard.",
        "en": "The order service was unavailable before submission. This action has not confirmed an order. Please try again later.",
    },
    "AMBIGUOUS": {
        "ar": "ما قدرناش نتحققو واش تسجلات الطلبية. ما غاديش نعاودو نسجلوها باش ما تتكررش. خاص البائع يتحقق من النتيجة.",
        "fr": "Je ne peux pas vérifier si la commande a été enregistrée. Je ne la soumets pas à nouveau pour éviter un doublon. Le vendeur doit vérifier le résultat.",
        "en": "I cannot verify whether the order was recorded. I will not submit it again and risk a duplicate. The seller needs to check the result.",
    },
}


def order_outcome(outcome, reason=None, receipt=None, *, current_text="", history=None,
                  custom_prompt=None, reply_language=None):
    if outcome not in {"SUCCESS", "BUSINESS_REJECTION", "TRANSIENT_FAILURE", "AMBIGUOUS"}:
        raise ValueError("Invalid order outcome")
    if reason not in BUSINESS_REASONS:
        reason = None
    category = outcome
    if outcome == "SUCCESS":
        if receipt is None:
            raise ValueError("Authoritative order receipt required")
        category = "DUPLICATE" if receipt["duplicate"] else "SUCCESS"
    elif outcome == "BUSINESS_REJECTION" and reason:
        if "PHONE" in reason:
            category = "PHONE"
        elif reason == "CHECKOUT_NAME_REQUIRED":
            category = "NAME"
        elif reason == "CHECKOUT_CITY_REQUIRED":
            category = "CITY"
        elif reason == "CHECKOUT_ADDRESS_REQUIRED":
            category = "ADDRESS"
        elif reason in {"INSUFFICIENT_STOCK", "OUT_OF_STOCK"}:
            category = "STOCK"
        elif reason in {"PRICE_CHANGED", "CHECKOUT_PRICE_CHANGED"}:
            category = "PRICE"
        elif reason in {"CHECKOUT_CONFIRMATION_REQUIRED", "CHECKOUT_SUMMARY_NOT_SENT", "CHECKOUT_NOT_READY"}:
            category = "CONFIRMATION"
    language = order_reply_language(current_text, history, custom_prompt, reply_language)
    return OrderToolOutcome(_REPLIES[category][language], outcome=outcome, rejection_code=reason, receipt=receipt)
