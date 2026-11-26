"""Actual Redis Lua plus a controlled clock; no model/provider/production calls."""
import asyncio
import datetime
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import time
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, MagicMock, patch

import pytest
import redis.asyncio as redis_async
import redis as redis_sync

from app import chat_worker as worker_module
from app.chat_worker import ChatWorker, STREAM_KEY, GROUP_NAME, GUARDIAN_SET, LUA_BUFFER_ADD, LUA_ATOMIC_FLUSH
from app.main import BufferedMessage, ChatRequest, ChatMessageFragment, chat_with_agent

SELLER = "a75fb482-5acc-4c21-9086-e093666814d1"
CONVERSATION = "44cfdd4f-5bd9-4e38-9fa5-7346bcebc2df"
INTEGRATION = "e0457bb6-bd88-44d4-841b-c05b237deea7"
REQUEST = "be76c245-0c3e-4192-a4ee-28f789fe7631"
PARTICIPANT = "123456789012345678901234567890"
REAL_SLEEP = asyncio.sleep


@pytest.fixture(autouse=True)
def isolated_semantic_veto():
    """Keep worker evidence isolated; dedicated suites exercise real semantic vetoes."""
    with patch("app.main.review_cart_completeness", AsyncMock(return_value=True)), \
         patch("app.main.review_informational_reply", AsyncMock(return_value=True)):
        yield


@pytest.fixture
def redis_server(tmp_path):
    executable = shutil.which("redis-server")
    if not executable:
        pytest.skip("Isolated Lua validation requires redis-server")
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]
    process = subprocess.Popen([executable, "--bind", "127.0.0.1", "--port", str(port),
                                "--save", "", "--appendonly", "no", "--dir", str(tmp_path)],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    client = redis_sync.Redis(host="127.0.0.1", port=port, socket_connect_timeout=0.2)
    try:
        for _ in range(100):
            if process.poll() is not None:
                raise RuntimeError("Disposable Redis failed to start")
            try:
                if client.info("server")["process_id"] == process.pid:
                    break
            except redis_sync.ConnectionError:
                time.sleep(0.01)
        else:
            raise RuntimeError("Disposable Redis was not reachable")
        yield port
    finally:
        client.close()
        process.terminate()
        try:
            process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=3)


@pytest.fixture
async def isolated_redis(redis_server):
    client = redis_async.Redis(host="127.0.0.1", port=redis_server, decode_responses=True)
    await client.xgroup_create(STREAM_KEY, GROUP_NAME, id="0", mkstream=True)
    try:
        yield client
    finally:
        await client.aclose()


class Clock:
    def __init__(self):
        self.now = 1000.0
        self.waiters = []

    async def sleep(self, delay):
        future = asyncio.get_running_loop().create_future()
        self.waiters.append((self.now + delay, future))
        await future

    async def advance(self, seconds):
        self.now += seconds
        for deadline, future in self.waiters:
            if deadline <= self.now + 0.000001 and not future.done():
                future.set_result(None)
        for _ in range(12):
            await REAL_SLEEP(0.001)


def event(channel="WHATSAPP", source="synthetic-1", **changes):
    values = {"channel": channel, "sellerId": SELLER, "conversationId": CONVERSATION,
              "messageType": "text", "messageId": source, "messageText": "synthetic fragment",
              "senderPhone": "212600000001", "aiEpoch": "0"}
    if channel == "INSTAGRAM":
        values.update(integrationId=INTEGRATION, externalParticipantId=PARTICIPANT,
                      requestId=REQUEST, text="synthetic fragment")
    values.update(changes)
    return values


async def enqueue(worker, data, sequence=0, at=1000.0):
    msg_id = await worker.redis.xadd(STREAM_KEY, data, id=f"{int(at * 1000)}-{sequence}")
    await worker.redis.xreadgroup(GROUP_NAME, f"synthetic-{id(worker)}", {STREAM_KEY: ">"}, count=1)
    await worker._process_single_message(msg_id, data)
    for _ in range(3):
        await REAL_SLEEP(0.001)


async def cancel_tasks(*workers):
    tasks = [task for worker in workers for task in worker._debounce_tasks]
    for task in tasks:
        task.cancel()
    await asyncio.gather(*tasks, return_exceptions=True)


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
@pytest.mark.parametrize("arrivals", [[0], [0, 2], [0, 2, 4], [0, 2, 4, 6, 8], [0, 6.9, 13.8]])
async def test_shared_real_lua_sliding_window_after_last_unique_source(isolated_redis, channel, arrivals):
    worker = ChatWorker()
    worker.redis = isolated_redis
    clock = Clock()
    executions = []
    async def execute(raw, deadline=None):
        executions.append((clock.now, [json.loads(item)["message_id"] for item in raw]))
    with patch.object(worker, "_admit_instagram_source", AsyncMock(return_value=True)), \
         patch.object(worker, "_execute_batch", AsyncMock(side_effect=execute)), \
         patch("app.chat_worker.asyncio.sleep", clock.sleep), patch("app.chat_worker.time.time", lambda: clock.now):
        try:
            last = 0
            for index, arrival in enumerate(arrivals):
                await clock.advance(arrival - last)
                await enqueue(worker, event(channel, f"synthetic-{index}"), at=clock.now)
                assert executions == [], "Every unique fragment must reset the complete quiet window"
                last = arrival
            await clock.advance(6.9)
            assert executions == []
            await clock.advance(0.1)
            assert executions == [(1000 + arrivals[-1] + 7, [f"synthetic-{index}" for index in range(len(arrivals))])]
        finally:
            await cancel_tasks(worker)


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
async def test_duplicate_provider_event_does_not_extend_real_timer(isolated_redis, channel):
    worker = ChatWorker()
    worker.redis = isolated_redis
    clock = Clock()
    generated = AsyncMock()
    with patch.object(worker, "_execute_batch", generated), \
         patch.object(worker, "_admit_instagram_source", AsyncMock(return_value=True)), \
         patch("app.chat_worker.asyncio.sleep", clock.sleep):
        try:
            await enqueue(worker, event(channel), at=clock.now)
            timer = f"timer:{SELLER}:{channel}:{CONVERSATION}"
            generation = await isolated_redis.get(timer)
            await clock.advance(4)
            await enqueue(worker, event(channel), at=clock.now)
            assert await isolated_redis.get(timer) == generation
            assert await isolated_redis.llen(f"buffer:{SELLER}:{channel}:{CONVERSATION}") == 1
            await clock.advance(3)
            generated.assert_awaited_once()
        finally:
            await cancel_tasks(worker)


@pytest.mark.asyncio
async def test_message_after_expiration_starts_new_window(isolated_redis):
    worker = ChatWorker()
    worker.redis = isolated_redis
    clock = Clock()
    generated = AsyncMock()
    with patch.object(worker, "_execute_batch", generated), patch("app.chat_worker.asyncio.sleep", clock.sleep):
        try:
            await enqueue(worker, event(source="synthetic-first"), at=clock.now)
            await clock.advance(7)
            await enqueue(worker, event(source="synthetic-next"), sequence=1, at=clock.now)
            await clock.advance(6.9)
            assert generated.await_count == 1
            await clock.advance(0.1)
            assert generated.await_count == 2
        finally:
            await cancel_tasks(worker)


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
async def test_two_workers_share_lane_and_flush_once(isolated_redis, channel):
    first, second = ChatWorker(), ChatWorker()
    first.redis = second.redis = isolated_redis
    clock = Clock()
    generated = AsyncMock()
    with patch.object(first, "_execute_batch", generated), patch.object(second, "_execute_batch", generated), \
         patch.object(first, "_admit_instagram_source", AsyncMock(return_value=True)), \
         patch.object(second, "_admit_instagram_source", AsyncMock(return_value=True)), \
         patch("app.chat_worker.asyncio.sleep", clock.sleep):
        try:
            await enqueue(first, event(channel, source="synthetic-first"), at=clock.now)
            await clock.advance(2)
            await enqueue(second, event(channel, source="synthetic-second"), at=clock.now)
            await clock.advance(6.9)
            generated.assert_not_awaited()
            await clock.advance(0.1)
            generated.assert_awaited_once()
            assert [json.loads(raw)["message_id"] for raw in generated.call_args.args[0]] == ["synthetic-first", "synthetic-second"]
        finally:
            await cancel_tasks(first, second)


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
async def test_concurrent_finalizers_share_real_lock_and_atomic_flush(isolated_redis, channel):
    first, second = ChatWorker(), ChatWorker()
    first.redis = second.redis = isolated_redis
    generated = AsyncMock()
    with patch.object(first, "_spawn_debounce_task"), patch.object(first, "_execute_batch", generated), \
         patch.object(first, "_admit_instagram_source", AsyncMock(return_value=True)), \
         patch.object(second, "_execute_batch", generated):
        await enqueue(first, event(channel))
        generation = await isolated_redis.get(f"timer:{SELLER}:{channel}:{CONVERSATION}")
        await asyncio.gather(first._run_locked_pipeline(SELLER, f"{channel}:{CONVERSATION}", generation),
                             second._run_locked_pipeline(SELLER, f"{channel}:{CONVERSATION}", generation))
    generated.assert_awaited_once()


@pytest.mark.asyncio
@pytest.mark.parametrize("channel", ["WHATSAPP", "INSTAGRAM"])
async def test_restart_guardian_recovers_retained_buffer_after_timer_expiration(isolated_redis, channel):
    original, restarted = ChatWorker(), ChatWorker()
    original.redis = restarted.redis = isolated_redis
    with patch.object(original, "_spawn_debounce_task"), \
         patch.object(original, "_admit_instagram_source", AsyncMock(return_value=True)):
        await enqueue(original, event(channel))
    buffer = f"buffer:{SELLER}:{channel}:{CONVERSATION}"
    timer = f"timer:{SELLER}:{channel}:{CONVERSATION}"
    assert await isolated_redis.ttl(buffer) >= 69
    sleeps = 0
    async def guardian_tick(delay):
        nonlocal sleeps
        sleeps += 1
        if sleeps > 1:
            raise asyncio.CancelledError()
    with patch.object(restarted, "_execute_batch", AsyncMock()) as generated, patch("app.chat_worker.asyncio.sleep", guardian_tick):
        restarted._running = True
        try:
            # A restarted worker must preserve the retained live timer rather
            # than force-flushing a burst that is still accumulating.
            await restarted._guardian_loop()
            generated.assert_not_awaited()
            assert await isolated_redis.llen(buffer) == 1
            await isolated_redis.pexpire(timer, 1)
            await REAL_SLEEP(0.02)
            sleeps = 0
            await restarted._guardian_loop()
        finally:
            restarted._running = False
    generated.assert_awaited_once()
    assert not await isolated_redis.exists(buffer, timer)
    assert not await isolated_redis.sismember(GUARDIAN_SET, buffer)


@pytest.mark.asyncio
@pytest.mark.parametrize("quiet_seconds", [7, 5])
async def test_wallclock_quiet_window_latency_configuration_reproduction(isolated_redis, quiet_seconds):
    worker = ChatWorker()
    worker.redis = isolated_redis
    done = asyncio.get_running_loop().create_future()
    started = time.monotonic()
    async def execute(raw, deadline=None):
        if not done.done():
            done.set_result(time.monotonic() - started)
    with patch.object(worker, "_execute_batch", AsyncMock(side_effect=execute)), patch("app.chat_worker.MESSAGE_DEBOUNCE_SECONDS", quiet_seconds):
        try:
            await enqueue(worker, event())
            elapsed = await asyncio.wait_for(done, timeout=quiet_seconds + 3)
            assert quiet_seconds <= elapsed < quiet_seconds + 1
            evidence_path = os.getenv("DEBOUNCE_LATENCY_EVIDENCE")
            if evidence_path:
                path = Path(evidence_path)
                existing = json.loads(path.read_text()) if path.exists() else []
                existing.append({"kind": "isolated_configuration_reproduction", "quiet_window_seconds": quiet_seconds,
                                 "enqueue_to_finalization_ms": round(elapsed * 1000, 3), "source_count": 1,
                                 "live_model_used": False, "provider_called": False})
                path.write_text(json.dumps(existing, indent=2) + "\n")
        finally:
            await cancel_tasks(worker)


@pytest.mark.asyncio
async def test_seller_conversation_and_channel_lanes_are_isolated(isolated_redis):
    worker = ChatWorker()
    worker.redis = isolated_redis
    clock = Clock()
    generated = AsyncMock()
    events = [event(), event("INSTAGRAM"), event(sellerId="ba4fb482-5acc-4c21-9086-e093666814d1"),
              event(source="synthetic-other-conversation", conversationId="54cfdd4f-5bd9-4e38-9fa5-7346bcebc2df")]
    with patch.object(worker, "_execute_batch", generated), patch.object(worker, "_admit_instagram_source", AsyncMock(return_value=True)), \
         patch("app.chat_worker.asyncio.sleep", clock.sleep):
        try:
            for index, data in enumerate(events):
                await enqueue(worker, data, sequence=index, at=clock.now)
            await clock.advance(7)
            assert generated.await_count == 4
            assert all(len(call.args[0]) == 1 for call in generated.call_args_list)
            completed_lanes = {
                (message["seller_id"], message["channel"], message["conversation_id"])
                for call in generated.call_args_list
                for message in [json.loads(call.args[0][0])]
            }
            assert completed_lanes == {
                (data["sellerId"], data["channel"], data["conversationId"]) for data in events
            }
        finally:
            await cancel_tasks(worker)


@pytest.mark.asyncio
async def test_old_instagram_replay_after_redis_dedup_expiration_does_not_extend_new_window(isolated_redis):
    worker = ChatWorker()
    worker.redis = isolated_redis
    clock = Clock()
    generated = AsyncMock()
    with patch.object(worker, "_admit_instagram_source", AsyncMock(side_effect=[True, False])), \
         patch.object(worker, "_execute_batch", generated), \
         patch("app.chat_worker.asyncio.sleep", clock.sleep):
        try:
            await enqueue(worker, event("INSTAGRAM", "synthetic-new"), at=clock.now)
            timer = f"timer:{SELLER}:INSTAGRAM:{CONVERSATION}"
            generation = await isolated_redis.get(timer)
            await clock.advance(2)
            await enqueue(worker, event("INSTAGRAM", "synthetic-consumed-replay"), at=clock.now)
            assert await isolated_redis.get(timer) == generation
            assert await isolated_redis.llen(f"buffer:{SELLER}:INSTAGRAM:{CONVERSATION}") == 1
            await clock.advance(5)
            generated.assert_awaited_once()
            assert [json.loads(raw)["message_id"] for raw in generated.call_args.args[0]] == ["synthetic-new"]
        finally:
            await cancel_tasks(worker)


@pytest.mark.asyncio
@pytest.mark.parametrize("reason", ["HUMAN_TAKEN", "RESOLVED", "AI_DISABLED"])
async def test_instagram_state_change_during_quiet_window_blocks_model_and_send(isolated_redis, reason):
    worker = ChatWorker()
    worker.redis = isolated_redis
    clock = Clock()
    post = AsyncMock(return_value=response({"result": "SKIPPED", "reason": reason}))
    with patch.object(worker, "_admit_instagram_source", AsyncMock(return_value=True)), \
         patch.object(worker, "_post", post), patch("app.main.chat_with_agent", AsyncMock()) as model, \
         patch("app.chat_worker.asyncio.sleep", clock.sleep):
        try:
            await enqueue(worker, event("INSTAGRAM"), at=clock.now)
            await clock.advance(6.9)
            post.assert_not_awaited()
            await clock.advance(0.1)
            post.assert_awaited_once()
            assert post.call_args.args[0].endswith("/claim")
            model.assert_not_awaited()
            assert not await isolated_redis.exists(f"buffer:{SELLER}:INSTAGRAM:{CONVERSATION}")
        finally:
            await cancel_tasks(worker)


@pytest.mark.asyncio
async def test_instagram_release_admits_new_source_without_replaying_prior_source(isolated_redis):
    worker = ChatWorker()
    worker.redis = isolated_redis
    clock = Clock()
    source = {"id": "synthetic-after-release", "content": "synthetic new catalog question",
              "createdAt": "2026-10-06T00:00:00Z"}
    payload = claim_result([source])
    payload["message"] = source
    post = AsyncMock(side_effect=[response(payload), response({})])
    with patch.object(worker, "_admit_instagram_source", AsyncMock(side_effect=[False, True])), \
         patch.object(worker, "_post", post), patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch("app.main.chat_with_agent", AsyncMock(return_value={"agent_reply": "synthetic reply"})) as model, \
         patch("app.chat_worker.asyncio.sleep", clock.sleep):
        try:
            await enqueue(worker, event("INSTAGRAM", "synthetic-before-takeover"), at=clock.now)
            assert not await isolated_redis.exists(f"buffer:{SELLER}:INSTAGRAM:{CONVERSATION}")
            await clock.advance(2)
            await enqueue(worker, event("INSTAGRAM", source["id"]), at=clock.now)
            await clock.advance(6.9)
            model.assert_not_awaited()
            await clock.advance(0.1)
            model.assert_awaited_once()
            assert model.call_args.args[0].message_id == source["id"]
            assert [fragment.message_id for fragment in model.call_args.args[0].message_fragments] == [source["id"]]
            assert post.await_count == 2
            assert post.call_args.kwargs["json"]["sourceMessageId"] == source["id"]
        finally:
            await cancel_tasks(worker)


@pytest.mark.asyncio
async def test_takeover_epoch_rejects_old_replay_after_release_but_accepts_new_source(isolated_redis):
    worker = ChatWorker()
    worker.redis = isolated_redis
    with patch.object(worker, "_spawn_debounce_task") as spawn:
        await isolated_redis.incr(f"chat:epoch:{SELLER}:WHATSAPP:{CONVERSATION}")
        await enqueue(worker, event(source="synthetic-old", aiEpoch="0"))
        spawn.assert_not_called()
        assert not await isolated_redis.exists(f"buffer:{SELLER}:WHATSAPP:{CONVERSATION}")
        await enqueue(worker, event(source="synthetic-new", aiEpoch="1"), sequence=1)
        spawn.assert_called_once()


@pytest.mark.asyncio
@pytest.mark.parametrize("status", ["AI_HANDLING", "HUMAN_TAKEN", "RESOLVED"])
async def test_takeover_then_release_after_flush_cannot_start_model(isolated_redis, status):
    worker = ChatWorker()
    worker.redis = isolated_redis
    message = BufferedMessage(type="text", content="synthetic question", timestamp=1000, seller_id=SELLER,
                              sender_phone="212600000001", message_id="synthetic-old", conversation_id=CONVERSATION, ai_epoch=0)
    await isolated_redis.incr(f"chat:epoch:{SELLER}:WHATSAPP:{CONVERSATION}")
    with patch.object(worker, "_upsert_conversation", AsyncMock(return_value={"id": CONVERSATION, "status": status})), \
         patch.object(worker, "_log_customer_message_to_gateway", AsyncMock()), \
         patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch("app.main.chat_with_agent", AsyncMock()) as model, patch.object(worker, "_post", AsyncMock()) as send:
        await worker._execute_batch([message.model_dump_json()])
    model.assert_not_awaited()
    send.assert_not_awaited()


@pytest.mark.asyncio
async def test_buffer_failure_retries_stream_without_immediate_generation():
    worker = ChatWorker()
    worker.redis = MagicMock(eval=AsyncMock(side_effect=RuntimeError("synthetic private data")), xack=AsyncMock())
    with patch.object(worker, "_run_locked_pipeline", AsyncMock()) as pipeline:
        with pytest.raises(RuntimeError, match="^BUFFER_UNAVAILABLE$"):
            await worker._process_single_message("1000000-0", event())
    pipeline.assert_not_awaited()
    worker.redis.xack.assert_not_awaited()


def claim_result(sources):
    return {"result": "CLAIMED", "requestId": REQUEST, "sourceMessageId": sources[0]["id"],
            "conversation": {"id": CONVERSATION, "channel": "INSTAGRAM", "integrationId": INTEGRATION,
                             "providerExternalId": PARTICIPANT}, "messages": sources,
            "history": [{"role": "AI", "content": "synthetic prior sent reply"}]}


def response(payload):
    result = MagicMock(status_code=200)
    result.json.return_value = payload
    return result


def ig_message(source, timestamp=1000):
    return BufferedMessage(type="text", content="untrusted synthetic preview", timestamp=timestamp,
                           seller_id=SELLER, sender_phone=f"INSTAGRAM:{CONVERSATION}", message_id=source,
                           channel="INSTAGRAM", conversation_id=CONVERSATION, integration_id=INTEGRATION,
                           external_participant_id=PARTICIPANT, request_id=REQUEST)


@pytest.mark.asyncio
async def test_three_instagram_sources_claim_once_generate_once_send_once_with_authoritative_order():
    worker = ChatWorker()
    sources = [{"id": f"synthetic-{index}", "content": f"authoritative synthetic {index}",
                "createdAt": f"2026-10-05T00:00:0{index}Z"} for index in range(3)]
    post = AsyncMock(side_effect=[response(claim_result(sources)), response({})])
    with patch.object(worker, "_post", post), patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch("app.main.chat_with_agent", AsyncMock(return_value={"agent_reply": "synthetic reply"})) as model:
        await worker._execute_batch([ig_message(f"synthetic-{index}", 1000 + index).model_dump_json() for index in [2, 0, 1]])
    assert post.await_count == 2
    assert post.call_args_list[0].args[0].endswith("/claim-batch")
    assert post.call_args_list[0].kwargs["json"]["sourceMessageIds"] == ["synthetic-0", "synthetic-1", "synthetic-2"]
    model.assert_awaited_once()
    request = model.call_args.args[0]
    assert [fragment.content for fragment in request.message_fragments] == [source["content"] for source in sources]
    assert request.message_id == "synthetic-0"
    assert post.call_args.kwargs["json"]["sourceMessageId"] == "synthetic-0"


@pytest.mark.asyncio
async def test_event_chronology_and_durable_anchor_can_differ_without_reordering_the_prompt():
    worker = ChatWorker()
    sources = [
        {"id": "synthetic-delayed", "content": "Salam", "createdAt": "2026-10-05T00:00:00Z"},
        {"id": "synthetic-canonical", "content": "bghit pantalon", "createdAt": "2026-10-05T00:00:01Z"},
        {"id": "synthetic-color", "content": "noir", "createdAt": "2026-10-05T00:00:02Z"},
        {"id": "synthetic-size", "content": "taille 32", "createdAt": "2026-10-05T00:00:03Z"},
    ]
    payload = claim_result(sources)
    payload["sourceMessageId"] = "synthetic-canonical"
    payload["history"] = [
        {"role": "HUMAN", "content": "synthetic previous sent answer", "createdAt": "2026-10-04T23:59:00Z"},
        {"id": "synthetic-color", "role": "CUSTOMER", "content": "noir"},
    ]
    with patch.object(worker, "_post", AsyncMock(side_effect=[response(payload), response({})])) as post, \
         patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="synthetic seller rules")), \
         patch("app.main.chat_with_agent", AsyncMock(return_value={"agent_reply": "synthetic reply"})) as model:
        await worker._execute_instagram_batch([ig_message(source["id"]) for source in sources], deadline=None)
    model.assert_awaited_once()
    request = model.call_args.args[0]
    assert request.message_id == "synthetic-canonical"
    assert [fragment.content for fragment in request.message_fragments] == ["Salam", "bghit pantalon", "noir", "taille 32"]
    assert [item.content for item in request.history] == ["synthetic previous sent answer"]
    assert request.history[0].createdAt.isoformat().startswith("2026-10-04T23:59:00")
    assert post.call_args.kwargs["json"]["sourceMessageId"] == "synthetic-canonical"


@pytest.mark.asyncio
async def test_single_authoritative_instagram_source_keeps_all_16000_characters():
    worker = ChatWorker()
    tail = " FINAL_SYNTHETIC_FACT_43"
    content = "x" * (16000 - len(tail)) + tail
    assert len(content) == 16000
    payload = claim_result([{"id": "synthetic-single", "content": content, "createdAt": "2026-10-05T00:00:00Z"}])
    payload["message"] = payload["messages"][0]
    with patch.object(worker, "_post", AsyncMock(side_effect=[response(payload), response({})])) as post, \
         patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch("app.main.chat_with_agent", AsyncMock(return_value={"agent_reply": "synthetic reply"})) as model:
        await worker._execute_instagram_batch([ig_message("synthetic-single")], deadline=None)
    model.assert_awaited_once()
    request = model.call_args.args[0]
    assert len(request.message) == 4000
    assert len(request.message_fragments) == 1
    assert request.message_fragments[0].content == content
    assert request.message_fragments[0].content.endswith("FINAL_SYNTHETIC_FACT_43")
    assert post.call_args_list[0].args[0].endswith("/claim")
    assert post.call_args.kwargs["json"]["sourceMessageId"] == "synthetic-single"


@pytest.mark.asyncio
async def test_claim_anchor_outside_authoritative_sources_cannot_reach_the_model():
    worker = ChatWorker()
    sources = [{"id": "synthetic-a", "content": "first", "createdAt": "2026-10-05T00:00:00Z"},
               {"id": "synthetic-b", "content": "second", "createdAt": "2026-10-05T00:00:01Z"}]
    payload = claim_result(sources)
    payload["sourceMessageId"] = "synthetic-unowned"
    with patch.object(worker, "_post", AsyncMock(side_effect=[response(payload), response({})])) as post, \
         patch("app.main.chat_with_agent", AsyncMock()) as model:
        await worker._execute_instagram_batch([ig_message(source["id"]) for source in sources], deadline=None)
    model.assert_not_awaited()
    assert post.call_args.args[0].endswith("/ai-turn/fail")
    assert post.call_args.kwargs["json"]["reason"] == "AI_GENERATION_FAILED"


@pytest.mark.asyncio
async def test_consumed_sources_removed_from_claim_do_not_enter_prompt_or_anchor():
    worker = ChatWorker()
    source = {"id": "synthetic-fresh", "content": "authoritative fresh", "createdAt": "2026-10-05T00:00:01Z"}
    with patch.object(worker, "_post", AsyncMock(side_effect=[response(claim_result([source])), response({})])) as post, \
         patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch("app.main.chat_with_agent", AsyncMock(return_value={"agent_reply": "synthetic reply"})) as model:
        await worker._execute_batch([ig_message("synthetic-consumed").model_dump_json(), ig_message("synthetic-fresh", 1001).model_dump_json()])
    assert model.call_args.args[0].message == "authoritative fresh"
    assert [fragment.content for fragment in model.call_args.args[0].message_fragments] == ["authoritative fresh"]
    assert post.call_args.kwargs["json"]["sourceMessageId"] == "synthetic-fresh"


@pytest.mark.asyncio
async def test_batch_send_timeout_does_not_retry_generate_or_fail_claim():
    worker = ChatWorker()
    sources = [{"id": f"synthetic-{index}", "content": "authoritative synthetic", "createdAt": "2026-10-05T00:00:00Z"} for index in range(2)]
    with patch.object(worker, "_post", AsyncMock(side_effect=[response(claim_result(sources)), TimeoutError()])) as post, \
         patch.object(worker, "_fetch_custom_prompt", AsyncMock(return_value="")), \
         patch("app.main.chat_with_agent", AsyncMock(return_value={"agent_reply": "synthetic reply"})) as model:
        await worker._execute_batch([ig_message(source["id"]).model_dump_json() for source in sources])
    model.assert_awaited_once()
    assert post.await_count == 2
    assert post.call_args.args[0].endswith("/send-reply")


@pytest.mark.asyncio
async def test_overflow_is_bounded_after_quiet_without_dropping_sources():
    worker = ChatWorker()
    with patch.object(worker, "_execute_instagram_batch", AsyncMock()) as batches:
        await worker._execute_batch([ig_message(f"synthetic-{index}", 1000 + index).model_dump_json() for index in range(52)])
    assert [len(call.args[0]) for call in batches.call_args_list] == [50, 2]
    assert len({message.message_id for call in batches.call_args_list for message in call.args[0]}) == 52


@pytest.mark.asyncio
async def test_fragment_engine_preserves_sources_beyond_legacy_4000_character_message():
    first, second = "synthetic first " * 350, "synthetic second " * 350
    fragments = [ChatMessageFragment(message_id="synthetic-first", content=first, timestamp=1),
                 ChatMessageFragment(message_id="synthetic-second", content=second, timestamp=2)]
    request = ChatRequest(seller_id=SELLER, user_id=PARTICIPANT, channel="INSTAGRAM", conversation_id=CONVERSATION,
                          message_id="synthetic-first", message=first, message_fragments=fragments, history=[], request_id=REQUEST)
    answer = NS(candidates=[NS(content=NS(role="model", parts=[NS(function_call=None, text='{"reply_text":"Bonjour"}')]))])
    with patch("app.main.get_seller_catalog_context", AsyncMock(return_value=("synthetic catalog", "category", []))), \
         patch("app.main.get_active_orders_context", AsyncMock(return_value=None)), \
         patch("app.main.call_gemini_with_retry", AsyncMock(return_value=answer)) as model:
        await chat_with_agent(request)
    parts = model.call_args.kwargs["contents"][-1].parts
    assert parts[2].text == first
    assert parts[4].text == second
    assert len(parts[4].text) > 4000
