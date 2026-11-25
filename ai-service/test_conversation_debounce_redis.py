"""Real Redis Lua regression; isolated UNIX socket, no application Redis data."""
import asyncio
import json
import shutil
import subprocess
import tempfile
from contextlib import ExitStack
from unittest.mock import AsyncMock, patch, MagicMock

import pytest
import redis.asyncio as redis

from app.channel_capabilities import OrderToolOutcome
from app.chat_worker import ChatWorker, LUA_ATOMIC_FLUSH, GUARDIAN_SET, MESSAGE_DEBOUNCE_SECONDS
from app.main import BufferedMessage
from app.conversation_intent import message_order_key
from test_conversation_intent import SELLER, CONV, PRODUCT, response
from test_wa_purchase_support import install_approved_wa_purchase


@pytest.mark.asyncio
async def test_real_redis_debounce_fragments_reach_gemini_and_purchase_as_one_turn(tmp_path):
    executable = shutil.which("redis-server")
    assert executable, "redis-server is required for the debounce integration regression"
    socket_dir = tempfile.TemporaryDirectory(prefix="intent-redis-", dir="/tmp")
    socket = socket_dir.name + "/redis.sock"
    process = subprocess.Popen([executable, "--port", "0", "--unixsocket", socket, "--save", "", "--appendonly", "no"],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    client = redis.Redis(unix_socket_path=socket, decode_responses=True)
    try:
        for _ in range(100):
            try:
                await client.ping()
                break
            except redis.ConnectionError:
                await asyncio.sleep(0.02)
        await client.ping()
        worker = ChatWorker()
        worker.redis = client
        timers = []
        with ExitStack() as stack:
            stack.enter_context(patch.object(worker, "_spawn_debounce_task", side_effect=lambda s, p, token: timers.append(token)))
            stack.enter_context(patch.object(client, "xack", new_callable=AsyncMock))
            for index, text in enumerate(["wakha bghit HP Pavilion 15", "Joj"]):
                await worker._process_single_message(f"{1000000 + 3000 * index}-0", {
                    "sellerId": SELLER, "senderPhone": "212661223344", "messageType": "text",
                    "messageText": text, "messageId": f"M{index+1}", "aiEpoch": "0", "conversationId": CONV,
                })
            assert len(timers) == 2 and timers[0] != timers[1]
            lane = worker._conversation_lane("WHATSAPP", CONV, "212661223344")
            buffer = f"buffer:{SELLER}:{lane}"
            timer = f"timer:{SELLER}:{lane}"
            # Even after obtaining the chat lock, a stale timer must not drain newer messages.
            assert await client.eval(LUA_ATOMIC_FLUSH, 3, timer, buffer, GUARDIAN_SET, timers[0]) == []
            assert await client.llen(buffer) == 2
            with patch("app.chat_worker.asyncio.sleep", new_callable=AsyncMock) as sleep, patch.object(worker, "_run_locked_pipeline", new_callable=AsyncMock) as pipeline:
                await worker._debounce_task(SELLER, lane, timers[0])
                pipeline.assert_not_awaited()
                await worker._debounce_task(SELLER, lane, timers[1])
                pipeline.assert_awaited_once_with(SELLER, lane, timers[1])
                assert all(call.args == (MESSAGE_DEBOUNCE_SECONDS,) for call in sleep.call_args_list)
            raw = await client.eval(LUA_ATOMIC_FLUSH, 3, timer, buffer, GUARDIAN_SET, timers[1])
            assert [json.loads(m)["message_id"] for m in raw] == ["M1", "M2"]
            assert await client.llen(buffer) == 0
            stack.enter_context(patch.object(worker, "_upsert_conversation", new_callable=AsyncMock, return_value={"id": CONV, "status": "AI_HANDLING"}))
            stack.enter_context(patch.object(worker, "_fetch_custom_prompt", new_callable=AsyncMock, return_value=""))
            stack.enter_context(patch("httpx.AsyncClient.post", new_callable=AsyncMock, return_value=MagicMock(status_code=200)))
            def mock(name, **kwargs):
                return stack.enter_context(patch("app.main." + name, new_callable=AsyncMock, **kwargs))
            llm = mock("call_gemini_with_retry", side_effect=[response("submit_order", {
                "delivery_name": "Client", "delivery_phone": "0612345678", "city": "Casa", "address": "Centre",
                "items": [{"product_id": PRODUCT, "product_name": "HP Pavilion 15", "quantity": 1}],
                "confirmation": dict(intent="CONFIRM_ORDER", explicit_approval=True, requested_changes=False, ambiguous=False),
            }), response()])
            mock("get_seller_catalog_context", return_value=("HP Pavilion 15", "pc", []))
            mock("get_active_orders_context", return_value="")
            mock("redis_store.get_history", return_value=[])
            mock("redis_store.get_value", return_value=None)
            mock("redis_store.set_value")
            mock("postgres_db.get_products_by_ids", return_value=[{"id": PRODUCT, "name": "HP Pavilion 15", "price": 100}])
            install_approved_wa_purchase(stack, [{"id": PRODUCT, "name": "HP Pavilion 15", "price": 100}])
            submit = mock("submit_order_to_gateway", return_value=OrderToolOutcome("created", outcome="SUCCESS"))
            # Exercise real worker -> batch -> Gemini boundary -> quantity validation -> dispatch.
            await worker._execute_batch(list(reversed(raw)))
            assert submit.call_args.kwargs["items"][0]["quantity"] == 2
            assert submit.call_args.kwargs["message_id"] == "M2"
            text = [p.text for p in llm.call_args_list[0].kwargs["contents"][-1].parts if p.text]
            assert text.index("wakha bghit HP Pavilion 15") < text.index("Joj")
            assert '"message_id": "M1", "timestamp": 1000.0' in "\n".join(text)
            assert '"message_id": "M2", "timestamp": 1003.0' in "\n".join(text)
    finally:
        await client.aclose()
        process.terminate()
        process.wait(timeout=5)
        socket_dir.cleanup()


def test_equal_timestamp_uses_numeric_stream_sequence():
    common = dict(type="text", content="quantity", timestamp=1000, seller_id=SELLER, sender_phone="212661223344")
    later = BufferedMessage(**common, message_id="M2", stream_id="1000000-10")
    earlier = BufferedMessage(**common, message_id="M1", stream_id="1000000-2")
    assert [m.message_id for m in sorted([later, earlier], key=message_order_key)] == ["M1", "M2"]
