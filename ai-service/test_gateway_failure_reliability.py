"""Gateway failure certainty must survive the actual Python purchase adapters."""
import copy
import json
from unittest.mock import AsyncMock, patch

import httpx
import pytest

from app import main
from app.checkout_context import gateway_failure_outcome, order_outcome
from test_checkout_context import ai_request, complete_prepare_args, context, wire_response
from test_order_gateway_characterization import submit_cart, PRODUCT
from test_whatsapp_purchase import purchase, dependencies, start


@pytest.mark.parametrize("code", ["PURCHASE_STATE_UNAVAILABLE", "PURCHASE_AUTH_UNAVAILABLE"])
@pytest.mark.parametrize("status", [409, 503])
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
async def test_infrastructure_code_survives_submission_without_customer_blame_or_retry(code, status, channel):
    changes = dict(channel=channel, reply_language="en")
    if channel == "INSTAGRAM":
        owned = context()
        changes.update(checkout_id=owned["checkoutId"], request_id="670ba47e-7137-4552-9d63-b515b972991d",
                       checkout_command=owned["orderCommand"])
    with patch.object(main, "http_post", AsyncMock(return_value=wire_response(status, {"code": code}))) as post:
        result = await submit_cart([dict(product_id=PRODUCT, quantity=1)], **changes)
    assert result.outcome == "TRANSIENT_FAILURE" and result.rejection_code == code
    assert result.receipt is None
    assert str(result) == ("ما قدرناش نتاصلو بخدمة الطلبيات دابا. ما تأكدات حتى طلبية بهاد العملية. عافاك حاول من بعد شوية."
                           if channel == "WHATSAPP" else
                           "The order service is currently unavailable. This action has not confirmed an order. Please try again later.")
    post.assert_awaited_once()


@pytest.mark.parametrize("status,body,want", [
    (409, {"code": "INSUFFICIENT_STOCK"}, ("BUSINESS_REJECTION", "INSUFFICIENT_STOCK")),
    (409, {"code": "LOCK_TIMEOUT"}, ("TRANSIENT_FAILURE", "LOCK_TIMEOUT")),
    (400, {"code": "VALIDATION_ERROR"}, ("BUSINESS_REJECTION", "VALIDATION_ERROR")),
    (400, {"code": "FUTURE_UNKNOWN_CODE"}, ("AMBIGUOUS", None)),
    (409, {"errorCode": "FUTURE_UNKNOWN_CODE"}, ("AMBIGUOUS", None)),
    (422, {}, ("AMBIGUOUS", None)),
    (503, {"code": []}, ("AMBIGUOUS", None)),
    (500, "invalid body", ("AMBIGUOUS", None)),
])
def test_only_recognized_error_contracts_establish_rejection(status, body, want):
    assert gateway_failure_outcome(status, body) == want
    result = order_outcome(*want, channel="INSTAGRAM", reply_language="en")
    assert result.rejection_code == want[1]
    assert result.receipt is None


@pytest.mark.parametrize("failure", [wire_response(409, {"code": "PURCHASE_STATE_UNAVAILABLE"}),
                                     httpx.ReadTimeout("Synthetic context read timeout")])
async def test_context_unavailable_preserves_basket_and_uses_no_model_or_order(purchase, failure):
    await start(purchase)
    before = copy.deepcopy(json.loads(next(iter(purchase.client.values.values()))))
    model_calls = purchase.model.await_count
    with patch.object(main, "http_post", AsyncMock(side_effect=failure if isinstance(failure, Exception) else None,
                                                   return_value=failure)) as post:
        result = await purchase.invoke(sequence=2, text="Je confirme.", responses=[])
    after = json.loads(next(iter(purchase.client.values.values())))
    assert result["agent_reply"] == "ما قدرناش نتاصلو بخدمة الطلبيات دابا. ما تأكدات حتى طلبية بهاد العملية. عافاك حاول من بعد شوية."
    assert purchase.model.await_count == model_calls and not purchase.state.order_posts
    assert {key: after[key] for key in ("status", "items", "quote", "purchase_id")} == {
        key: before[key] for key in ("status", "items", "quote", "purchase_id")}
    post.assert_awaited_once()


async def test_instagram_preparation_preserves_technical_reason():
    with patch.object(main.postgres_db, "get_products_by_ids", AsyncMock(return_value=[{
        "id": complete_prepare_args()["product_id"], "name": "Synthetic product", "price": 10, "stock": 10}])), \
         patch.object(main, "http_post", AsyncMock(return_value=wire_response(409, {"code": "PURCHASE_STATE_UNAVAILABLE"}))) as post:
        result = await main.prepare_checkout_to_gateway(ai_request(reply_language="en"), complete_prepare_args(), "I want this product")
    assert result.outcome == "TRANSIENT_FAILURE"
    assert result.rejection_code == "PURCHASE_STATE_UNAVAILABLE"
    post.assert_awaited_once()


@pytest.mark.parametrize("response", [wire_response(201, {}), wire_response(200, {"code": "INSUFFICIENT_STOCK"}),
                                      httpx.ReadTimeout("Synthetic acknowledgment lost")])
async def test_success_status_or_lost_ack_without_receipt_is_ambiguous_and_not_retried(response):
    with patch.object(main, "http_post", AsyncMock(side_effect=response if isinstance(response, Exception) else None,
                                                   return_value=response)) as post:
        result = await submit_cart([dict(product_id=PRODUCT, quantity=1)])
    assert result.outcome == "AMBIGUOUS" and result.receipt is None
    post.assert_awaited_once()
