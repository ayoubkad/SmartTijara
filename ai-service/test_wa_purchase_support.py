"""Shared WhatsApp purchase gateway stub for legacy order-flow test suites."""
from __future__ import annotations

import copy
import hashlib
import json
import uuid
from decimal import Decimal
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from app import main
from app.pending_basket import PendingBasketStore
from test_stock_basket_recovery import BasketRedis


def _money_str(value: Decimal) -> str:
    return f"{value:.2f}"


def _build_quote_items(raw_items: list[dict], products_by_id: dict[str, dict]) -> tuple[list[dict], Decimal, Decimal, Decimal]:
    items = []
    subtotal = Decimal("0.00")
    total = Decimal("0.00")
    discount = Decimal("0.00")
    for raw in raw_items:
        product_id = str(raw["productId"])
        product = products_by_id.get(product_id, {})
        catalog_price = Decimal(str(product.get("price", raw.get("agreedUnitPrice") or "100.00")))
        unit = Decimal(str(raw["agreedUnitPrice"])) if raw.get("agreedUnitPrice") is not None else catalog_price
        quantity = int(raw["quantity"])
        line_total = unit * quantity
        line_discount = (catalog_price - unit) * quantity
        items.append({
            "productId": product_id,
            "productName": raw.get("productName") or product.get("name") or "Product",
            "quantity": quantity,
            "catalogUnitPrice": _money_str(catalog_price),
            "unitPrice": _money_str(unit),
            "lineDiscount": _money_str(line_discount),
            "lineTotal": _money_str(line_total),
        })
        subtotal += catalog_price * quantity
        total += line_total
        discount += line_discount
    return items, subtotal, total, discount


def install_approved_wa_purchase(stack, catalog_products: list[dict], *, order_post=None):
    """Install in-memory PendingBasketStore and approved WhatsApp purchase API stubs."""
    products_by_id = {str(product["id"]): product for product in catalog_products}
    store = PendingBasketStore(BasketRedis(), clock=lambda: 1005)
    quote_posts: list[dict] = []

    async def post_router(url: str, **kwargs):
        payload = kwargs.get("json") or {}
        if url.endswith("/purchase/context"):
            source = {"messageId": payload["sourceMessageId"], "text": ""}
            body = {"status": "NONE", "source": source, "sources": [source]}
            return SimpleNamespace(status_code=200, json=lambda b=body, **_: copy.deepcopy(b))
        if url.endswith("/purchase/quote"):
            quote_posts.append(copy.deepcopy(payload))
            items, subtotal, total, discount = _build_quote_items(payload.get("items") or [], products_by_id)
            fingerprint = hashlib.sha256(json.dumps(items, sort_keys=True).encode()).hexdigest()
            delivery = {
                key: payload.get(key)
                for key in ("deliveryName", "deliveryPhone", "shippingCity", "shippingAddress")
            }
            summary = "هادي الطلبية ديالك:\n\n" + "\n\n".join(
                f"• {item['productName']}\n  الكمية: {item['quantity']} — الثمن للوحدة: {Decimal(item['unitPrice']):f} درهم"
                for item in items
            ) + f"\n\nالمجموع: {total.normalize():f} درهم\n\nواش كتأكد هاد الطلبية؟"
            source = {"messageId": payload["sourceMessageId"], "text": ""}
            body = {
                "status": "APPROVED",
                "purchaseId": payload.get("purchaseId") or str(uuid.uuid4()),
                "fingerprint": fingerprint,
                "currency": "MAD",
                "items": items,
                "subtotal": _money_str(subtotal),
                "discount": _money_str(discount),
                "total": _money_str(total),
                "additionalCharges": "0.00",
                "delivery": delivery,
                "summary": summary,
                "source": source,
                "sources": [],
            }
            return SimpleNamespace(status_code=200, json=lambda b=body, **_: copy.deepcopy(b))
        if order_post is not None:
            return await order_post(url, **kwargs)
        raise AssertionError(f"Unexpected http_post URL: {url}")

    stack.enter_context(patch.object(main, "PendingBasketStore", return_value=store))
    stack.enter_context(patch.object(main, "review_mutation", AsyncMock(return_value=True)))
    stack.enter_context(patch.object(main, "http_post", AsyncMock(side_effect=post_router)))
    return SimpleNamespace(store=store, quote_posts=quote_posts)
