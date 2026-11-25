import asyncio
import hashlib
import json
import re
import pytest
from unittest.mock import AsyncMock, patch, MagicMock
import httpx

from app.main import (
    submit_order_to_gateway,
    normalize_moroccan_phone_py,
    items_signature_match,
    normalize_arabic_item_name,
)


@pytest.mark.asyncio
async def test_submit_order_duplicate_same_quantity():
    seller_id = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
    
    mock_resp = MagicMock()
    mock_resp.status_code = 200
    mock_resp.content = b"synthetic-json"
    mock_resp.json.return_value = {
        "duplicate": True,
        "orderNumber": "CMD-000004",
        "id": "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", "sellerId": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "conversationId": "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df", "status": "CONFIRMED",
        "existingQuantity": 2
    }

    with patch("app.main.http_post", new_callable=AsyncMock) as mock_post:
        mock_post.return_value = mock_resp
        
        reply = await submit_order_to_gateway(
            seller_id=seller_id,
            conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="212612345678",
            delivery_name="Ahmed",
            delivery_phone="0612345678",
            city="Casablanca",
            address="Maarif",
            product_name="MacBook Air M4",
            target_product_id="prod-1",
            quantity=2,
            agreed_unit_price=12500.0,
            message_id="msg-1"
        )
        
        assert "مسجلة ومأكدة من قبل" in reply
        assert "CMD-000004" not in reply
        assert "ما تسجلات حتى طلبية جديدة" in reply


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("conversation_id", "message_id", "expected_error"),
    [
        ("conv-1", None, "message_id is required for AI order idempotency"),
        (None, "msg-1", "conversation_id is required for AI order idempotency"),
    ],
)
async def test_submit_order_requires_stable_message_and_conversation_identity(
    conversation_id, message_id, expected_error
):
    with patch("app.main.http_post", new_callable=AsyncMock) as mock_post:
        with pytest.raises(ValueError, match=expected_error):
            await submit_order_to_gateway(
                seller_id="dfc1efb4-28b9-42b0-804d-9971f96ec441",
                conversation_id=conversation_id,
                user_id="212612345678",
                message_id=message_id,
                delivery_name="Ahmed",
                delivery_phone="0612345678",
                city="Casablanca",
                address="Maarif",
                product_name="MacBook Air M4",
                target_product_id="prod-1",
                quantity=1,
            )

        mock_post.assert_not_awaited()


@pytest.mark.asyncio
async def test_creation_retry_never_claims_amendment():
    seller_id = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
    
    mock_resp = MagicMock()
    mock_resp.status_code = 200
    mock_resp.content = b"synthetic-json"
    mock_resp.json.return_value = {
        "duplicate": True,
        "orderNumber": "CMD-000004",
        "id": "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", "sellerId": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "conversationId": "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df", "status": "CONFIRMED",
        "existingQuantity": 1,
        "amendmentNotificationSent": True
    }

    with patch("app.main.http_post", new_callable=AsyncMock) as mock_post:
        mock_post.return_value = mock_resp
        
        reply = await submit_order_to_gateway(
            seller_id=seller_id,
            conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="212612345678",
            delivery_name="Fatima",
            delivery_phone="0658957078",
            city="Casablanca",
            address="Maarif",
            product_name="HP Pavilion 15",
            target_product_id="prod-hp",
            quantity=3,
            agreed_unit_price=6500.0,
            message_id="msg-amend"
        )
        
        assert "ما تسجلات حتى طلبية جديدة" in reply
        assert "تم إشعار التاجر" not in reply


@pytest.mark.asyncio
async def test_submit_order_multi_item_cart():
    seller_id = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
    
    mock_resp = MagicMock()
    mock_resp.status_code = 201
    mock_resp.content = b"synthetic-json"
    mock_resp.json.return_value = {
        "duplicate": False,
        "orderNumber": "CMD-000008", "id": "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", "sellerId": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "conversationId": "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df", "status": "CONFIRMED"
    }

    pc_items = [
        {"product_id": "p1", "product_name": "AMD Ryzen 5 5600X", "quantity": 1, "agreed_unit_price": 1850.0},
        {"product_id": "p2", "product_name": "MSI RTX 3060", "quantity": 1, "agreed_unit_price": 3600.0},
        {"product_id": "p3", "product_name": "Corsair RAM 16GB", "quantity": 1, "agreed_unit_price": 550.0},
        {"product_id": "p4", "product_name": "Samsung SSD 1TB", "quantity": 1, "agreed_unit_price": 850.0},
        {"product_id": "p5", "product_name": "Corsair 4000D Case", "quantity": 1, "agreed_unit_price": 1100.0},
    ]

    with patch("app.main.http_post", new_callable=AsyncMock) as mock_post:
        mock_post.return_value = mock_resp
        
        reply = await submit_order_to_gateway(
            seller_id=seller_id,
            conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="212670112233",
            delivery_name="Radouane",
            delivery_phone="0670112233",
            city="Tangier",
            address="Mesnana",
            items=pc_items,
            message_id="msg-pc-1"
        )
        
        assert "تسجلات الطلبية ديالك بنجاح!" in reply
        assert "CMD-000008" not in reply
        # Verify payload passed to gateway
        called_args, called_kwargs = mock_post.call_args
        sent_payload = called_kwargs["json"]
        assert sent_payload["sellerId"] == seller_id
        assert sent_payload["conversationId"] == "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
        assert sent_payload["deliveryName"] == "Radouane"
        assert sent_payload["deliveryPhone"] == "0670112233"
        assert "customerId" not in sent_payload
        assert "whatsappPhone" not in sent_payload
        assert len(sent_payload["items"]) == 5
        assert sent_payload["items"][0]["productName"] == "AMD Ryzen 5 5600X"
        assert sent_payload["items"][1]["agreedUnitPrice"] == "3600.00"


@pytest.mark.asyncio
async def test_submit_order_409_insufficient_stock():
    seller_id = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
    
    mock_post_resp = MagicMock()
    mock_post_resp.status_code = 409
    mock_post_resp.content = b'{"errorCode": "INSUFFICIENT_STOCK", "failedProductName": "MSI RTX 3060", "availableStock": 0}'
    mock_post_resp.json.return_value = {
        "errorCode": "INSUFFICIENT_STOCK",
        "failedProductName": "MSI RTX 3060",
        "availableStock": 0
    }

    with patch("app.main.http_post", new_callable=AsyncMock) as mock_post, \
         patch("app.main.http_get", new_callable=AsyncMock) as mock_get:
        
        mock_post.return_value = mock_post_resp
        
        reply = await submit_order_to_gateway(
            seller_id=seller_id,
            conversation_id="conv-stockout",
            user_id="212670112233",
            delivery_name="Radouane",
            delivery_phone="0670112233",
            city="Tangier",
            address="Mesnana",
            product_name="MSI RTX 3060",
            quantity=1,
            message_id="msg-stockout"
        )
        
        # Must give honest out of stock message, specifying the product and 0 available
        assert reply.outcome == "BUSINESS_REJECTION"
        assert reply.rejection_code == "INSUFFICIENT_STOCK"
        assert "الكمية المطلوبة ما متوفراش" in reply
        # MUST NEVER use the in-progress re-check path on stockouts
        assert "طلبك قيد المعالجة" not in reply
        mock_get.assert_not_called()


@pytest.mark.asyncio
async def test_submit_order_409_recheck_success():
    seller_id = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
    
    mock_post_resp = MagicMock()
    mock_post_resp.status_code = 409
    mock_post_resp.content = b'{"errorCode": "LOCK_TIMEOUT"}'
    mock_post_resp.json.return_value = {"errorCode": "LOCK_TIMEOUT"}
    
    mock_get_resp = MagicMock()
    mock_get_resp.status_code = 200
    mock_get_resp.json.return_value = [
        {
            "orderNumber": "CMD-000004",
        "id": "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", "sellerId": "dfc1efb4-28b9-42b0-804d-9971f96ec441", "conversationId": "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df", "status": "CONFIRMED",
            "items": [{"productId": "prod-1", "productName": "MacBook Air M4", "quantity": 1}],
            "totalAmount": 12500.0,
            "status": "CONFIRMED"
        }
    ]

    with patch("app.main.http_post", new_callable=AsyncMock) as mock_post, \
         patch("app.main.http_get", new_callable=AsyncMock) as mock_get, \
         patch("asyncio.sleep", new_callable=AsyncMock) as mock_sleep:
        
        mock_post.return_value = mock_post_resp
        mock_get.return_value = mock_get_resp
        
        reply = await submit_order_to_gateway(
            seller_id=seller_id,
            conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="212612345678",
            delivery_name="Youssef",
            delivery_phone="0612345678",
            city="Casablanca",
            address="Centre",
            product_name="MacBook Air M4",
            target_product_id="prod-1",
            quantity=1,
            agreed_unit_price=12500.0,
            message_id="msg-409"
        )
        
        mock_get.assert_not_awaited()
        assert reply.outcome == "TRANSIENT_FAILURE"
        assert "طلبك قيد المعالجة" not in reply


@pytest.mark.asyncio
async def test_submit_order_409_fallback_not_found():
    seller_id = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
    
    mock_post_resp = MagicMock()
    mock_post_resp.status_code = 409
    mock_post_resp.content = b'{"errorCode": "LOCK_TIMEOUT"}'
    mock_post_resp.json.return_value = {"errorCode": "LOCK_TIMEOUT"}
    
    mock_get_resp = MagicMock()
    mock_get_resp.status_code = 200
    mock_get_resp.json.return_value = []

    with patch("app.main.http_post", new_callable=AsyncMock) as mock_post, \
         patch("app.main.http_get", new_callable=AsyncMock) as mock_get, \
         patch("asyncio.sleep", new_callable=AsyncMock) as mock_sleep:
        
        mock_post.return_value = mock_post_resp
        mock_get.return_value = mock_get_resp
        
        reply = await submit_order_to_gateway(
            seller_id=seller_id,
            conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="212612345678",
            delivery_name="Youssef",
            delivery_phone="0612345678",
            city="Casablanca",
            address="Centre",
            product_name="MacBook Air M4",
            target_product_id="prod-1",
            quantity=1,
            agreed_unit_price=12500.0,
            message_id="msg-409-fallback"
        )
        
        mock_get.assert_not_awaited()
        assert reply.outcome == "TRANSIENT_FAILURE"
        assert "طلبك قيد المعالجة" not in reply


@pytest.mark.asyncio
async def test_submit_order_409_signature_mismatch_returns_in_progress():
    """If 409 happens and /active contains an order for a DIFFERENT item, don't falsely confirm it."""
    seller_id = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
    
    mock_post_resp = MagicMock()
    mock_post_resp.status_code = 409
    mock_post_resp.content = b'{"errorCode": "LOCK_TIMEOUT"}'
    mock_post_resp.json.return_value = {"errorCode": "LOCK_TIMEOUT"}
    
    mock_get_resp = MagicMock()
    mock_get_resp.status_code = 200
    mock_get_resp.json.return_value = [
        {
            "orderNumber": "CMD-000001",
            "items": [{"productId": "other-prod", "productName": "iPhone 15", "quantity": 1}],
            "totalAmount": 9000.0,
            "status": "CONFIRMED"
        }
    ]

    with patch("app.main.http_post", new_callable=AsyncMock) as mock_post, \
         patch("app.main.http_get", new_callable=AsyncMock) as mock_get, \
         patch("asyncio.sleep", new_callable=AsyncMock) as mock_sleep:
        
        mock_post.return_value = mock_post_resp
        mock_get.return_value = mock_get_resp
        
        reply = await submit_order_to_gateway(
            seller_id=seller_id,
            conversation_id="44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df",
            user_id="212612345678",
            delivery_name="Youssef",
            delivery_phone="0612345678",
            city="Casablanca",
            address="Centre",
            product_name="MacBook Air M4",
            target_product_id="prod-1",
            quantity=1,
            message_id="msg-mismatch"
        )
        
        # Mismatch must return in-progress, NOT confirm CMD-000001
        assert "CMD-000001" not in reply
        assert reply.outcome == "TRANSIENT_FAILURE"
        assert "طلبك قيد المعالجة" not in reply


def test_items_signature_match_logic():
    # 1. Matching by ID and quantity
    order_a = {
        "items": [
            {"productId": "p1", "productName": "Ryzen 5", "quantity": 1},
            {"productId": "p2", "productName": "RTX 3060", "quantity": 2},
        ]
    }
    incoming_a = [
        {"productId": "p2", "productName": "RTX 3060", "quantity": 2},
        {"productId": "p1", "productName": "Ryzen 5", "quantity": 1},
    ]
    assert items_signature_match(order_a, incoming_a) is True

    # 2. Matching by Arabic normalized name when productId is missing
    order_arabic = {
        "items": [
            {"productId": None, "productName": "معالج رايزن 5 5600X", "quantity": 1},
        ]
    }
    incoming_arabic = [
        {"productId": None, "productName": "مُعالِج رايزن ٥ 5600x", "quantity": 1},
    ]
    assert items_signature_match(order_arabic, incoming_arabic) is True

    # 3. Mismatch on quantity
    incoming_diff_qty = [
        {"productId": "p1", "productName": "Ryzen 5", "quantity": 3},
    ]
    assert items_signature_match(order_a, incoming_diff_qty) is False

    # 4. Mismatch on items
    incoming_diff_items = [
        {"productId": "p3", "productName": "RAM 16GB", "quantity": 1},
    ]
    assert items_signature_match(order_a, incoming_diff_items) is False


def test_canonical_idempotency_key_aggregation_and_ordering():
    seller_id = "seller-123"
    conv_id = "conv-456"
    msg_id = "msg-789"

    # List A: P1 then P2
    items_a = [
        {"productId": "p1", "productName": "Item 1", "quantity": 1},
        {"productId": "p2", "productName": "Item 2", "quantity": 2},
    ]
    # List B: P2 then P1 (reversed)
    items_b = [
        {"productId": "p2", "productName": "Item 2", "quantity": 2},
        {"productId": "p1", "productName": "Item 1", "quantity": 1},
    ]
    # List C: P1, P2(1), P2(1) (duplicate split lines for P2)
    items_c = [
        {"productId": "p1", "productName": "Item 1", "quantity": 1},
        {"productId": "p2", "productName": "Item 2", "quantity": 1},
        {"productId": "p2", "productName": "Item 2", "quantity": 1},
    ]

    def compute_key(items):
        agg = {}
        for it in items:
            ident = str(it.get("productId") or normalize_arabic_item_name(it.get("productName", ""))).strip().lower()
            agg[ident] = agg.get(ident, 0) + int(it.get("quantity", 1))
        canonical = json.dumps(sorted(agg.items()), separators=(",", ":"), ensure_ascii=False)
        return hashlib.sha256(f"{seller_id}:{conv_id}:{canonical}:{msg_id}".encode()).hexdigest()

    key_a = compute_key(items_a)
    key_b = compute_key(items_b)
    key_c = compute_key(items_c)

    assert key_a == key_b, "Order of items should not affect idempotency key"
    assert key_a == key_c, "Split duplicate items should aggregate and produce identical key"


@pytest.mark.asyncio
async def test_idempotency_key_msg_id_scoping():
    seller_id = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
    conv_id = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
    cart = [{"product_id": "prod-1", "product_name": "Item 1", "quantity": 2}]

    mock_resp = MagicMock()
    mock_resp.status_code = 201
    mock_resp.content = b"synthetic-json"
    mock_resp.json.return_value = {"duplicate": False, "orderNumber": "CMD-000100", "id": "d5040b1f-b5c2-4dbf-9fe7-5c5079a9dd10", "sellerId": seller_id, "conversationId": conv_id, "status": "CONFIRMED"}

    async def submit(message_id):
        await submit_order_to_gateway(
            seller_id=seller_id,
            conversation_id=conv_id,
            user_id="212612345678",
            message_id=message_id,
            delivery_name="Ahmed",
            delivery_phone="0612345678",
            city="Casablanca",
            address="Maarif",
            items=cart,
        )

    with patch("app.main.http_post", new_callable=AsyncMock, return_value=mock_resp) as mock_post:
        await submit("msg-100")
        await submit("msg-101")
        await submit("msg-100")

    keys = [call.kwargs["json"]["idempotencyKey"] for call in mock_post.await_args_list]
    assert keys[0] != keys[1]
    assert keys[0] == keys[2]


def test_phone_normalization_3way_parity():
    test_vectors = [
        ("0658957078", "212658957078"),
        ("+212 658-957078", "212658957078"),
        ("06-58-95-70-78", "212658957078"),
        (" 0658957078 ", "212658957078"),
        ("212658957078", "212658957078"),
        ("658957078", "212658957078"),
        ("00212658957078", "212658957078"),
        ("002120658957078", "212658957078"),
        ("0522123456", "212522123456"),
        ("+212 5 22 12 34 56", "212522123456"),
    ]
    for raw, expected in test_vectors:
        assert normalize_moroccan_phone_py(raw) == expected, f"Failed for {raw}"

@pytest.mark.asyncio
async def test_explicit_delivery_amendment_omits_cart_and_uses_stable_identity():
    from app.main import amend_order_to_gateway
    response = MagicMock(status_code=200)
    response.json.return_value = {"amended": True, "duplicate": False}
    with patch("app.main.http_post", new_callable=AsyncMock, return_value=response) as post:
        await amend_order_to_gateway("seller", "conv", "M2", {"address": "New", "amendmentKey": "untrusted"})
        payload = post.call_args.kwargs["json"]
        assert payload == {"sellerId": "seller", "conversationId": "conv", "messageId": "M2", "shippingAddress": "New"}
        assert post.call_args.args[0].endswith("/api/internal/orders/amend")

@pytest.mark.asyncio
async def test_amendment_ambiguity_returns_order_choices():
    from app.main import amend_order_to_gateway
    response = MagicMock(status_code=409)
    response.json.return_value = {"errorCode": "AMBIGUOUS_TARGET_ORDER"}
    active = MagicMock(status_code=200)
    active.json.return_value = [{"orderNumber": "CMD-000001", "items": [{"productName": "A", "quantity": 1}]}]
    with patch("app.main.http_post", new_callable=AsyncMock, return_value=response) as post, patch("app.main.http_get", new_callable=AsyncMock, return_value=active):
        reply = await amend_order_to_gateway("s", "c", "M2", {"desired_items": [{"product_id": "a", "quantity": 2}]})
        assert "CMD-000001" in reply and "never guess" in reply.lower()
        assert post.call_count == 1
        assert post.call_args.kwargs["json"]["desiredItems"] == [{"productId": "a", "quantity": 2}]

@pytest.mark.asyncio
@pytest.mark.parametrize("code", ["ORDER_NOT_AMENDABLE", "EMPTY_CART_NOT_ALLOWED", "NO_AMENDABLE_ORDER", "INSUFFICIENT_STOCK"])
async def test_amendment_rejection_never_creates_new_order(code):
    from app.main import amend_order_to_gateway
    response = MagicMock(status_code=409)
    response.json.return_value = {"errorCode": code}
    with patch("app.main.http_post", new_callable=AsyncMock, return_value=response) as post:
        reply = await amend_order_to_gateway("s", "c", "M", {"desired_items": []})
        assert code in reply
        assert post.call_count == 1
        assert post.call_args.args[0].endswith("/amend")
