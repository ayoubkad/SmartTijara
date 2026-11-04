"""Prepare and submit the order wire contract without persistence or intent inference."""
import hashlib
import json

import httpx
from app.checkout_context import gateway_json
from app.trusted_basket import money_text

def _valid_price(price):
    return price is None or money_text(price, candidate=True) is not None


def _gateway_item(item, fallback_name, price):
    return {
        "productId": str(item.get("product_id") or item.get("productId") or item.get("id") or "") or None,
        "productName": item.get("product_name") or item.get("productName") or item.get("name") or fallback_name or "المنتج",
        "quantity": item.get("quantity", 1),
        "agreedUnitPrice": price,
    }


def _prepare_order_item(item, fallback_name):
    if not isinstance(item, dict):
        return None, "INVALID_PRODUCT"
    if type(item.get("quantity", 1)) is not int or not 1 <= item.get("quantity", 1) <= 99:
        return None, "INVALID_QUANTITY"
    price = item.get("agreed_unit_price") if item.get("agreed_unit_price") is not None else item.get("agreedUnitPrice")
    if not _valid_price(price):
        return None, "VALIDATION_REJECTED"
    return _gateway_item(item, fallback_name, money_text(price, candidate=True) if price is not None else None), None


def prepare_order_items(items, legacy_item):
    """Validate candidates while retaining their order, split rows and original prices."""
    candidates = items
    if not candidates:
        candidates = [legacy_item] if legacy_item["product_name"] or legacy_item["product_id"] else []
    prepared = []
    for item in candidates:
        candidate, reason = _prepare_order_item(item, legacy_item["product_name"])
        if reason:
            return [], reason
        prepared.append(candidate)
    return prepared, None


def order_idempotency_key(seller_id, conversation_id, message_id, items, normalize_name):
    """Aggregate only for the legacy source-message key, never for the payload."""
    quantities = {}
    for item in items:
        identity = str(item.get("productId") or normalize_name(item.get("productName", ""))).strip().lower()
        quantities[identity] = quantities.get(identity, 0) + int(item.get("quantity", 1))
    canonical = json.dumps(sorted(quantities.items()), separators=(",", ":"), ensure_ascii=False)
    source = f"{seller_id}:{str(conversation_id).strip()}:{canonical}:{str(message_id).strip()}"
    return hashlib.sha256(source.encode()).hexdigest()


def bind_checkout_command(payload, checkout_id, request_id, message_id, checkout_command, canonical_uuid):
    """Bind only gateway-supplied Instagram command values; return a rejection reason."""
    if not canonical_uuid(checkout_id) or not canonical_uuid(request_id) or not isinstance(checkout_command, dict):
        return "CHECKOUT_NOT_READY"
    for key in ("deliveryName", "deliveryPhone", "shippingCity", "shippingAddress", "items", "idempotencyKey"):
        if key not in checkout_command:
            return "CHECKOUT_CONTEXT_INVALID"
        payload[key] = checkout_command[key]
    if payload["idempotencyKey"] != "checkout:" + str(checkout_id):
        return "CHECKOUT_CONTEXT_INVALID"
    payload.update(checkoutId=str(checkout_id), sourceMessageId=str(message_id), requestId=str(request_id),
                   city=payload["shippingCity"], address=payload["shippingAddress"])
    return None


def interpret_order_response(response, seller_id, conversation_id, validate_receipt, classify_failure):
    """Require the existing bound receipt and retain gateway conflict classifications."""
    status = response.status_code
    try:
        data = gateway_json(response)
    except (ValueError, TypeError):
        data = None
    receipt = validate_receipt(data, status, seller_id, conversation_id)
    if receipt is not None:
        return "SUCCESS", None, receipt, status
    if status in {200, 201}:
        return "AMBIGUOUS", None, None, status
    outcome, reason = classify_failure(status, data)
    return outcome, reason, None, status if type(status) is int else 0


async def send_order_once(payload, post, gateway_base_url, interpret_response, result):
    """Make one POST with the original timeout and exception boundary, including callbacks."""
    try:
        response = await post(f"{gateway_base_url()}/api/internal/orders", json=payload, timeout=10.0)
        outcome, reason, receipt, status = interpret_response(response)
        return result(outcome, reason, receipt, status)
    except (httpx.ConnectError, httpx.ConnectTimeout, httpx.PoolTimeout):
        return result("TRANSIENT_FAILURE")
    except Exception:
        # A lost acknowledgement can follow a commit. Never retry or recheck here.
        # CancelledError and other BaseExceptions deliberately propagate.
        return result("AMBIGUOUS")
