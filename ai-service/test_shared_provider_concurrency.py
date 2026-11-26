"""Shared provider slots against disposable Redis; no provider or live sends.

Finite workloads prove that both channels can complete under the same cap.
The Redis polling limiter does not promise FIFO or tenant scheduling fairness.
"""
import asyncio
import time
import uuid
from unittest.mock import patch

import pytest

from app import main
from test_instagram_ai import ai_request
from test_shared_debounce import isolated_redis, redis_server  # noqa: F401


SELLERS = (
    "a75fb482-5acc-4c21-9086-e093666814d1",
    "a77c1d75-9c7f-4204-b6e1-c6dbd9f2fe10",
)
CHANNELS = ("WHATSAPP", "INSTAGRAM")
SLOT_KEY = "smarttijara:ai_provider_slots:gemini"


def request(seller, channel):
    return ai_request(seller_id=seller, channel=channel,
                      conversation_id=str(uuid.uuid4()), request_id=str(uuid.uuid4()))


@pytest.mark.asyncio
@pytest.mark.parametrize("cap", [1, 2])
async def test_four_seller_channel_turns_share_real_redis_cap_and_all_complete(isolated_redis, cap):
    active = 0
    maximum = 0
    completed = []
    ready = asyncio.Event()
    identities = [(seller, channel) for seller in SELLERS for channel in CHANNELS]

    async def turn(seller, channel):
        await ready.wait()

        async def generate(deadline):
            nonlocal active, maximum
            for _ in range(3):
                async with main.ai_provider_slot("gemini", deadline):
                    active += 1
                    maximum = max(maximum, active)
                    try:
                        assert active <= cap
                        assert 1 <= await isolated_redis.zcard(SLOT_KEY) <= cap
                        await asyncio.sleep(0.01)
                    finally:
                        active -= 1
                # Model invocations relinquish the provider slot between calls.
                await asyncio.sleep(0)
            completed.append((seller, channel))
            return {"reply": "SYNTHETIC_REPLY"}

        return await main._run_chat_generation(request(seller, channel), generate, time.time() + 3)

    with patch.object(main, "dashboard_redis", isolated_redis), \
         patch.object(main, "AI_PROVIDER_CONCURRENCY", cap), \
         patch.object(main, "AI_PROVIDER_LIMIT_MODE", "redis"), \
         patch.object(main, "AI_PROVIDER_WAIT_POLL_SECONDS", 0.005):
        tasks = [asyncio.create_task(turn(*identity)) for identity in identities]
        ready.set()
        try:
            results = await asyncio.wait_for(asyncio.gather(*tasks), timeout=4)
        finally:
            for task in tasks:
                if not task.done():
                    task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)

    assert maximum == cap and active == 0
    assert sorted(completed) == sorted(identities)
    assert all(result["reply"] == "SYNTHETIC_REPLY" for result in results)
    assert await isolated_redis.zcard(SLOT_KEY) == 0


@pytest.mark.asyncio
async def test_cancelled_instagram_owner_releases_real_slot_before_whatsapp_waiter(isolated_redis):
    held = asyncio.Event()
    never_finishes = asyncio.Event()
    waiter_entered = asyncio.Event()
    order = []

    async def instagram_generate(deadline):
        async with main.ai_provider_slot("gemini", deadline):
            order.append("INSTAGRAM_ACQUIRED")
            held.set()
            await never_finishes.wait()

    async def whatsapp_generate(deadline):
        async with main.ai_provider_slot("gemini", deadline):
            order.append("WHATSAPP_ACQUIRED")
            waiter_entered.set()
            return {"reply": "SYNTHETIC_REPLY"}

    with patch.object(main, "dashboard_redis", isolated_redis), \
         patch.object(main, "AI_PROVIDER_CONCURRENCY", 1), \
         patch.object(main, "AI_PROVIDER_LIMIT_MODE", "redis"), \
         patch.object(main, "AI_PROVIDER_SLOT_TTL_SECONDS", 60), \
         patch.object(main, "AI_PROVIDER_WAIT_POLL_SECONDS", 0.005):
        owner = asyncio.create_task(main._run_chat_generation(
            request(SELLERS[0], "INSTAGRAM"), instagram_generate, time.time() + 3))
        waiter = None
        try:
            await asyncio.wait_for(held.wait(), timeout=1)
            assert await isolated_redis.zcard(SLOT_KEY) == 1
            waiter = asyncio.create_task(main._run_chat_generation(
                request(SELLERS[1], "WHATSAPP"), whatsapp_generate, time.time() + 3))
            await asyncio.sleep(0.02)
            assert not waiter_entered.is_set()
            owner.cancel()
            with pytest.raises(asyncio.CancelledError):
                await owner
            result = await asyncio.wait_for(waiter, timeout=1)
            assert result["reply"] == "SYNTHETIC_REPLY"
        finally:
            for task in (owner, waiter):
                if task is not None and not task.done():
                    task.cancel()
            await asyncio.gather(*(task for task in (owner, waiter) if task is not None),
                                 return_exceptions=True)

    assert order == ["INSTAGRAM_ACQUIRED", "WHATSAPP_ACQUIRED"]
    assert await isolated_redis.zcard(SLOT_KEY) == 0


@pytest.mark.asyncio
async def test_cancelled_redis_waiter_never_reserves_a_slot_or_removes_the_owner(isolated_redis):
    held = asyncio.Event()
    release = asyncio.Event()
    waiter_entered = asyncio.Event()

    async def owner():
        async with main.ai_provider_slot("gemini", time.time() + 3):
            held.set()
            await release.wait()

    async def waiter():
        async with main.ai_provider_slot("gemini", time.time() + 3):
            waiter_entered.set()

    with patch.object(main, "dashboard_redis", isolated_redis), \
         patch.object(main, "AI_PROVIDER_CONCURRENCY", 1), \
         patch.object(main, "AI_PROVIDER_LIMIT_MODE", "redis"), \
         patch.object(main, "AI_PROVIDER_WAIT_POLL_SECONDS", 0.005):
        first = asyncio.create_task(owner())
        second = None
        try:
            await asyncio.wait_for(held.wait(), timeout=1)
            owner_tokens = await isolated_redis.zrange(SLOT_KEY, 0, -1)
            second = asyncio.create_task(waiter())
            await asyncio.sleep(0.02)
            second.cancel()
            with pytest.raises(asyncio.CancelledError):
                await second
            assert not waiter_entered.is_set()
            assert await isolated_redis.zrange(SLOT_KEY, 0, -1) == owner_tokens
            release.set()
            await asyncio.wait_for(first, timeout=1)
            async with main.ai_provider_slot("gemini", time.time() + 1):
                assert await isolated_redis.zcard(SLOT_KEY) == 1
        finally:
            release.set()
            for task in (first, second):
                if task is not None and not task.done():
                    task.cancel()
            await asyncio.gather(*(task for task in (first, second) if task is not None),
                                 return_exceptions=True)

    assert await isolated_redis.zcard(SLOT_KEY) == 0
