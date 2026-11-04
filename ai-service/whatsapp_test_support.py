"""Explicit source-bound Gateway contracts for isolated orchestration tests."""
import copy
from contextlib import contextmanager
from decimal import Decimal
import hashlib
import json
import time
from types import SimpleNamespace
from unittest.mock import patch
import uuid

from app import main
from app.pending_basket import PendingBasketStore
from app.trusted_basket import render_basket_summary
from test_pending_basket import MemoryRedis


def commercial_quote(items, products, *, purchase_id=None, delivery=None):
    catalog = {product["id"]: product for product in products}
    lines = []
    for item in items:
        identifier = item.get("product_id", item.get("productId"))
        product = catalog[identifier]
        quantity = item["quantity"]
        price = Decimal(str(product["price"]))
        supplied = item.get("agreed_unit_price", item.get("agreedUnitPrice"))
        unit = price if supplied is None else Decimal(str(supplied))
        lines.append(dict(productId=identifier, productName=product["name"], quantity=quantity,
            catalogUnitPrice=f"{price:.2f}", unitPrice=f"{unit:.2f}",
            lineDiscount=f"{(price - unit) * quantity:.2f}", lineTotal=f"{unit * quantity:.2f}"))
    subtotal = sum((Decimal(row["catalogUnitPrice"]) * row["quantity"] for row in lines), Decimal(0))
    total = sum((Decimal(row["lineTotal"]) for row in lines), Decimal(0))
    fingerprint = hashlib.sha256(json.dumps(lines, sort_keys=True).encode()).hexdigest()
    value = dict(status="APPROVED", purchaseId=purchase_id or str(uuid.uuid4()), fingerprint=fingerprint,
        currency="MAD", items=lines, subtotal=f"{subtotal:.2f}", discount=f"{subtotal - total:.2f}",
        total=f"{total:.2f}", additionalCharges="0.00", delivery={target: (delivery or {}).get(source)
            for source, target in {"delivery_name": "deliveryName", "delivery_phone": "deliveryPhone",
                                   "city": "shippingCity", "address": "shippingAddress"}.items()})
    value["summary"] = render_basket_summary(value, maximum_bytes=4000)
    return value


@contextmanager
def approved_purchase_transport(items, products, delivery, *, clock=time.time, initial_delivery=None):
    """Use the real Python purchase gate with a pre-approved, owned HTTP ledger."""
    original_post = main.http_post
    original_single = main.chat_with_agent
    original_batch = main.chat_with_agent_batch
    store = PendingBasketStore(MemoryRedis(), clock=clock)
    contexts = {}
    consent_posts = []

    async def single(request, deadline=None):
        request = request.model_copy(update={"ai_epoch": 1, "source_timestamp": clock() - 1,
                    "message_id": request.message_id or "synthetic-wa-source"})
        return await original_single(request, deadline)

    async def batch(messages, seller_id, user_id, *arguments, **keywords):
        messages = [message.model_copy(update={"ai_epoch": 1,
                    "timestamp": clock() - 1 + index / 1000})
                    for index, message in enumerate(sorted(messages, key=lambda value: value.timestamp))]
        return await original_batch(messages, seller_id, user_id, *arguments, **keywords)

    async def post(url, **arguments):
        if "/whatsapp/purchase/" not in url:
            return await original_post(url, **arguments)
        payload = arguments["json"]
        assert payload["aiEpoch"] == 1 and payload["sourceMessageId"]
        assert arguments["timeout"] == 5.0
        consent_posts.append(copy.deepcopy(payload))
        owner = (payload["sellerId"], payload["conversationId"])
        if owner not in contexts:
            contexts[owner] = commercial_quote(items, products,
                delivery=delivery if initial_delivery is None else initial_delivery,
                purchase_id=str(uuid.uuid5(uuid.NAMESPACE_URL, ":".join(owner))))
        context = contexts[owner]
        source = dict(messageId=payload["sourceMessageId"], text="Current genuine synthetic customer source")
        if url.endswith("/quote"):
            proposed = commercial_quote(payload["items"], products, purchase_id=context["purchaseId"],
                delivery={source: payload.get(target) for source, target in {
                    "delivery_name": "deliveryName", "delivery_phone": "deliveryPhone",
                    "city": "shippingCity", "address": "shippingAddress"}.items()})
            changed_delivery = any(value and proposed["delivery"].get(field) != value
                                   for field, value in context["delivery"].items())
            if proposed["fingerprint"] != context["fingerprint"] or changed_delivery:
                proposed["status"] = "QUOTED"
            contexts[owner] = context = proposed
        else:
            assert url.endswith("/context")
        response = dict(context, source=source, sources=[])
        return SimpleNamespace(status_code=200, json=lambda **kwargs: copy.deepcopy(response))

    with patch.object(main, "PendingBasketStore", return_value=store), \
         patch.object(main, "http_post", side_effect=post), \
         patch.object(main, "chat_with_agent", side_effect=single), \
         patch.object(main, "chat_with_agent_batch", side_effect=batch):
        yield SimpleNamespace(store=store, contexts=contexts, consent_posts=consent_posts)
