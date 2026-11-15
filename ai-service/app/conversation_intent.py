"""Conservative turn-level safety checks; never infer intent from cart similarity."""
from __future__ import annotations

from dataclasses import dataclass
import json
import re
from typing import Any, Optional
import unicodedata

from app.customer_messages import sanitize_customer_message


def normalize(text):
    return unicodedata.normalize("NFKC", text or "").lower().replace("’", "'")


NEW_ORDER = re.compile(r"\b(?:new\s+order|(?:commande|comande|command|talab)\s+(?:jdida|jdid|bo[uh]do)|(?:independent|separate)\s+order)\b|talab\s+بوحدو|طلب\s+(?:آخر\s+)?مستقل|طلب\s+جديد")
EXPLANATION = re.compile(r"شرح|توضيح|معلومات|\b(?:explain|explanation|details|expliqu\w*|chre7|chra7)\b")
CHANGE = re.compile(
    r"(?<!\w)(?:zid|7yed|7iyed|7ayd|hiyed|khli\s+ghir|(?:ma)?[nt]?(?:bdel|bedel|beddel)(?:ch|sh)?"
    r"|chang(?:e[rs]?|ed|ing)|remov(?:e[sd]?|ing)|add(?:s|ed|ing)?|reduc(?:e[sd]?|ing)"
    r"|decreas(?:e[sd]?|ing)|increas(?:e[sd]?|ing)|modifi(?:er|e[rz]?|es|cation)"
    r"|ajout(?:er|e[rz]?|es)|retir(?:er|e[rz]?|es)|enlev(?:er|e[rz]?|es)"
    r"|supprim(?:er|e[rz]?|es)|r[ée]dui(?:re|s|sez)|diminu(?:er|e[rz]?|es)"
    r"|(?:ما)?[ونتي]?(?:بدل|زيد|حيد|نقص)(?:ش)?|(?:ما)?[نتي]غير(?:ش)?|خلي\s+غير|تغيير)(?!\w)"
)
_EXPLANATION_BLOCKERS = re.compile(r"commande|طلب|order|adresse|address|عنوان|7yed|حيد")
_CLAUSE_BOUNDARY = re.compile(r"[,.!?;:،؛؟\n]+|\b(?:but|mais|however|walakin|lakin)\b|ولكن|لكن")
_WORDS = re.compile(r"[\w']+", re.UNICODE)
_NEGATION = re.compile(
    r"^(?:no|not|never|don't|dont|cannot|can't|without|nothing|ne|n'|pas|rien|sans|aucune?"
    r"|la|ma|machi|bla|walo|و?(?:ما|لا|لم|لن|مش|بلا|دون)|والو)$"
)
_SAME = re.compile(r"\b(?:unchanged|same|identique|pareil|même|meme)\b|نفس|كيف\s+ما\s+هي")
_KEEP = re.compile(r"\b(?:keep|leave|garde[rz]?|laiss(?:e[rz]?|er)|khli)\b|خلي")
_CURRENT_CONTEXT = re.compile(
    r"\b(?:summary|basket|cart|products?|quantit\w*|commande|panier|produits?|r[ée]cap\w*)\b"
    r"|الملخص|الطلبية|طلبية|المنتجات|الكميات|السلة"
)
_CURRENT = re.compile(r"\b(?:current|active|latest|last|actuel\w*|dernier\w*)\b|الحالي|الأخير|الاخير|آخر")
_HISTORICAL = re.compile(r"\b(?:old|previous|past|ancien\w*|pr[ée]c[ée]dent\w*)\b|القديمة|السابقة|قديم|سابق")
ORDER_REF = re.compile(r"\bCMD-\d+\b", re.I)

_SUFFIX_NEGATIONS = frozenset({"pas", "rien", "nothing", "والو", "walo"})
_CONJUNCTIONS = frozenset({"and", "or", "et", "ou", "و", "ولا"})
_MUTATING_TOOLS = frozenset({"submit_order", "SubmitOrderItems", "submit_order_items", "amend_order"})


@dataclass(frozen=True)
class ToolGuardRequest:
    name: str
    args: Any
    text: str
    context: str
    pending_basket: bool = False


def _coerce_guard_request(args: tuple, kwargs: dict) -> ToolGuardRequest:
    if len(args) == 1 and isinstance(args[0], ToolGuardRequest):
        return args[0]
    return ToolGuardRequest(*args, **kwargs)


def _evaluate_single_change(before: list[str], after: list[str], predicate: str) -> tuple[bool, bool, bool]:
    attached = predicate.startswith(("ma", "ما")) or predicate.endswith(("ش", "ch", "sh"))
    local_negation = attached or any(_NEGATION.fullmatch(word) for word in before)
    suffix_negation = any(word in _SUFFIX_NEGATIONS for word in after)
    has_conjunction = any(word in _CONJUNCTIONS for word in before)
    return local_negation, suffix_negation, has_conjunction


def _clause_change_polarities(clause: str):
    changes = list(CHANGE.finditer(clause))
    negated_scope = False
    for index, change in enumerate(changes):
        previous_end = changes[index - 1].end() if index else 0
        next_start = changes[index + 1].start() if index + 1 < len(changes) else len(clause)
        before = _WORDS.findall(clause[previous_end:change.start()])[-6:]
        after = _WORDS.findall(clause[change.end():next_start])[:3]
        local_neg, suffix_neg, has_conj = _evaluate_single_change(before, after, change.group())
        negated_scope = local_neg or suffix_neg or (negated_scope and has_conj)
        yield negated_scope


def _change_polarities(text):
    for clause in _CLAUSE_BOUNDARY.split(text):
        yield from _clause_change_polarities(clause)


def _is_explanation_request(text: str) -> bool:
    return bool(EXPLANATION.search(text)) and not _EXPLANATION_BLOCKERS.search(text)


def _classify_polarity_intent(decision_text: str) -> Optional[str]:
    polarities = list(_change_polarities(decision_text))
    if any(not negated for negated in polarities):
        return "amendment"
    if polarities:
        return "unchanged"
    if _SAME.search(decision_text) and _KEEP.search(decision_text):
        return "unchanged"
    return None


def _is_current_basket_reference(text: str, decision_text: str) -> bool:
    if ORDER_REF.search(text) or _HISTORICAL.search(decision_text):
        return False
    if not _CURRENT_CONTEXT.search(decision_text):
        return False
    return bool(_SAME.search(decision_text) or _CURRENT.search(decision_text))


def intent(text):
    text = normalize(text)
    if NEW_ORDER.search(text):
        return "new"
    # 'zid' used to request more explanation is not a commercial command.
    if _is_explanation_request(text):
        return "discussion"
    if text.strip() in {"zid", "زيد", "add"}:
        return "unspecified"
    decision_text = re.sub(r"[\u064b-\u065f\u0670]", "", text)
    polarity_intent = _classify_polarity_intent(decision_text)
    if polarity_intent is not None:
        return polarity_intent
    return "current_basket" if _is_current_basket_reference(text, decision_text) else "unspecified"


def order_numbers(context):
    # Numbers only at the start of authoritative gateway-generated order lines.
    return list(dict.fromkeys(re.findall(r"(?m)^\s*(?:-\s*)?#?(CMD-\d+)\b", context or "")))


def explicit_target(text):
    refs = list(dict.fromkeys(ref.upper() for ref in ORDER_REF.findall(text or "")))
    return refs[0] if len(refs) == 1 else None


def _parse_product_names(raw_names: str) -> list[str]:
    try:
        names = json.loads(raw_names)
    except (ValueError, TypeError):
        return []
    if isinstance(names, list) and all(isinstance(name, str) for name in names):
        return names
    return []


def _parse_authoritative_order_line(line: str) -> Optional[dict[str, Any]]:
    match = re.match(r"^\s*(CMD-\d+)\s*\|\s*CONFIRMED\s*\|\s*(.*)$", line)
    if not match:
        return None
    summary, separator, raw_names = match.group(2).rpartition(" | PRODUCT_NAMES=")
    if not separator:
        return {"order_number": match.group(1), "summary": match.group(2), "product_names": []}
    return {"order_number": match.group(1), "summary": summary, "product_names": _parse_product_names(raw_names)}


def authoritative_order_choices(context):
    """Read only gateway-derived confirmed order lines and full product names."""
    choices = []
    for line in (context or "").splitlines():
        parsed = _parse_authoritative_order_line(line)
        if parsed is not None:
            choices.append(parsed)
    return choices


def _name_matches_customer_text(name: str, customer_text: str) -> bool:
    full_name = normalize(name).strip()
    if len(full_name) < 3 or not any(char.isalpha() for char in full_name):
        return False
    return bool(re.search(r"(?<!\w)" + re.escape(full_name) + r"(?!\w)", customer_text))


def product_target(text, context):
    """Never use a model guess or fuzzy match to select a customer's order."""
    customer_text = normalize(text)
    matches = {
        choice["order_number"]
        for choice in authoritative_order_choices(context)
        for name in choice["product_names"]
        if _name_matches_customer_text(name, customer_text)
    }
    return next(iter(matches)) if len(matches) == 1 else None


def clarification(context):
    choices = authoritative_order_choices(context)
    summaries = [sanitize_customer_message(choice["summary"]) for choice in choices]
    message = "شنو هي الطلبية اللي بغيتي تعدل؟ وضح ليا المنتجات اللي فيها من فضلك."
    if summaries:
        message += "\n" + "\n".join("• " + summary for summary in summaries)
        if len(set(summaries)) < len(summaries):
            message += "\nكاينة أكثر من طلبية بنفس المنتجات. خاصنا تفاصيل إضافية أو مساعدة البائع باش نحدد الطلبية الصحيحة."
    return message


def _resolve_guard_target(text: str, context: str) -> Optional[str]:
    target = explicit_target(text)
    if target is not None:
        return target
    if ORDER_REF.search(text or ""):
        return None
    return product_target(text, context)


def _apply_order_target(args: dict, target: Optional[str]) -> None:
    if target:
        args["order_number"] = target
    else:
        # A model-supplied number is not evidence of customer target selection.
        args.pop("order_number", None)


def _guard_amend_order(req: ToolGuardRequest, state: str, target: Optional[str]) -> Optional[str]:
    if state in {"unchanged", "current_basket"}:
        return "الطلبية الحالية كتبقى بلا تغيير. واش بغيتي نعرض ليك الملخص ديالها؟"
    if req.args is None:
        return clarification(req.context)
    if state == "new":
        return "واش كتأكد بغيتي طلبية جديدة مستقلة؟"
    candidates = order_numbers(req.context)
    if len(candidates) > 1 and not target:
        return clarification(req.context)
    _apply_order_target(req.args, target)
    return None


def _is_blocked_submit_amendment(req: ToolGuardRequest, state: str) -> bool:
    if state != "amendment" or req.name == "amend_order":
        return False
    return not (req.pending_basket and not ORDER_REF.search(req.text or ""))


def guard_tool(*args, **kwargs):
    """Return a direct clarification to block mutation, or None to permit dispatch.

    Explicit customer order numbers and uniquely selected full product names
    override model guesses. The gateway remains responsible for tenant checks,
    target resolution, and all mutations.
    """
    req = _coerce_guard_request(args, kwargs)
    if req.name not in _MUTATING_TOOLS:
        return None
    state = intent(req.text)
    if state == "discussion":
        return "شنو هي التفاصيل اللي بغيتي نشرح ليك على المنتج؟"
    if _is_blocked_submit_amendment(req, state):
        return clarification(req.context)
    if req.name == "amend_order":
        target = _resolve_guard_target(req.text, req.context)
        return _guard_amend_order(req, state, target)
    return None


# Bounded lexical support for standalone quantity corrections, across scripts and
# languages. This is not a product parser: it only binds to one current cart line.
QUANTITIES = {
    "wa7d": 1, "wahed": 1, "واحد": 1, "one": 1, "un": 1,
    "joj": 2, "jouj": 2, "جوج": 2, "اثنين": 2, "two": 2, "deux": 2,
    "tlata": 3, "ثلاثة": 3, "ثلاث": 3, "three": 3, "trois": 3,
    "rb3a": 4, "ربعة": 4, "four": 4, "quatre": 4,
    "khmsa": 5, "خمسة": 5, "five": 5, "cinq": 5,
}


def _parse_standalone_quantity(content: str) -> tuple[Optional[int], bool]:
    text = normalize(content).strip(" .!?،؟")
    text = re.sub(r"^(?:la|no|non|لا|بل)\s+", "", text)
    text = re.sub(r"\s+(?:pieces?|pièces?|units?|بياسات|قطع|حبات)$", "", text)
    value = int(text) if text.isdecimal() else QUANTITIES.get(text)
    if value is not None and 1 <= value <= 99:
        return value, False
    return None, bool(text)


def final_fragment_quantity(messages):
    """Only later standalone quantities/corrections bind to preceding purchase text."""
    if len(messages) < 2:
        return None
    quantity = None
    for message in messages[1:]:
        if message.type != "text":
            continue
        parsed, has_other_text = _parse_standalone_quantity(message.content)
        if parsed is not None:
            quantity = parsed
        elif has_other_text:
            # An intervening product/intent change makes an earlier fragment unsafe.
            quantity = None
    return quantity


def apply_fragment_quantity(items, messages):
    quantity = final_fragment_quantity(messages)
    if quantity is None:
        return items
    if len(items) != 1:
        # Never guess which line a standalone correction belongs to.
        raise ValueError("حدد ليا شنو هو المنتج اللي بغيتي تبدل الكمية ديالو.")
    return [dict(items[0], quantity=quantity)]


def fragment_header(message, index):
    return "CUSTOMER_FRAGMENT " + json.dumps({"sequence": index, "message_id": message.message_id,
                                               "timestamp": message.timestamp, "type": message.type}, ensure_ascii=False)


def message_order_key(message):
    stream_id = getattr(message, "stream_id", None) or "0-0"
    try:
        milliseconds, sequence = map(int, stream_id.split("-"))
    except ValueError:
        milliseconds, sequence = 0, 0
    return message.timestamp, milliseconds, sequence
