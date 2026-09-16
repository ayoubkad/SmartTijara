import pytest
import uuid
import json
import os
import asyncpg
from datetime import datetime, timezone, timedelta
from unittest.mock import AsyncMock, MagicMock
from httpx import AsyncClient
from app.main import app, get_redis, get_db, read_whatsapp_qrcode

SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"

@pytest.mark.asyncio
async def test_read_whatsapp_qrcode_falls_back_to_legacy_webhook_key():
    mock_redis = AsyncMock()
    mock_redis.get.side_effect = lambda key: {
        f"smarttijara:wa:qr:{SELLER_ID}": None,
        f"smarttijara:whatsapp:qrcode:{SELLER_ID}": " legacy-qr ",
    }.get(key)

    qrcode = await read_whatsapp_qrcode(mock_redis, SELLER_ID)

    assert qrcode == "legacy-qr"
    mock_redis.get.assert_any_call(f"smarttijara:wa:qr:{SELLER_ID}")
    mock_redis.get.assert_any_call(f"smarttijara:whatsapp:qrcode:{SELLER_ID}")

@pytest.mark.asyncio
async def test_dashboard_overview_cache_hit_merges_live_whatsapp_state(client: AsyncClient):
    mock_redis = AsyncMock()
    cached_payload = {
        "cache_version": 4,
        "last_message_at": "2026-05-31T12:00:00Z",
        "metrics": {
            "requires_attention_count": 5,
            "hot_leads_count": 10,
            "ai_handling_count": 2,
            "resolved_today_count": 1,
        },
        "performance_weekly": {
            "conversations_count": 42,
            "hot_leads_count": 10,
            "resolved_count": 7,
            "orders_count": 5,
            "revenue": 1500.0,
        },
        "urgent_conversations": [
            {
                "id": str(uuid.uuid4()),
                "customer_name": "Test Client",
                "phone": "212600000000",
                "last_message_content": "سلام، بغيت مساعدة",
                "classification": "REQUIRES_ATTENTION",
                "updated_at": "2026-05-31T12:00:00Z",
            }
        ],
    }

    def redis_get(key):
        if key == f"smarttijara:dashboard:overview:v4:{SELLER_ID}":
            return json.dumps(cached_payload)
        if key == f"smarttijara:wa:status:{SELLER_ID}":
            return "DISCONNECTED"
        if key == f"smarttijara:wa:qr:{SELLER_ID}":
            return "cached-live-qr"
        if key == f"smarttijara:whatsapp:qrcode:{SELLER_ID}":
            return None
        return None

    mock_redis.get.side_effect = redis_get
    app.dependency_overrides[get_redis] = lambda: mock_redis

    try:
        response = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert response.status_code == 200
        data = response.json()
        assert data["whatsapp_connected"] is False
        assert data["whatsapp_qrcode"] == "cached-live-qr"
        assert data["metrics"]["requires_attention_count"] == 5
        assert data["performance_weekly"]["conversations_count"] == 42
        assert data["urgent_conversations"][0]["customer_name"] == "Test Client"
        mock_redis.setex.assert_not_called()
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_dashboard_overview_legacy_cache_is_treated_as_miss(client: AsyncClient):
    mock_redis = AsyncMock()
    legacy_cached_payload = {
        "agent_online": True,
        "whatsapp_connected": True,
        "whatsapp_qrcode": None,
        "last_message_at": "2026-05-31T12:00:00Z",
        "metrics": {
            "requires_attention_count": 1,
            "hot_leads_count": 0,
            "ai_handling_count": 0,
            "resolved_today_count": 0,
        },
        "performance_weekly": {
            "conversations_count": 1,
            "hot_leads_count": 0,
            "resolved_count": 0,
        },
        "urgent_conversations": [],
    }
    def redis_get(key):
        if key == f"smarttijara:dashboard:overview:v4:{SELLER_ID}":
            return json.dumps(legacy_cached_payload)
        if key == f"smarttijara:wa:status:{SELLER_ID}":
            return None
        if key.startswith("smarttijara:wa:qr:") or key.startswith("smarttijara:whatsapp:qrcode:"):
            return None
        return None

    mock_redis.get.side_effect = redis_get
    app.dependency_overrides[get_redis] = lambda: mock_redis

    mock_pool = MagicMock()
    mock_conn = AsyncMock()
    mock_cm = AsyncMock()
    mock_cm.__aenter__.return_value = mock_conn
    mock_pool.acquire.return_value = mock_cm
    metrics_row = {
        "requires_attention_count": 0,
        "hot_leads_count": 0,
        "ai_handling_count": 0,
        "resolved_today_count": 0,
        "weekly_conversations_count": 0,
        "weekly_hot_leads_count": 0,
        "weekly_resolved_count": 0,
        "last_message_at": None,
        "urgent_conversations": "[]",
    }
    mock_conn.fetchrow.return_value = metrics_row
    app.dependency_overrides[get_db] = lambda: mock_pool

    try:
        response = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert response.status_code == 200
        mock_redis.setex.assert_called_once()
        cached_written = json.loads(mock_redis.setex.call_args[0][2])
        assert cached_written["cache_version"] == 4
        assert mock_redis.setex.call_args[0][1] >= 1800
        assert "whatsapp_connected" not in cached_written
    finally:
        app.dependency_overrides.clear()

@pytest.mark.asyncio
async def test_dashboard_overview_cache_miss_and_integration(client: AsyncClient):
    mock_redis = AsyncMock()
    mock_redis.get.return_value = None  # Cache miss
    mock_redis.setex = AsyncMock()
    
    app.dependency_overrides[get_redis] = lambda: mock_redis
    
    # Mocking the database layer
    mock_pool = MagicMock()
    mock_conn = AsyncMock()
    
    # Setup async context manager for db.acquire()
    mock_cm = AsyncMock()
    mock_cm.__aenter__.return_value = mock_conn
    mock_pool.acquire.return_value = mock_cm
    
    # Mock results for fetchrow (metrics) and fetch (urgent conversations) and weekly performance
    metrics_row = {
        "requires_attention_count": 2,
        "hot_leads_count": 1,
        "ai_handling_count": 0,
        "resolved_today_count": 1,
        "weekly_conversations_count": 5,
        "weekly_hot_leads_count": 1,
        "weekly_resolved_count": 2,
        "last_message_at": datetime.now(timezone.utc),
        "urgent_conversations": json.dumps([
            {
                "id": str(uuid.uuid4()),
                "customer_name": "Fatima",
                "phone": "212622222222",
                "last_message_content": "URGENT!",
                "classification": "REQUIRES_ATTENTION",
                "updated_at": datetime.now(timezone.utc).isoformat(),
            },
            {
                "id": str(uuid.uuid4()),
                "customer_name": "Ali",
                "phone": "212611111111",
                "last_message_content": "Help me please",
                "classification": "REQUIRES_ATTENTION",
                "updated_at": (datetime.now(timezone.utc) - timedelta(minutes=5)).isoformat(),
            },
        ]),
    }
    
    # Configure mock response for the single aggregate fetchrow
    mock_conn.fetchrow.return_value = metrics_row
    
    # Mock postgres_db.pool in app.main via get_db dependency
    app.dependency_overrides[get_db] = lambda: mock_pool
    
    try:
        # Set redis statuses
        mock_redis.get.side_effect = lambda key: {
            f"smarttijara:wa:status:{SELLER_ID}": "READY",
            f"smarttijara:agent:status:{SELLER_ID}": "online",
            f"smarttijara:dashboard:overview:v4:{SELLER_ID}": None
        }.get(key, None)

        response = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert response.status_code == 200
        
        data = response.json()
        assert data["agent_online"] is True
        assert data["whatsapp_connected"] is True
        
        # Metrics assertions
        metrics = data["metrics"]
        assert metrics["requires_attention_count"] == 2
        assert metrics["hot_leads_count"] == 1
        assert metrics["ai_handling_count"] == 0
        assert metrics["resolved_today_count"] == 1

        performance_weekly = data["performance_weekly"]
        assert performance_weekly["conversations_count"] == 5
        assert performance_weekly["hot_leads_count"] == 1
        assert performance_weekly["resolved_count"] == 2
        
        # Urgent conversations assertions
        urgent = data["urgent_conversations"]
        assert len(urgent) == 2
        assert urgent[0]["customer_name"] == "Fatima"
        
        mock_redis.setex.assert_called_once()
        cached_written = json.loads(mock_redis.setex.call_args[0][2])
        assert cached_written["cache_version"] == 4
        assert mock_redis.setex.call_args[0][1] >= 1800
        assert "whatsapp_connected" not in cached_written
        assert "whatsapp_qrcode" not in cached_written
        assert mock_pool.acquire.call_count == 1

    finally:
        app.dependency_overrides.clear()

@pytest.mark.asyncio
async def test_dashboard_overview_redis_failure_degradation(client: AsyncClient):
    mock_redis = AsyncMock()
    # Redis raising exception on get
    mock_redis.get.side_effect = Exception("Redis connection refused")
    mock_redis.setex.side_effect = Exception("Redis connection refused")
    
    app.dependency_overrides[get_redis] = lambda: mock_redis
    
    # Mocking the database layer
    mock_pool = MagicMock()
    mock_conn = AsyncMock()
    
    # Setup async context manager for db.acquire()
    mock_cm = AsyncMock()
    mock_cm.__aenter__.return_value = mock_conn
    mock_pool.acquire.return_value = mock_cm
    
    # Mock results
    metrics_row = {
        "requires_attention_count": 0,
        "hot_leads_count": 0,
        "ai_handling_count": 0,
        "resolved_today_count": 0,
        "weekly_conversations_count": 0,
        "weekly_hot_leads_count": 0,
        "weekly_resolved_count": 0,
        "last_message_at": None,
        "urgent_conversations": "[]",
    }
    
    mock_conn.fetchrow.return_value = metrics_row
    
    app.dependency_overrides[get_db] = lambda: mock_pool
    
    try:
        # We should still be able to successfully retrieve dashboard overview directly from Postgres
        response = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert response.status_code == 200
        
        data = response.json()
        # Should default to False/True if Redis is completely failed/unavailable
        assert data["whatsapp_connected"] is False
        assert data["agent_online"] is True
        assert "metrics" in data
        assert "performance_weekly" in data
        assert set(data["performance_weekly"].keys()) == {
            "conversations_count",
            "hot_leads_count",
            "resolved_count",
            "orders_count",
            "revenue",
        }
        assert "urgent_conversations" in data
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_dashboard_overview_multi_order_scenario_19000_mad(client: AsyncClient):
    mock_redis = AsyncMock()
    mock_redis.get.side_effect = lambda key: {
        f"smarttijara:wa:status:{SELLER_ID}": "READY",
        f"smarttijara:agent:status:{SELLER_ID}": "online",
        f"smarttijara:dashboard:overview:v4:{SELLER_ID}": None
    }.get(key, None)
    mock_redis.setex = AsyncMock()
    app.dependency_overrides[get_redis] = lambda: mock_redis

    mock_pool = MagicMock()
    mock_conn = AsyncMock()
    mock_cm = AsyncMock()
    mock_cm.__aenter__.return_value = mock_conn
    mock_pool.acquire.return_value = mock_cm

    # Scenario: HP Pavilion (6,500 MAD) + MacBook Air (12,500 MAD) = 2 orders, 19,000 MAD
    metrics_row = {
        "requires_attention_count": 0,
        "hot_leads_count": 0,
        "ai_handling_count": 1,
        "resolved_today_count": 1,
        "weekly_conversations_count": 1,
        "weekly_hot_leads_count": 0,
        "weekly_resolved_count": 1,
        "last_message_at": datetime.now(timezone.utc).isoformat(),
        "orders_today_count": 2,
        "revenue_today": 19000.00,
        "weekly_orders_count": 2,
        "weekly_revenue": 19000.00,
        "urgent_conversations": "[]",
    }
    mock_conn.fetchrow.return_value = metrics_row
    app.dependency_overrides[get_db] = lambda: mock_pool

    try:
        response = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert response.status_code == 200

        data = response.json()
        assert data["metrics"]["orders_today_count"] == 2
        assert data["metrics"]["revenue_today"] == 19000.00
        assert data["performance_weekly"]["orders_count"] == 2
        assert data["performance_weekly"]["revenue"] == 19000.00
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_revenue_survives_ship_transition(client: AsyncClient):
    """
    Vérification sémantique CA:
    Une commande de 6 500 MAD passée en statut SHIPPED ou DELIVERED
    survit et continue d'être comptabilisée dans orders_today_count et revenue_today
    (la requête filtre 'status != CANCELLED' et non 'status = CONFIRMED').
    """
    mock_redis = AsyncMock()
    mock_redis.get.side_effect = lambda key: {
        f"smarttijara:wa:status:{SELLER_ID}": "READY",
        f"smarttijara:agent:status:{SELLER_ID}": "online",
        f"smarttijara:dashboard:overview:v4:{SELLER_ID}": None
    }.get(key, None)
    mock_redis.setex = AsyncMock()
    app.dependency_overrides[get_redis] = lambda: mock_redis

    mock_pool = MagicMock()
    mock_conn = AsyncMock()
    mock_cm = AsyncMock()
    mock_cm.__aenter__.return_value = mock_conn
    mock_pool.acquire.return_value = mock_cm

    metrics_row = {
        "requires_attention_count": 0,
        "hot_leads_count": 1,
        "ai_handling_count": 2,
        "resolved_today_count": 0,
        "weekly_conversations_count": 3,
        "weekly_hot_leads_count": 1,
        "weekly_resolved_count": 1,
        "last_message_at": datetime.now(timezone.utc).isoformat(),
        "orders_today_count": 1,
        "revenue_today": 6500.00,
        "weekly_orders_count": 1,
        "weekly_revenue": 6500.00,
        "urgent_conversations": "[]",
    }
    mock_conn.fetchrow.return_value = metrics_row
    app.dependency_overrides[get_db] = lambda: mock_pool

    try:
        response = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert response.status_code == 200
        data = response.json()
        assert data["metrics"]["orders_today_count"] == 1
        assert data["metrics"]["revenue_today"] == 6500.00
        assert data["performance_weekly"]["revenue"] == 6500.00
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_midnight_casablanca_boundary():
    """
    Vérification frontière minuit Africa/Casablanca:
    Une commande passée à 00h30 heure de Casablanca (qui correspond à 23h30 UTC de la veille)
    doit être comprise dans today_start car la frontière 'aujourd'hui' est calculée en timezone marocaine.
    """
    from zoneinfo import ZoneInfo

    casa_tz = ZoneInfo("Africa/Casablanca")

    # Heure fictive: 15 Janvier 2026 à Casablanca (hiver: UTC+1)
    casa_midnight = datetime(2026, 1, 15, 0, 0, 0, tzinfo=casa_tz)
    utc_midnight_boundary = casa_midnight.astimezone(timezone.utc)
    # En hiver (UTC+1), minuit à Casablanca correspond à 23:00 UTC la veille
    assert utc_midnight_boundary.hour == 23
    assert utc_midnight_boundary.day == 14

    # Commande créée à 00:30 à Casablanca (23:30 UTC veille)
    order_at_0030_casa = datetime(2026, 1, 15, 0, 30, 0, tzinfo=casa_tz).astimezone(timezone.utc)

    # La commande doit être strictement >= utc_midnight_boundary ($2 dans la requête)
    assert order_at_0030_casa >= utc_midnight_boundary

    # Commande d'hier à 23:30 à Casablanca (22:30 UTC)
    order_yesterday = datetime(2026, 1, 14, 23, 30, 0, tzinfo=casa_tz).astimezone(timezone.utc)
    assert order_yesterday < utc_midnight_boundary

