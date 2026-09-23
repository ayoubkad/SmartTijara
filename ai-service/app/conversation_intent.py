"""Conservative turn-level safety checks; never infer intent from cart similarity."""
import json
import re
import unicodedata


def normalize(text):
    return unicodedata.normalize("NFKC", text or "").lower().replace("’", "'")


NEW_ORDER = re.compile(r"\b(?:new\s+order|(?:commande|comande|command|talab)\s+(?:jdida|jdid|bo[uh]do)|(?:independent|separate)\s+order)\b|talab\s+بوحدو|طلب\s+(?:آخر\s+)?مستقل|طلب\s+جديد")
EXPLANATION = re.compile(r"شرح|توضيح|معلومات|\b(?:explain|explanation|details|expliqu\w*|chre7|chra7)\b")
CHANGE = re.compile(r"\b(?:zid|7yed|7iyed|7ayd|hiyed|khli\s+ghir|bdel|bedel|change|remove|add)\b|زيد|حيد|خلي\s+غير|بدل|غيّر")
ORDER_REF = re.compile(r"\bCMD-\d+\b", re.I)


def intent(text):
    text = normalize(text)
    if NEW_ORDER.search(text):
        return "new"
    # 'zid' used to request more explanation is not a commercial command.
    if EXPLANATION.search(text) and not re.search(r"commande|طلب|order|adresse|address|عنوان|7yed|حيد", text):
        return "discussion"
    if text.strip() in {"zid", "زيد", "add"}:
        return "unspecified"
    if CHANGE.search(text):
        return "amendment"
    return "unspecified"


def order_numbers(context):
    # Numbers only at the start of authoritative gateway-generated order lines.
    return list(dict.fromkeys(re.findall(r"(?m)^\s*(?:-\s*)?#?(CMD-\d+)\b", context or "")))


def explicit_target(text):
    refs = list(dict.fromkeys(ref.upper() for ref in ORDER_REF.findall(text or "")))
    return refs[0] if len(refs) == 1 else None


def clarification(context):
    return "شنو هي الطلبية اللي بغيتي تعدل؟ حدد رقم الطلبية من هاد اللائحة:\n" + (context or "عطيني رقم الطلبية من فضلك.")


def guard_tool(name, args, text, context):
    """Return a direct clarification to block mutation, or None to permit dispatch.

    Explicit customer order numbers override model guesses. The gateway remains
    responsible for tenant checks, target resolution, and all mutations.
    """
    if name not in {"submit_order", "SubmitOrderItems", "submit_order_items", "amend_order"}:
        return None
    state = intent(text)
    target = explicit_target(text)
    candidates = order_numbers(context)
    if state == "discussion":
        return "شنو هي التفاصيل اللي بغيتي نشرح ليك على المنتج؟"
    if state == "amendment" and name != "amend_order":
        return clarification(context)
    if name == "amend_order":
        if args is None:
            return clarification(context)
        if state == "new":
            return "واش كتأكد بغيتي طلبية جديدة مستقلة؟"
        if len(candidates) > 1 and not target:
            return clarification(context)
        if target:
            args["order_number"] = target
        else:
            # A model-supplied number is not evidence of customer target selection.
            args.pop("order_number", None)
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


def final_fragment_quantity(messages):
    """Only later standalone quantities/corrections bind to preceding purchase text."""
    if len(messages) < 2:
        return None
    quantity = None
    for index, message in enumerate(messages):
        if index == 0 or message.type != "text":
            continue
        text = normalize(message.content).strip(" .!?،؟")
        text = re.sub(r"^(?:la|no|non|لا|بل)\s+", "", text)
        text = re.sub(r"\s+(?:pieces?|pièces?|units?|بياسات|قطع|حبات)$", "", text)
        value = int(text) if text.isdecimal() else QUANTITIES.get(text)
        if value is not None and 1 <= value <= 99:
            quantity = value
        elif text:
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
