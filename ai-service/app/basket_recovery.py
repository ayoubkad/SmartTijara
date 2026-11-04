"""Bounded candidate edits and factual shortage messages, never order authority."""
import copy
import json
import unicodedata
import uuid

from app.channel_capabilities import order_reply_language
from app.customer_messages import sanitize_customer_message
from app.trusted_basket import money_text, validate_gateway_quote


def _identifier(value):
    if not isinstance(value, str):
        return None
    try:
        return str(uuid.UUID(value))
    except (ValueError, TypeError, AttributeError):
        return None


def _text(value, maximum):
    return (isinstance(value, str) and bool(value.strip())
            and len(value.encode("utf-16-le", errors="surrogatepass")) // 2 <= maximum)


def _delivery(value):
    if not isinstance(value, dict):
        return None
    result = {}
    for key, maximum in {"delivery_name": 150, "delivery_phone": 30, "city": 100, "address": 1000}.items():
        if value.get(key) is not None:
            if not _text(value[key], maximum):
                return None
            result[key] = value[key]
    return result


def _alias(value, names, *, identifier=False):
    values = [value[name] for name in names if name in value and value[name] is not None]
    if not values:
        return None, True
    normalized = [_identifier(item) if identifier else item.strip() if isinstance(item, str) else None
                  for item in values]
    if any(item is None or item == "" for item in normalized) or len(set(normalized)) != 1:
        return None, False
    return normalized[0], True


def _candidate(item, *, existing=None):
    if not isinstance(item, dict):
        return None
    identifier, valid_id = _alias(item, ("product_id", "productId", "id"), identifier=True)
    name, valid_name = _alias(item, ("product_name", "productName", "name"))
    if not valid_id or not valid_name or name is not None and not _text(name, 255):
        return None
    if existing is not None:
        if identifier is not None and identifier != existing["product_id"]:
            return None
        if name is not None and name.casefold() != existing["product_name"].strip().casefold():
            return None
        result = copy.deepcopy(existing)
    else:
        result = {}
        if identifier is not None:
            result["product_id"] = identifier
        if name is not None:
            result["product_name"] = name
    if not result:
        return None
    quantity = item.get("quantity", result.get("quantity", 1))
    if type(quantity) is not int or not 1 <= quantity <= 99:
        return None
    result["quantity"] = quantity
    prices = [money_text(item[key], candidate=True) for key in ("agreed_unit_price", "agreedUnitPrice")
              if item.get(key) is not None]
    if None in prices or len(set(prices)) > 1:
        return None
    if prices:
        result["agreed_unit_price"] = prices[0]
    return result


def _state_items(state):
    if not isinstance(state, dict) or state.get("status") != "ACTIVE":
        return None
    raw = state.get("items")
    if not isinstance(raw, list) or not 1 <= len(raw) <= 20:
        return None
    items, seen = [], set()
    for value in raw:
        if not isinstance(value, dict) or "quantity" not in value:
            return None
        item = _candidate(value)
        if (item is None or "product_id" not in item or "product_name" not in item
                or item["product_id"] in seen):
            return None
        items.append(item)
        seen.add(item["product_id"])
    return items


def _shortage_rows(values, items=None):
    if not isinstance(values, list) or len(values) > 20:
        return []
    selected = {item["product_id"]: item for item in items or []}
    result, seen = [], set()
    for value in values:
        if not isinstance(value, dict):
            return []
        identifier = _identifier(value.get("product_id"))
        requested, available = value.get("requested_quantity"), value.get("available_quantity")
        name = selected[identifier]["product_name"] if identifier in selected else value.get("product_name")
        if (identifier is None or identifier in seen or not _text(name, 255)
                or type(requested) is not int or not 1 <= requested <= 99
                or type(available) is not int or not 0 <= available < requested
                or items is not None and (identifier not in selected or requested != selected[identifier]["quantity"])):
            return []
        result.append({"product_id": identifier, "product_name": name,
                       "requested_quantity": requested, "available_quantity": available})
        seen.add(identifier)
    return result


def basket_context(state):
    items = _state_items(state)
    delivery = _delivery(state.get("delivery")) if isinstance(state, dict) else None
    if items is None or delivery is None:
        return ""
    facts = {"revision": state.get("revision"), "items": items, "delivery": delivery,
             "shortages": _shortage_rows(state.get("shortages", []), items)}
    if _identifier(state.get("purchase_id")) is not None:
        facts["purchase_id"] = state["purchase_id"]
        facts["commercial_revision"] = state.get("commercial_revision")
    rejected = state.get("rejected_product_ids", [])
    if (isinstance(rejected, list) and len(rejected) <= 20
            and all(_identifier(identifier) == identifier for identifier in rejected)):
        facts["rejected_product_ids"] = list(rejected)
    quote = validate_gateway_quote(state.get("quote"), items, state.get("purchase_id"))
    if quote is not None:
        facts["commercial_quote"] = quote
    return ("\n<current_unconfirmed_basket>\n" + json.dumps(facts, ensure_ascii=False).replace("<", "\\u003c").replace(">", "\\u003e")
            + "\nThese are selected, seller-verified candidate lines from this purchase, not an order or approval. "
              "Keep every unaffected line and delivery field. A short quantity correction refers to the current shortage discussion, "
              "not historical orders or search neighbors. When exactly one shortage exists its product is the contextual target. "
              "Use prepare_checkout on Instagram or the existing authorized WhatsApp order path with the complete corrected basket. "
              "Use update_basket for removal, substitution, cancellation or a clearly independent new basket; UNCLEAR requires a targeted question. "
              "Availability is an old snapshot and must be refreshed; never auto-reduce quantities. "
              "Any agreed_unit_price is an untrusted candidate, not the current catalogue price. "
              "A search result or historical confirmed order never adds a selected line. "
              "Rejected recommendations remain excluded unless this customer explicitly selects them again. "
              "Use the structured selection tool for explicit new lines or quantity changes before checkout; do not reconstruct from historical orders. "
              "A cached commercial quote is a pricing snapshot, never proof of customer approval. "
              "The Gateway alone computes prices, stock and order authorization.\n</current_unconfirmed_basket>\n")


def merge_basket_candidate(arguments, state):
    if not isinstance(arguments, dict):
        return None
    if not isinstance(state, dict) or state.get("status") != "ACTIVE":
        return copy.deepcopy(arguments)
    rows = _state_items(state)
    delivery = _delivery(state.get("delivery"))
    if rows is None or delivery is None:
        return None
    existing = {item["product_id"]: item for item in rows}
    result = {**delivery, **copy.deepcopy(arguments)}
    supplied = arguments.get("items")
    if "items" in arguments:
        if not isinstance(supplied, list) or not supplied or len(supplied) > 20:
            return None
    else:
        has_candidate = any(key in arguments for key in ("product_id", "productId", "id", "product_name",
                                                       "productName", "name", "quantity"))
        supplied = [arguments] if has_candidate else []
    additions, seen = [], set()
    shortages = _shortage_rows(state.get("shortages", []), rows)
    for value in supplied:
        if not isinstance(value, dict):
            return None
        identifier, valid_id = _alias(value, ("product_id", "productId", "id"), identifier=True)
        name, valid_name = _alias(value, ("product_name", "productName", "name"))
        if not valid_id or not valid_name:
            return None
        if identifier is None and name is not None:
            matches = [item for item in rows if item["product_name"].strip().casefold() == name.casefold()]
            if len(matches) > 1:
                return None
            if matches:
                identifier = matches[0]["product_id"]
        if identifier is None and name is None:
            if "quantity" not in value or len(shortages) != 1:
                return None
            identifier = shortages[0]["product_id"]
        candidate = _candidate(value, existing=existing.get(identifier))
        if candidate is None:
            return None
        key = candidate.get("product_id") or "name:" + candidate["product_name"].casefold()
        if key in seen:
            return None
        seen.add(key)
        if identifier in existing:
            existing[identifier] = candidate
        else:
            if identifier in state.get("rejected_product_ids", []):
                return None
            additions.append(candidate)
    if len(existing) + len(additions) > 20:
        return None
    result["items"] = [*existing.values(), *additions]
    return result


def edited_basket(state, arguments, replacement=None):
    items = _state_items(state)
    if items is None or not isinstance(arguments, dict) or arguments.get("ambiguous") is not False:
        return None, "UNCLEAR"
    action = arguments.get("action")
    if not isinstance(action, str):
        return None, "UNCLEAR"
    if action in {"CANCEL", "NEW_PURCHASE"}:
        return [], action
    supplied_identifier = arguments.get("target_product_id")
    identifier = _identifier(supplied_identifier) if supplied_identifier is not None else None
    if supplied_identifier is not None and identifier is None:
        return None, "UNCLEAR"
    shortages = _shortage_rows(state.get("shortages", []), items)
    if identifier is None and len(shortages) == 1:
        identifier = shortages[0]["product_id"]
    selected = [item for item in items if item["product_id"] == identifier]
    if len(selected) != 1:
        return None, "UNCLEAR"
    if action == "SET_QUANTITY":
        quantity = arguments.get("quantity")
        if type(quantity) is not int or not 1 <= quantity <= 99:
            return None, "UNCLEAR"
        selected[0]["quantity"] = quantity
    elif action == "REMOVE_ITEM":
        items = [item for item in items if item["product_id"] != identifier]
    elif action == "REPLACE_ITEM":
        replacement_id = _identifier(replacement.get("id")) if isinstance(replacement, dict) else None
        if replacement_id is None or replacement_id in {item["product_id"] for item in items}:
            return None, "UNCLEAR"
        quantity = arguments.get("quantity", selected[0]["quantity"])
        name = replacement.get("name")
        if type(quantity) is not int or not 1 <= quantity <= 99 or not _text(name, 255):
            return None, "UNCLEAR"
        selected[0].clear()
        selected[0].update(product_id=replacement_id, product_name=name, quantity=quantity)
    else:
        return None, "UNCLEAR"
    return items, "UPDATED" if items else "CANCEL"


def current_shortages(items, products, *, channel=None):
    selected = _state_items({"status": "ACTIVE", "items": items})
    if selected is None or not isinstance(products, list):
        return []
    requested = {item["product_id"]: item for item in selected}
    shortages, seen = [], set()
    for product in products:
        if not isinstance(product, dict):
            return []
        identifier = _identifier(product.get("id"))
        if identifier is None or identifier in seen:
            return []
        seen.add(identifier)
        available = product.get("stock")
        if identifier in requested and type(available) is int and 0 <= available < requested[identifier]["quantity"]:
            item = requested[identifier]
            name = product.get("name") if channel == "WHATSAPP" else item["product_name"]
            shortages.append({"product_id": identifier, "product_name": name,
                              "requested_quantity": item["quantity"], "available_quantity": available})
    return shortages


def _display_name(value):
    if (any(unicodedata.category(character) in {"Cc", "Cf"} for character in value)
            or sanitize_customer_message(value) != value):
        return ""
    return value


def basket_clarification(state, *, current_text="", history=None, custom_prompt=None, reply_language=None):
    language = order_reply_language(current_text, history, custom_prompt, reply_language)
    shortages = _shortage_rows(state.get("shortages", [])) if isinstance(state, dict) else []
    target = " / ".join(name for item in shortages[:3] if (name := _display_name(item["product_name"])))
    replies = {
        "fr": "Quel produit souhaitez-vous modifier{target} ? Précisez la quantité, le retrait ou le remplacement ; les autres lignes restent inchangées.",
        "ar": "شنو هو المنتج اللي بغيتي تبدل{target}؟ وضح الكمية أو الحذف أو البديل، والباقي يبقى كيف ما هو.",
        "en": "Which product would you like to change{target}? Specify its quantity, removal or replacement; the other items remain unchanged.",
    }
    reply = replies[language].format(target=((": " if language == "en" else " : ") + target) if target else "")
    return reply if len(reply.encode("utf-8")) <= 950 else replies[language].format(target="")


def shortage_reply(shortages, *, preserved, current_text="", history=None, custom_prompt=None, reply_language=None,
                   channel=None):
    if channel == "WHATSAPP":
        prefix = "الكمية اللي بغيتي ما متوفراش كاملة." + (" السلة ديالك باقية محفوظة." if preserved else "")
        ending = "بغيتي تنقص الكمية، تحيد هاد المنتج ولا تختار بديل؟ غادي نعاود نتأكد شحال باقي متوفر."
        lines = [f"• {name}: المطلوب {item['requested_quantity']}، المتوفر {item['available_quantity']}"
                 for item in _shortage_rows(shortages)[:3] if (name := _display_name(item["product_name"]))]
        reply = "\n".join([prefix, *lines, ending])
        return reply if len(reply.encode("utf-8")) <= 4000 else "\n".join([prefix, ending])
    language = order_reply_language(current_text, history, custom_prompt, reply_language)
    labels = {"fr": ("demandé", "disponible"), "ar": ("المطلوب", "المتوفر"), "en": ("requested", "available")}
    requested, available = labels[language]
    lines = [f"• {name}: {requested} {item['requested_quantity']}, "
             f"{available} {item['available_quantity']}" for item in _shortage_rows(shortages)[:3]
             if (name := _display_name(item["product_name"]))]
    endings = {
        "fr": "Souhaitez-vous réduire la quantité, retirer ce produit ou choisir un remplacement ? Le stock sera revérifié.",
        "ar": "بغيتي تنقص الكمية، تحيد هاد المنتج ولا تختار بديل؟ غادي نعاود نتحقق من المخزون.",
        "en": "Would you like to reduce the quantity, remove this item or choose a replacement? Stock will be checked again.",
    }
    prefixes = {"fr": "Stock insuffisant.", "ar": "المخزون ما كافيش.", "en": "Insufficient stock."}
    retained = {"fr": " Le panier non confirmé est conservé.", "ar": " السلة ما تأكداتش وباقية محفوظة.",
                "en": " Your unconfirmed basket is retained."}
    reply = prefixes[language] + (retained[language] if preserved else "")
    for line in lines:
        if len("\n".join([reply, line, endings[language]]).encode("utf-8")) <= 950:
            reply += "\n" + line
    return reply + "\n" + endings[language]
