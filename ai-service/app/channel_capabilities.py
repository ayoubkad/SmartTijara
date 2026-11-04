"""Channel capability checks and a bounded guard for known false order claims.

This is not a general natural-language truth verifier. The reply guard catches
explicit creation/success phrases covered by tests. It neither creates orders
nor infers delivery data from Instagram events. Gateway authorization remains
the source of truth; existing order status questions are separate from creation.
"""
import copy
import re

from app.ai_fallback import safe_fallback_reply


IG_ORDER_TOOLS = frozenset({"submit_order", "SubmitOrderItems", "submit_order_items"})
IG_ORDER_REJECTION = "INSTAGRAM_AI_ORDER_UNSUPPORTED"
IG_ORDER_INSTRUCTION = """<instagram_order_capabilities>
Instagram uses the shared checkout/order pipeline. Collect the actual product, quantity, recipient name, delivery phone, city and address from this conversation.
The Instagram participant/account identifier is never a phone number. Never invent any delivery field or use a username as a phone.
Call prepare_checkout when the customer selects products and quantities, including an unambiguous contextual follow-up. It persists the reviewed selection before delivery is complete. Omit unknown delivery fields and ask naturally for them. Only when all delivery fields have been supplied by the customer does the adapter obtain an authoritative Gateway quote and confirmation summary. Preparing checkout never creates an order.
For prepare_checkout, purchase_intent describes the contextual purchase proposal with exactly intent and ambiguous, without identifiers. NEW_PURCHASE_INTENT with ambiguous=false means the customer is starting an independent purchase, interpreted from the full chronological conversation and any preceding product discovery. It does not require a fixed phrase or the word "new". A product choice or request for delivery before its new summary can express purchase intent, never CONFIRM_ORDER.
Use FOLLOW_UP for discussion or status of an existing order. Use UNCLEAR with ambiguous=true for a refusal, requested change, question, conditional or conflicting response, or insufficient evidence of an independent purchase. A prior checkout's approval never starts or confirms another checkout. Starting a purchase only prepares a fresh summary; explicit approval after that summary is sent remains required.
Only the gateway can decide that the customer explicitly confirmed a previously SENT canonical summary. submit_order is available ONLY when the authoritative checkout context is READY for this exact customer turn.
Purchase intent, a phone number, model tool completion and a successful message send do not prove a persisted order.
Existing confirmed orders may be amended only through amend_order with an explicit customer request and authoritative existing-order context, following the existing amendment safeguards.
Do not claim that a NEW order was recorded or confirmed without a validated persisted order receipt. Ask naturally for missing information or explicit confirmation; do not promise a purchase occurred.
Existing orders may be discussed only from authoritative existing-order context. A repeat confirmation is not a new independent purchase.
</instagram_order_capabilities>"""
_UNAVAILABLE_REPLIES = {
    "fr": "Aucune nouvelle commande n’a été enregistrée par cette action. Complétons d’abord le produit, la quantité et les informations de livraison, puis confirmez le récapitulatif avant l’enregistrement.",
    "ar": "ما تسجلات حتى طلبية جديدة بهاد العملية. خاصنا نكملو المنتج والكمية ومعلومات التوصيل، ومن بعد تأكد لينا ملخص الطلب قبل التسجيل.",
    "en": "This action has not recorded a new order. Let us complete the product, quantity and delivery details, then confirm the checkout summary before recording it.",
}


def order_tool_allowed(channel, name, checkout_context=None):
    return (channel != "INSTAGRAM" or name not in IG_ORDER_TOOLS
            or isinstance(checkout_context, dict) and checkout_context.get("status") == "READY")


def filter_tools_for_channel(channel, tools, checkout_context=None):
    """Filter existing tool declarations without creating a second engine or changing WhatsApp."""
    if channel != "INSTAGRAM":
        return tools
    filtered = []
    for tool in tools:
        declarations = getattr(tool, "function_declarations", None)
        if not declarations:
            filtered.append(tool)
            continue
        allowed = [decl for decl in declarations if order_tool_allowed(channel, getattr(decl, "name", None), checkout_context)]
        if not allowed:
            continue
        if len(allowed) == len(declarations):
            filtered.append(tool)
        elif hasattr(tool, "model_copy"):
            filtered.append(tool.model_copy(update={"function_declarations": allowed}))
        else:
            cloned = copy.copy(tool)
            cloned.function_declarations = allowed
            filtered.append(cloned)
    return filtered


def instagram_order_instruction(channel, checkout_context=None):
    if channel != "INSTAGRAM":
        return ""
    state = (checkout_context or {}).get("status", "NONE")
    if state not in {"NONE", "AWAITING_CONFIRMATION", "READY", "CONSUMED"}:
        state = "NONE"
    extra = ("The gateway verified the customer confirmation for this exact source turn. Call submit_order; its canonical stored command cannot be changed by tool arguments."
             if state == "READY" else
             "submit_order is unavailable for this turn. Use prepare_checkout to preserve selected products and quantities, collect missing delivery fields, then ask the customer to confirm the resulting canonical summary.")
    return IG_ORDER_INSTRUCTION + "\nAUTHORITATIVE_CHECKOUT_STATE=" + state + "\n" + extra


def _history_value(item, key):
    return item.get(key) if isinstance(item, dict) else getattr(item, key, None)


def _explicit_language(text):
    # Probe the existing selector with two different defaults. A stable result
    # is an existing explicit language cue; no second language classifier.
    _, first = safe_fallback_reply(text, preferred_language="fr")
    _, second = safe_fallback_reply(text, preferred_language="en")
    return first if first == second else None


def order_reply_language(current_text="", history=None, custom_prompt=None, reply_language=None):
    language = _explicit_language(current_text)
    if language is None and reply_language:
        _, language = safe_fallback_reply("", preferred_language=reply_language)
    if language is None:
        for item in reversed(history or []):
            if _history_value(item, "role") not in {"CUSTOMER", "USER", "user"}:
                continue
            text = _history_value(item, "content")
            if isinstance(text, str):
                language = _explicit_language(text)
                if language:
                    break
    if language is None:
        _, language = safe_fallback_reply(current_text, preferred_language=reply_language,
                                          seller_instructions=custom_prompt or "")
    return language


def instagram_order_unavailable_reply(current_text="", history=None, custom_prompt=None, reply_language=None):
    return _UNAVAILABLE_REPLIES[order_reply_language(current_text, history, custom_prompt, reply_language)]


class OrderToolOutcome(str):
    """Typed in-memory tool result that remains compatible with existing string consumers."""
    def __new__(cls, text, *, outcome="BUSINESS_REJECTION", rejection_code=None, receipt=None):
        if outcome not in {"SUCCESS", "BUSINESS_REJECTION", "TRANSIENT_FAILURE", "AMBIGUOUS"}:
            raise ValueError("Invalid order tool outcome")
        if rejection_code is not None and not re.fullmatch(r"[A-Z_]{1,80}", rejection_code):
            raise ValueError("Invalid fixed order rejection code")
        value = super().__new__(cls, text)
        value.outcome = outcome
        value.rejection_code = rejection_code
        value.receipt = receipt
        return value

    def as_tool_response(self):
        return {"outcome": self.outcome, "rejection_code": self.rejection_code, "result": str(self)}


def rejected_instagram_order_outcome(current_text="", history=None, custom_prompt=None, reply_language=None):
    return OrderToolOutcome(instagram_order_unavailable_reply(current_text, history, custom_prompt, reply_language),
                            rejection_code=IG_ORDER_REJECTION)


# Deliberately bounded creation claims, including short product/price details
# between the order noun and creation verb. Status-only wording ("order is
# confirmed") is not matched. This guard does not inspect customer phone data.
_ORDER_DETAILS = r"[^\n.!?؛؟]{0,160}?"
_NEW_ORDER_CLAIMS = re.compile(
    r"(?:\b(?:your|the|a\s+new)\s+order\b" + _ORDER_DETAILS +
    r"\b(?:(?:has\s+been|was|is)\s+)?"
    r"(?:placed|created|registered|recorded|submitted)(?:\s+successfully)?\b)"
    r"|(?:\b(?:votre|ta|la|une\s+nouvelle)\s+commande\b" + _ORDER_DETAILS +
    r"\b"
    r"(?:(?:a\s+(?:bien\s+)?été|est|vient\s+d['’]être)\s+)?"
    r"(?:enregistrée|créée|passée)(?:\s+avec\s+succès)?\b)"
    r"|(?:(?:تم|لقد\s+تم)\s+تسجيل\s+(?:طلبك|طلبكم|الطلب|الطلبية|طلبيتك)(?:\s+بنجاح)?)"
    r"|(?:(?:الطلبية|الطلب|طلبيتك|طلبك)(?!\w)" + _ORDER_DETAILS +
    r"(?:تسجلات|تسجلت|تسجل)(?!\w)(?:\s+بنجاح)?)"
    r"|(?:(?:تسجلات|تسجلت)\s+(?:الطلبية|الطلب)(?:\s+ديالك)?(?:\s+بنجاح)?)",
    re.IGNORECASE,
)
_NEGATIVE_OR_HYPOTHETICAL_PREFIX = re.compile(
    r"\b(?:if|unless|hypothetically|not|never|si|sans|pas|jamais)\b|(?:^|\s)(?:لم|لن|لا|ما|إذا|إلا|لو)(?:\s|$)",
    re.IGNORECASE,
)
_FUTURE_ORDER_AUXILIARY = re.compile(
    r"\b(?:will|would|can|could|may|might|sera|serait|seront|seraient|peut|pourrait)\b"
    r"|(?:^|\s)(?:غادي|يمكن|ممكن|سوف)(?:\s|$)",
    re.IGNORECASE,
)
_EXISTING_ORDER_PREFIX = re.compile(r"\b(?:already|previously|existing|déjà|précédemment)\b|مسبقا|مسبقاً|من\s+قبل", re.IGNORECASE)


def guard_instagram_order_reply(channel, reply, current_text="", history=None, custom_prompt=None,
                                reply_language=None, active_orders_context=None, authoritative_receipt=None):
    """Replace tested affirmative NEW-creation claims without an authoritative action receipt.

    This lexical guard is intentionally limited to known phrases. It does not
    certify every possible paraphrase or reinterpret confirmed existing orders.
    """
    if channel != "INSTAGRAM" or not isinstance(reply, str):
        return reply
    if authoritative_receipt is not None:
        return reply
    for sentence in re.split(r"[.!?؛؟\n]", reply):
        for match in _NEW_ORDER_CLAIMS.finditer(sentence):
            prefix = sentence[max(0, match.start()-100):match.start()]
            claim_context = prefix + match.group()
            if _NEGATIVE_OR_HYPOTHETICAL_PREFIX.search(claim_context):
                continue
            if _FUTURE_ORDER_AUXILIARY.search(match.group()):
                continue
            if active_orders_context and _EXISTING_ORDER_PREFIX.search(claim_context):
                continue
            return instagram_order_unavailable_reply(current_text, history, custom_prompt, reply_language)
    return reply
