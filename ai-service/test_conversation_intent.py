from contextlib import ExitStack
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch, MagicMock
import json
import pytest
from app.channel_capabilities import OrderToolOutcome
from app.main import ChatRequest, BufferedMessage, chat_with_agent, chat_with_agent_batch
from app.conversation_intent import guard_tool, intent
from test_wa_purchase_support import install_approved_wa_purchase

SELLER = "c4865f58-17cb-4fb8-a236-8eee3374adef"
CONV = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
PRODUCT = "dfc1efb4-28b9-42b0-804d-9971f96ec441"
ONE = "CMD-000051 | CONFIRMED | HP Pavilion 15 x1"
TWO = ONE + "\nCMD-000052 | CONFIRMED | HP Pavilion 15 x1"


def response(name=None, args=None):
    part = NS(function_call=NS(name=name, args=args) if name else None, text=None if name else '{"reply":"done"}')
    return NS(candidates=[NS(content=NS(role="model", parts=[part]))], text='{"reply":"done"}')


def fragment(text, index):
    return BufferedMessage(type="text", content=text, timestamp=1000 + 3 * index,
                           seller_id=SELLER, sender_phone="212661223344", message_id=f"M{index + 1}",
                           conversation_id=CONV, ai_epoch=1)


async def run_turn(texts, orders, tool, batch, args=None):
    args = args if args is not None else {
        "delivery_name": "Client", "delivery_phone": "0612345678", "city": "Casa", "address": "Centre",
        "items": [{"product_id": PRODUCT, "product_name": "HP Pavilion 15", "quantity": 1}],
        "confirmation": dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False),
    }
    messages = [fragment(text, i) for i, text in enumerate(texts)]
    with ExitStack() as stack:
        def mock(name, **kwargs):
            return stack.enter_context(patch("app.main." + name, new_callable=AsyncMock, **kwargs))
        llm = mock("call_gemini_with_retry", side_effect=[response(tool, args), response()])
        mock("get_seller_catalog_context", return_value=("HP Pavilion 15", "pc", [{"id": PRODUCT, "name": "HP Pavilion 15", "price": 100}]))
        mock("get_active_orders_context", return_value=orders)
        mock("redis_store.get_history", return_value=[])
        mock("redis_store.get_value", return_value=None)
        mock("redis_store.set_value")
        catalog = [{"id": PRODUCT, "name": "HP Pavilion 15", "price": 100}]
        mock("postgres_db.get_products_by_ids", return_value=catalog)
        install_approved_wa_purchase(stack, catalog)
        submit = mock("submit_order_to_gateway", return_value=OrderToolOutcome("created", outcome="SUCCESS"))
        amend = mock("amend_order_to_gateway", return_value="amended")
        if batch:
            # Entry point itself must restore chronological order, not trust callers.
            result = await chat_with_agent_batch(list(reversed(messages)), SELLER, "212661223344", conversation_id=CONV)
        else:
            req = ChatRequest(seller_id=SELLER, user_id="212661223344", message=texts[0],
                              conversation_id=CONV, message_id="M1", ai_epoch=1, source_timestamp=1000)
            result = await chat_with_agent(req)
        return result, submit, amend, llm


@pytest.mark.asyncio
@pytest.mark.parametrize("batch", [False, True])
@pytest.mark.parametrize("text,orders,tool,expected", [
    ("bghit HP wa7d", "", "submit_order", "create"),
    ("zid lia wa7d HP f nafs commande", ONE, "amend_order", "amend"),
    ("zid lia wa7d HP", TWO, "submit_order", "block"),
    ("zid lia wa7d HP f CMD-000052", TWO, "amend_order", "target"),
    ("dir lia HP wa7d f commande jdida", TWO, "submit_order", "create"),
    ("7yed HP", TWO, "submit_order", "block"),
    ("bdel l'adresse", TWO, "amend_order", "block"),
    ("zid شرح شوية على HP", TWO, "submit_order", "discussion"),
])
async def test_intent_matrix(text, orders, tool, expected, batch):
    args = None if tool == "submit_order" else {"order_number": "CMD-000051", "desired_items": [{"product_id": PRODUCT, "quantity": 2}]}
    result, submit, amend, llm = await run_turn([text], orders, tool, batch, args)
    if expected == "create":
        submit.assert_awaited_once(); amend.assert_not_awaited()
    elif expected in {"amend", "target"}:
        submit.assert_not_awaited(); amend.assert_awaited_once()
        actual = amend.call_args.args[-1]
        assert actual.get("order_number") == ("CMD-000052" if expected == "target" else None)
    else:
        submit.assert_not_awaited(); amend.assert_not_awaited()
        assert llm.await_count == 1  # deterministic reply cannot be rewritten as success
        if expected == "block":
            assert "CMD-" not in result["agent_reply"]
            assert "HP Pavilion 15" in result["agent_reply"]
        else:
            assert intent(text) == "discussion"


@pytest.mark.asyncio
@pytest.mark.parametrize("first,last,quantity", [
    ("wakha bghit HP Pavilion 15", "Joj", 2),
    ("wakha bghit HP Pavilion 15", "جوج", 2),
    ("wakha bghit HP Pavilion 15", "deux", 2),
    ("bghit 2 HP", "la 3", 3),
    ("bghit 2 HP", "non trois", 3),
])
async def test_fragments_override_incorrect_model_quantity_and_preserve_metadata(first, last, quantity):
    _, submit, amend, llm = await run_turn([first, last], "", "submit_order", True)
    amend.assert_not_awaited(); submit.assert_awaited_once()
    assert submit.call_args.kwargs["items"][0]["quantity"] == quantity
    assert submit.call_args.kwargs["items"][0]["product_id"] == PRODUCT
    assert submit.call_args.kwargs["items"][0]["product_name"] == "HP Pavilion 15"
    assert submit.call_args.kwargs["message_id"] == "M2"
    parts = llm.call_args_list[0].kwargs["contents"][-1].parts
    texts = [part.text for part in parts if part.text]
    headers = [json.loads(t.removeprefix("CUSTOMER_FRAGMENT ")) for t in texts if t.startswith("CUSTOMER_FRAGMENT ")]
    assert [(h["message_id"], h["timestamp"]) for h in headers] == [("M1", 1000), ("M2", 1003)]
    assert texts.index(first) < texts.index(last)


@pytest.mark.parametrize("text", ["new order", "طلب آخر مستقل", "daba bghit HP wa7d akhor f commande jdida", "bghit wa7d akhor f talab بوحدو"])
def test_explicit_independent_order_is_allowed(text):
    assert guard_tool("submit_order", {}, text, TWO) is None
    assert intent(text) == "new"


def test_model_cannot_guess_latest_order():
    assert guard_tool("amend_order", {"order_number": "CMD-000052"}, "zid lia HP", TWO)


def test_zid_alone_is_not_a_commercial_intent():
    assert intent("zid") == "unspecified"


@pytest.mark.asyncio
async def test_authoritative_active_context_contains_only_confirmed_orders():
    from app.main import get_active_orders_context
    response = MagicMock(status_code=200)
    response.json.return_value = [
        {"orderNumber": "CMD-000051", "status": "CONFIRMED", "items": [{"productName": "HP Pavilion 15", "quantity": 1}]},
        {"orderNumber": "CMD-000052", "status": "CONFIRMED", "items": [{"productName": "HP Pavilion 15", "quantity": 1}]},
        {"orderNumber": "CMD-000050", "status": "SHIPPED", "items": []},
    ]
    with patch("app.main.http_get", new_callable=AsyncMock, return_value=response) as get:
        context = await get_active_orders_context(SELLER, CONV, "212661223344")
        assert context.splitlines() == ['CMD-000051 | CONFIRMED | 1x HP Pavilion 15 | PRODUCT_NAMES=["HP Pavilion 15"]', 'CMD-000052 | CONFIRMED | 1x HP Pavilion 15 | PRODUCT_NAMES=["HP Pavilion 15"]']
        assert get.call_args.kwargs["params"]["conversationId"] == CONV
