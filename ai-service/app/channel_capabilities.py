"""Channel capability checks and a bounded guard for known false order claims.

This is not a general natural-language truth verifier. The reply guard catches
explicit creation/success phrases covered by tests. It neither creates orders
nor infers delivery data from Instagram events. Gateway authorization remains
the source of truth; existing order status questions are separate from creation.
"""
from __future__ import annotations

import copy
from dataclasses import dataclass
import re
from typing import Any, Optional

from app.ai_fallback import safe_fallback_reply

IG_ORDER_TOOLS = frozenset({"submit_order", "SubmitOrderItems", "submit_order_items"})
IG_ORDER_REJECTION = "INSTAGRAM_AI_ORDER_UNSUPPORTED"
_VALID_CHECKOUT_STATES = frozenset({"NONE", "AWAITING_CONFIRMATION", "READY", "CONSUMED"})
_VALID_OUTCOMES = frozenset({"SUCCESS", "BUSINESS_REJECTION", "TRANSIENT_FAILURE", "AMBIGUOUS"})
_CUSTOMER_ROLES = frozenset({"CUSTOMER", "USER", "user"})
_REJECTION_CODE_RE = re.compile(r"[A-Z_]{1,80}")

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


@dataclass(frozen=True)
class InstagramReplyGuardRequest:
    channel: Any
    reply: Any
    current_text: str = ""
    history: Any = None
    custom_prompt: Any = None
    reply_language: Any = None
    active_orders_context: Any = None
    authoritative_receipt: Any = None


def _coerce_guard_request(args: tuple, kwargs: dict) -> InstagramReplyGuardRequest:
    if len(args) == 1 and isinstance(args[0], InstagramReplyGuardRequest):
        return args[0]
    return InstagramReplyGuardRequest(*args, **kwargs)


def order_tool_allowed(channel, name, checkout_context=None):
    if channel != "INSTAGRAM" or name not in IG_ORDER_TOOLS:
        return True
    return isinstance(checkout_context, dict) and checkout_context.get("status") == "READY"


def _clone_tool_with_declarations(tool: Any, allowed: list[Any]) -> Any:
    if hasattr(tool, "model_copy"):
        return tool.model_copy(update={"function_declarations": allowed})
    cloned = copy.copy(tool)
    cloned.function_declarations = allowed
    return cloned


def _filter_single_tool(channel: str, tool: Any, checkout_context: Any) -> Any:
    declarations = getattr(tool, "function_declarations", None)
    if not declarations:
        return tool
    allowed = [decl for decl in declarations if order_tool_allowed(channel, getattr(decl, "name", None), checkout_context)]
    if not allowed:
        return None
    if len(allowed) == len(declarations):
        return tool
    return _clone_tool_with_declarations(tool, allowed)


def filter_tools_for_channel(channel, tools, checkout_context=None):
    """Filter existing tool declarations without creating a second engine or changing WhatsApp."""
    if channel != "INSTAGRAM":
        return tools
    filtered = [_filter_single_tool(channel, tool, checkout_context) for tool in tools]
    return [tool for tool in filtered if tool is not None]


def instagram_order_instruction(channel, checkout_context=None):
    if channel != "INSTAGRAM":
        return ""
    state = (checkout_context or {}).get("status", "NONE")
    if state not in _VALID_CHECKOUT_STATES:
        state = "NONE"
    extra = (
        "The gateway verified the customer confirmation for this exact source turn. Call submit_order; its canonical stored command cannot be changed by tool arguments."
        if state == "READY"
        else "submit_order is unavailable for this turn. Use prepare_checkout to preserve selected products and quantities, collect missing delivery fields, then ask the customer to confirm the resulting canonical summary."
    )
    return IG_ORDER_INSTRUCTION + "\nAUTHORITATIVE_CHECKOUT_STATE=" + state + "\n" + extra


def _history_value(item, key):
    return item.get(key) if isinstance(item, dict) else getattr(item, key, None)


def _explicit_language(text):
    # Probe the existing selector with two different defaults. A stable result
    # is an existing explicit language cue; no second language classifier.
    _, first = safe_fallback_reply(text, preferred_language="fr")
    _, second = safe_fallback_reply(text, preferred_language="en")
    return first if first == second else None


def _customer_item_language(item: Any) -> Optional[str]:
    if _history_value(item, "role") not in _CUSTOMER_ROLES:
        return None
    text = _history_value(item, "content")
    return _explicit_language(text) if isinstance(text, str) else None


def _history_explicit_language(history: Any) -> Optional[str]:
    for item in reversed(history or []):
        language = _customer_item_language(item)
        if language:
            return language
    return None


def order_reply_language(current_text="", history=None, custom_prompt=None, reply_language=None):
    language = _explicit_language(current_text)
    if language is not None:
        return language
    if reply_language:
        _, resolved = safe_fallback_reply("", preferred_language=reply_language)
        return resolved
    history_language = _history_explicit_language(history)
    if history_language is not None:
        return history_language
    _, fallback_language = safe_fallback_reply(
        current_text, preferred_language=reply_language, seller_instructions=custom_prompt or ""
    )
    return fallback_language


def instagram_order_unavailable_reply(current_text="", history=None, custom_prompt=None, reply_language=None):
    return _UNAVAILABLE_REPLIES[order_reply_language(current_text, history, custom_prompt, reply_language)]


class OrderToolOutcome(str):
    """Typed in-memory tool result that remains compatible with existing string consumers."""

    def __new__(cls, text, *, outcome="BUSINESS_REJECTION", rejection_code=None, receipt=None):
        if outcome not in _VALID_OUTCOMES:
            raise ValueError("Invalid order tool outcome")
        if rejection_code is not None and not _REJECTION_CODE_RE.fullmatch(rejection_code):
            raise ValueError("Invalid fixed order rejection code")
        value = super().__new__(cls, text)
        value.outcome = outcome
        value.rejection_code = rejection_code
        value.receipt = receipt
        return value

    def as_tool_response(self):
        return {"outcome": self.outcome, "rejection_code": self.rejection_code, "result": str(self)}


def rejected_instagram_order_outcome(current_text="", history=None, custom_prompt=None, reply_language=None):
    return OrderToolOutcome(
        instagram_order_unavailable_reply(current_text, history, custom_prompt, reply_language),
        rejection_code=IG_ORDER_REJECTION,
    )


# Deliberately bounded creation claims, including short product/price details
# between the order noun and creation verb. Status-only wording ("order is
# confirmed") is not matched. This guard does not inspect customer phone data.
_ORDER_DETAILS = r"[^\n.!?؛؟]{0,160}?"
_NEW_ORDER_CLAIMS = re.compile(
    r"(?:\b(?:your|the|a\s+new)\s+order\b" + _ORDER_DETAILS
    + r"\b(?:(?:has\s+been|was|is)\s+)?"
    r"(?:placed|created|registered|recorded|submitted)(?:\s+successfully)?\b)"
    r"|(?:\b(?:votre|ta|la|une\s+nouvelle)\s+commande\b" + _ORDER_DETAILS
    + r"\b"
    r"(?:(?:a\s+(?:bien\s+)?été|est|vient\s+d['’]être)\s+)?"
    r"(?:enregistrée|créée|passée)(?:\s+avec\s+succès)?\b)"
    r"|(?:(?:تم|لقد\s+تم)\s+تسجيل\s+(?:طلبك|طلبكم|الطلب|الطلبية|طلبيتك)(?:\s+بنجاح)?)"
    r"|(?:(?:الطلبية|الطلب|طلبيتك|طلبك)(?!\w)" + _ORDER_DETAILS
    + r"(?:تسجلات|تسجلت|تسجل)(?!\w)(?:\s+بنجاح)?)"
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
_SENTENCE_SPLIT_RE = re.compile(r"[.!?؛؟\n]")


def _is_unbacked_new_order_claim(match: re.Match[str], sentence: str, active_orders_context: Any) -> bool:
    prefix = sentence[max(0, match.start() - 100):match.start()]
    claim_context = prefix + match.group()
    if _NEGATIVE_OR_HYPOTHETICAL_PREFIX.search(claim_context):
        return False
    if _FUTURE_ORDER_AUXILIARY.search(match.group()):
        return False
    return not (active_orders_context and _EXISTING_ORDER_PREFIX.search(claim_context))


def _sentence_has_unbacked_order_claim(sentence: str, active_orders_context: Any) -> bool:
    return any(_is_unbacked_new_order_claim(match, sentence, active_orders_context) for match in _NEW_ORDER_CLAIMS.finditer(sentence))


def _should_skip_reply_guard(req: InstagramReplyGuardRequest) -> bool:
    if req.channel != "INSTAGRAM" or not isinstance(req.reply, str):
        return True
    return req.authoritative_receipt is not None


def guard_instagram_order_reply(*args, **kwargs):
    """Replace tested affirmative NEW-creation claims without an authoritative action receipt.

    This lexical guard is intentionally limited to known phrases. It does not
    certify every possible paraphrase or reinterpret confirmed existing orders.
    """
    req = _coerce_guard_request(args, kwargs)
    if _should_skip_reply_guard(req):
        return req.reply
    has_unbacked_claim = any(
        _sentence_has_unbacked_order_claim(sentence, req.active_orders_context)
        for sentence in _SENTENCE_SPLIT_RE.split(req.reply)
    )
    if not has_unbacked_claim:
        return req.reply
    return instagram_order_unavailable_reply(req.current_text, req.history, req.custom_prompt, req.reply_language)
