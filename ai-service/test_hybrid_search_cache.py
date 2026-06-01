import json
import pytest
from unittest.mock import AsyncMock, patch

from app.main import (
    HYBRID_SEARCH_CACHE_TTL_SEC,
    cached_hybrid_search,
    hybrid_search_cache_key,
)

SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"


def test_hybrid_search_cache_key_normalizes_query():
    key_a = hybrid_search_cache_key(SELLER_ID, "  مول محال  ")
    key_b = hybrid_search_cache_key(SELLER_ID, "مول محال")
    assert key_a == key_b
    assert key_a.startswith(f"smarttijara:search:cache:{SELLER_ID}:")


@pytest.mark.asyncio
async def test_cached_hybrid_search_cache_hit_skips_vector_db():
    cache_key = hybrid_search_cache_key(SELLER_ID, "pc gaming")
    cached_ids = ["prod-1", "prod-2"]

    with patch("app.main.redis_store") as mock_redis, patch("app.main.vector_db") as mock_vector:
        mock_redis.get_value = AsyncMock(return_value=json.dumps(cached_ids))
        mock_redis.set_value = AsyncMock()

        result = await cached_hybrid_search("pc gaming", seller_id=SELLER_ID)

    assert result == cached_ids
    mock_vector.hybrid_search.assert_not_called()
    mock_redis.set_value.assert_not_called()


@pytest.mark.asyncio
async def test_cached_hybrid_search_miss_writes_cache():
    cache_key = hybrid_search_cache_key(SELLER_ID, "laptop")
    live_ids = ["prod-99"]

    with patch("app.main.redis_store") as mock_redis, patch("app.main.vector_db") as mock_vector:
        mock_redis.get_value = AsyncMock(return_value=None)
        mock_redis.set_value = AsyncMock()
        mock_vector.hybrid_search = AsyncMock(return_value=live_ids)

        result = await cached_hybrid_search("laptop", seller_id=SELLER_ID)

    assert result == live_ids
    mock_vector.hybrid_search.assert_awaited_once()
    mock_redis.set_value.assert_awaited_once_with(
        cache_key,
        json.dumps(live_ids),
        expire=HYBRID_SEARCH_CACHE_TTL_SEC,
    )


@pytest.mark.asyncio
async def test_cached_hybrid_search_redis_read_failure_degrades_to_live():
    live_ids = ["prod-live"]

    with patch("app.main.redis_store") as mock_redis, patch("app.main.vector_db") as mock_vector:
        mock_redis.get_value = AsyncMock(side_effect=ConnectionError("redis down"))
        mock_redis.set_value = AsyncMock()
        mock_vector.hybrid_search = AsyncMock(return_value=live_ids)

        result = await cached_hybrid_search("phone", seller_id=SELLER_ID)

    assert result == live_ids
    mock_vector.hybrid_search.assert_awaited_once()
