import pytest
import uuid
import json
import os
import asyncpg
from datetime import datetime, timezone, timedelta
from unittest.mock import AsyncMock, MagicMock
from httpx import AsyncClient
from app.main import (
    app, get_redis, get_db, read_whatsapp_qrcode,
    build_dashboard_metrics_cache_payload, decode_dashboard_urgent_conversations,
    load_dashboard_metrics_cache, DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX,
)

SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"


@pytest.mark.asyncio
@pytest.mark.parametrize("cache_hit", [False, True])
async def test_dashboard_urgent_instagram_keeps_null_phone_and_separate_provider_identity(client: AsyncClient, cache_hit):
    provider_id = "123456789012345678901234567890"
    actual_whatsapp_phone = "212612345678"
    urgent_rows = [
        {"id": str(uuid.uuid4()), "customer_name": None, "phone": None,
         "channel": "INSTAGRAM", "provider_external_id": provider_id,
         "last_message_content": None, "classification": "REQUIRES_ATTENTION",
         "updated_at": "2026-10-04T00:00:00Z"},
        {"id": str(uuid.uuid4()), "customer_name": "Synthetic WhatsApp client", "phone": actual_whatsapp_phone,
         "channel": "WHATSAPP", "provider_external_id": None,
         "last_message_content": None, "classification": "REQUIRES_ATTENTION",
         "updated_at": "2026-10-03T23:00:00Z"},
    ]
    aggregate = {"requires_attention_count": 2, "customers_count": 2,
                 "urgent_conversations": json.dumps(urgent_rows)}
    cached_payload = build_dashboard_metrics_cache_payload(aggregate).model_dump_json()
    cache_key = f"{DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX}{SELLER_ID}"
    mock_redis = AsyncMock()
    mock_redis.get.side_effect = lambda key: cached_payload if cache_hit and key == cache_key else None
    mock_pool = MagicMock()
    mock_conn = AsyncMock()
    mock_cm = AsyncMock()
    mock_cm.__aenter__.return_value = mock_conn
    mock_pool.acquire.return_value = mock_cm
    mock_conn.fetchrow.return_value = aggregate
    mock_conn.fetch.return_value = []
    app.dependency_overrides[get_redis] = lambda: mock_redis
    app.dependency_overrides[get_db] = lambda: mock_pool
    try:
        result = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert result.status_code == 200
        rows = result.json()["urgent_conversations"]
        assert rows[0]["channel"] == "INSTAGRAM"
        assert rows[0]["phone"] is None
        assert rows[0]["provider_external_id"] == provider_id
        assert rows[1]["channel"] == "WHATSAPP"
        assert rows[1]["phone"] == actual_whatsapp_phone
        assert rows[1]["provider_external_id"] is None
        assert all(row["phone"] != provider_id for row in rows)
        if cache_hit:
            mock_conn.fetchrow.assert_not_awaited()
            mock_redis.setex.assert_not_awaited()
        else:
            mock_conn.fetchrow.assert_awaited_once()
            stored = json.loads(mock_redis.setex.call_args.args[2])
            assert stored["urgent_conversations"][0]["phone"] is None
            assert stored["urgent_conversations"][0]["provider_external_id"] == provider_id
    finally:
        app.dependency_overrides.clear()


def test_urgent_instagram_missing_phone_remains_absent_without_identity_fallback():
    row = {"id": str(uuid.uuid4()), "customer_name": None,
           "channel": "INSTAGRAM", "provider_external_id": "123456789012345678901234567890",
           "classification": "REQUIRES_ATTENTION", "updated_at": "2026-10-04T00:00:00Z"}
    urgent = decode_dashboard_urgent_conversations([row])[0].model_dump(mode="json")
    assert urgent["phone"] is None
    assert urgent["channel"] == "INSTAGRAM"
    assert urgent["provider_external_id"] == row["provider_external_id"]


def test_phone_only_dashboard_cache_is_refreshed_for_channel_identity():
    old_payload = build_dashboard_metrics_cache_payload({}).model_dump(mode="json")
    old_payload["cache_version"] = 5
    assert load_dashboard_metrics_cache(json.dumps(old_payload), SELLER_ID) is None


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
        "cache_version": 6,
        "last_message_at": "2026-05-31T12:00:00Z",
        "metrics": {
            "requires_attention_count": 5,
            "hot_leads_count": 10,
            "ai_handling_count": 2,
            "resolved_today_count": 1,
            "converted_customers_count": 8,
            "whatsapp_conversations_count": 42,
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
        if key == f"smarttijara:dashboard:overview:v6:{SELLER_ID}":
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
        assert data["metrics"]["converted_customers_count"] == 8
        assert data["metrics"]["whatsapp_conversations_count"] == 42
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
        if key == f"smarttijara:dashboard:overview:v6:{SELLER_ID}":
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
        assert cached_written["cache_version"] == 6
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
            f"smarttijara:dashboard:overview:v6:{SELLER_ID}": None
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
        assert cached_written["cache_version"] == 6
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
        f"smarttijara:dashboard:overview:v6:{SELLER_ID}": None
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
        f"smarttijara:dashboard:overview:v6:{SELLER_ID}": None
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


@pytest.mark.asyncio
async def test_dashboard_overview_zero_orders_average_order_value_is_null(client: AsyncClient):
    """Contrat v5 : average_order_value DOIT être null si confirmed_orders_count == 0."""
    mock_redis = AsyncMock()
    mock_redis.get.return_value = None
    mock_redis.setex = AsyncMock()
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
        "converted_customers_count": 0,
        "whatsapp_conversations_count": 4,
        "weekly_conversations_count": 5,
        "weekly_hot_leads_count": 0,
        "weekly_resolved_count": 0,
        "last_message_at": None,
        "confirmed_orders_count": 0,
        "confirmed_revenue": 0.0,
        "orders_today_count": 0,
        "revenue_today": 0.0,
        "weekly_orders_count": 0,
        "weekly_revenue": 0.0,
        "customers_count": 4,
        "urgent_conversations": "[]",
    }
    mock_conn.fetchrow.return_value = metrics_row
    mock_conn.fetch.return_value = []
    app.dependency_overrides[get_db] = lambda: mock_pool

    try:
        response = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert response.status_code == 200
        data = response.json()
        assert data["metrics"]["confirmed_orders_count"] == 0
        assert data["metrics"]["confirmed_revenue"] == 0.0
        assert data["metrics"]["average_order_value"] is None
        assert data["metrics"]["converted_customers_count"] == 0
        assert data["metrics"]["whatsapp_conversations_count"] == 4
        assert data["customers_count"] == 4
        assert len(data["orders_daily"]) == 7
        assert all(p["orders"] == 0 for p in data["orders_daily"])
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_dashboard_overview_v5_contract_with_orders(client: AsyncClient):
    """Contrat v5 : avec 2 commandes (54 500 MAD), average_order_value = 27 250.0 MAD et orders_daily zero-fill."""
    mock_redis = AsyncMock()
    mock_redis.get.return_value = None
    mock_redis.setex = AsyncMock()
    app.dependency_overrides[get_redis] = lambda: mock_redis

    mock_pool = MagicMock()
    mock_conn = AsyncMock()
    mock_cm = AsyncMock()
    mock_cm.__aenter__.return_value = mock_conn
    mock_pool.acquire.return_value = mock_cm

    metrics_row = {
        "requires_attention_count": 1,
        "hot_leads_count": 2,
        "ai_handling_count": 3,
        "resolved_today_count": 1,
        "converted_customers_count": 2,
        "whatsapp_conversations_count": 8,
        "weekly_conversations_count": 10,
        "weekly_hot_leads_count": 2,
        "weekly_resolved_count": 4,
        "last_message_at": datetime.now(timezone.utc).isoformat(),
        "confirmed_orders_count": 2,
        "confirmed_revenue": 54500.00,
        "orders_today_count": 1,
        "revenue_today": 27250.00,
        "weekly_orders_count": 2,
        "weekly_revenue": 54500.00,
        "customers_count": 8,
        "urgent_conversations": "[]",
    }
    mock_conn.fetchrow.return_value = metrics_row
    mock_conn.fetch.return_value = [
        {"order_date": datetime.now(timezone.utc).strftime("%Y-%m-%d"), "orders_count": 1, "daily_revenue": 27250.00}
    ]
    app.dependency_overrides[get_db] = lambda: mock_pool

    try:
        response = await client.get(f"/api/v1/dashboard/overview?merchant_id={SELLER_ID}")
        assert response.status_code == 200
        data = response.json()
        assert data["metrics"]["confirmed_orders_count"] == 2
        assert data["metrics"]["confirmed_revenue"] == 54500.00
        assert data["metrics"]["average_order_value"] == 27250.00
        assert data["metrics"]["converted_customers_count"] == 2
        assert data["metrics"]["whatsapp_conversations_count"] == 8
        assert data["customers_count"] == 8
        assert len(data["orders_daily"]) == 7
    finally:
        app.dependency_overrides.clear()


@pytest.mark.asyncio
async def test_orders_daily_casablanca_midnight_boundary():
    """Vérifie que la frontière de minuit en heure de Casablanca (Africa/Casablanca) détermine la date du jour."""
    from zoneinfo import ZoneInfo
    from app.main import build_dashboard_metrics_cache_payload

    casa_tz = ZoneInfo("Africa/Casablanca")
    # Simulation: 15 juin 2026 à 23:30 UTC = 16 juin 2026 à 00:30 à Casablanca (UTC+1)
    utc_dt = datetime(2026, 6, 15, 23, 30, 0, tzinfo=timezone.utc)
    casa_dt = utc_dt.astimezone(casa_tz)
    today_start_casa = casa_dt.replace(hour=0, minute=0, second=0, microsecond=0)

    daily_rows = [
        {"order_date": "2026-06-16", "orders_count": 3, "daily_revenue": 4500.0},
        {"order_date": "2026-06-10", "orders_count": 1, "daily_revenue": 1200.0},
    ]

    payload = build_dashboard_metrics_cache_payload(
        row={"confirmed_orders_count": 4, "confirmed_revenue": 5700.0},
        daily_rows=daily_rows,
        today_start_casa=today_start_casa,
    )

    days = [p.day for p in payload.orders_daily]
    # Le dernier jour doit être le 16 juin (Casablanca), pas le 15 juin (UTC)
    assert days[-1] == "2026-06-16"
    assert days[0] == "2026-06-10"
    assert len(days) == 7
    assert payload.orders_daily[-1].orders == 3
    assert payload.orders_daily[-1].revenue == 4500.0
    assert payload.orders_daily[0].orders == 1
    # Les jours intermédiaires (11, 12, 13, 14, 15) doivent être zero-filled
    for p in payload.orders_daily[1:-1]:
        assert p.orders == 0
        assert p.revenue == 0.0


def test_dashboard_conversion_counts_buyers_instead_of_orders():
    """Neuf commandes du même groupe d'acheteurs ne doivent pas produire un taux supérieur à 100 %."""
    from app.main import build_dashboard_metrics_cache_payload

    payload = build_dashboard_metrics_cache_payload(
        row={
            "confirmed_orders_count": 9,
            "confirmed_revenue": 9000.0,
            "converted_customers_count": 2,
            "whatsapp_conversations_count": 8,
        },
    )

    assert payload.metrics.confirmed_orders_count == 9
    assert payload.metrics.converted_customers_count == 2
    assert payload.metrics.whatsapp_conversations_count == 8
    assert (
        payload.metrics.converted_customers_count
        / payload.metrics.whatsapp_conversations_count
        * 100
    ) == 25.0


def test_dashboard_aov_calculation_and_null_when_zero():
    """AOV doit être null si 0 commande, et total_revenue / order_count sinon."""
    from app.main import build_dashboard_metrics_cache_payload

    # 0 commandes
    p0 = build_dashboard_metrics_cache_payload(
        row={"confirmed_orders_count": 0, "confirmed_revenue": 0.0}
    )
    assert p0.metrics.average_order_value is None

    # 3 commandes pour 3 000 MAD
    p3 = build_dashboard_metrics_cache_payload(
        row={"confirmed_orders_count": 3, "confirmed_revenue": 3000.0}
    )
    assert p3.metrics.average_order_value == 1000.0


def test_dashboard_trend_percentage_equal_adjacent_windows():
    """Vérifie le calcul de tendance sur fenêtres de 7 jours adjacentes."""
    from app.main import build_dashboard_metrics_cache_payload

    # Augmentation: 10 -> 15 (+50%)
    p_up = build_dashboard_metrics_cache_payload(
        row={"weekly_orders_count": 15, "prev_weekly_orders_count": 10}
    )
    assert p_up.metrics.trend_percentage == 50.0

    # Baisse: 10 -> 5 (-50%)
    p_down = build_dashboard_metrics_cache_payload(
        row={"weekly_orders_count": 5, "prev_weekly_orders_count": 10}
    )
    assert p_down.metrics.trend_percentage == -50.0

    # Base zéro: 0 -> 5 (doit être None, jamais d'infini ni de pourcentage fabriqué)
    p_zero_base = build_dashboard_metrics_cache_payload(
        row={"weekly_orders_count": 5, "prev_weekly_orders_count": 0}
    )
    assert p_zero_base.metrics.trend_percentage is None

    # Baisse totale: 10 -> 0 (-100%)
    p_total_drop = build_dashboard_metrics_cache_payload(
        row={"weekly_orders_count": 0, "prev_weekly_orders_count": 10}
    )
    assert p_total_drop.metrics.trend_percentage == -100.0


def test_dashboard_zero_whatsapp_conversations_denominator():
    """Si whatsapp_conversations_count == 0, pas d'erreur et converted_customers_count == 0."""
    from app.main import build_dashboard_metrics_cache_payload

    p = build_dashboard_metrics_cache_payload(
        row={"whatsapp_conversations_count": 0, "converted_customers_count": 0}
    )
    assert p.metrics.whatsapp_conversations_count == 0
    assert p.metrics.converted_customers_count == 0


@pytest.mark.asyncio
async def test_dashboard_postgres_query_scenarios(client: AsyncClient):
    """
    Validation complète de la requête SQL DASHBOARD_OVERVIEW_POSTGRES_QUERY:
    1. Même conversation + 2 numéros de livraison différents => 1 acheteur converti (conv1)
    2. 2 conversations distinctes + même numéro de livraison => 2 acheteurs convertis (conv1, conv2)
    3. Commande CANCELLED exclue du CA et des commandes confirmées
    4. Commandes CONFIRMED, SHIPPED, DELIVERED conservées dans le CA
    5. Commande legacy (conversation_id IS NULL) incluse dans les totaux mais exclue des acheteurs
    6. Isolation multi-tenant: Seller A ne voit aucune donnée de Seller B
    7. Conversation sans message exclue du dénominateur whatsapp_conversations_count
    """
    from app.main import DASHBOARD_OVERVIEW_POSTGRES_QUERY
    # This scenario writes synthetic rows and must never resolve a development
    # database through .env or an implicit application default.
    if os.getenv("SMARTTIJARA_ISOLATED_POSTGRES_TESTS") != "true":
        pytest.skip("explicit disposable PostgreSQL fixture is required")

    user = os.environ['POSTGRES_USER']
    password = os.environ['POSTGRES_PASSWORD']
    db = os.environ['POSTGRES_DB']
    host = os.environ['POSTGRES_HOST']
    port = os.environ['POSTGRES_PORT']
    dsn = f'postgres://{user}:{password}@{host}:{port}/{db}'

    try:
        conn = await asyncpg.connect(dsn)
    except Exception:
        pytest.fail("explicit disposable PostgreSQL fixture is unavailable")

    tr = conn.transaction()
    await tr.start()
    try:
        seller_a = uuid.uuid4()
        seller_b = uuid.uuid4()
        now = datetime.now(timezone.utc)

        # 1. Insert sellers
        await conn.execute("""
            INSERT INTO sellers (id, name, email, password, created_at, updated_at)
            VALUES ($1, 'Seller A', $2, 'pass', $3, $3)
        """, seller_a, f"{seller_a}@test.com", now)
        await conn.execute("""
            INSERT INTO sellers (id, name, email, password, created_at, updated_at)
            VALUES ($1, 'Seller B', $2, 'pass', $3, $3)
        """, seller_b, f"{seller_b}@test.com", now)

        # 2. Insert conversations for Seller A:
        # conv1: active with message
        # conv2: active with message
        # conv3: active without message (ineligible)
        conv1 = uuid.uuid4()
        conv2 = uuid.uuid4()
        conv3 = uuid.uuid4()
        await conn.execute("""
            INSERT INTO conversations (id, seller_id, customer_name, customer_phone, last_message, last_message_id, status, created_at, updated_at)
            VALUES ($1, $2, 'Buyer 1', '212611111111', 'Hello', 'msg-1', 'AI_HANDLING', $3, $3)
        """, conv1, seller_a, now)
        await conn.execute("""
            INSERT INTO conversations (id, seller_id, customer_name, customer_phone, last_message, last_message_id, status, created_at, updated_at)
            VALUES ($1, $2, 'Buyer 2', '212622222222', 'Price?', 'msg-2', 'HOT_LEAD', $3, $3)
        """, conv2, seller_a, now)
        await conn.execute("""
            INSERT INTO conversations (id, seller_id, customer_name, customer_phone, last_message, last_message_id, status, created_at, updated_at)
            VALUES ($1, $2, 'Buyer 3', '212633333333', NULL, NULL, 'AI_HANDLING', $3, $3)
        """, conv3, seller_a, now)

        # 3. Insert orders for Seller A:
        # Order 1 on conv1 with delivery_phone 212699999991, 500 MAD, CONFIRMED
        # Order 2 on conv1 with delivery_phone 212699999992, 700 MAD, DELIVERED (different phone, same conv!)
        # Order 3 on conv2 with delivery_phone 212699999991, 800 MAD, SHIPPED (same delivery phone as order 1, different conv!)
        # Order 4 on conv2 with 1000 MAD, CANCELLED
        # Order 5 legacy order: conversation_id IS NULL, 200 MAD, CONFIRMED
        ord1 = uuid.uuid4()
        ord2 = uuid.uuid4()
        ord3 = uuid.uuid4()
        ord4 = uuid.uuid4()
        ord5 = uuid.uuid4()
        await conn.execute("""
            INSERT INTO orders (id, seller_id, conversation_id, idempotency_key, delivery_name, delivery_phone, shipping_city, shipping_address, subtotal_amount, discount_amount, total_amount, status, created_at, updated_at)
            VALUES ($1, $2, $3, 'k1', 'Name 1', '212699999991', 'Casablanca', 'Boulevard Anfa', 500.00, 0.00, 500.00, 'CONFIRMED', $4, $4)
        """, ord1, seller_a, conv1, now)
        await conn.execute("""
            INSERT INTO orders (id, seller_id, conversation_id, idempotency_key, delivery_name, delivery_phone, shipping_city, shipping_address, subtotal_amount, discount_amount, total_amount, status, created_at, updated_at)
            VALUES ($1, $2, $3, 'k2', 'Name 2', '212699999992', 'Casablanca', 'Boulevard Anfa', 700.00, 0.00, 700.00, 'DELIVERED', $4, $4)
        """, ord2, seller_a, conv1, now)
        await conn.execute("""
            INSERT INTO orders (id, seller_id, conversation_id, idempotency_key, delivery_name, delivery_phone, shipping_city, shipping_address, subtotal_amount, discount_amount, total_amount, status, created_at, updated_at)
            VALUES ($1, $2, $3, 'k3', 'Name 3', '212699999991', 'Casablanca', 'Boulevard Anfa', 800.00, 0.00, 800.00, 'SHIPPED', $4, $4)
        """, ord3, seller_a, conv2, now)
        await conn.execute("""
            INSERT INTO orders (id, seller_id, conversation_id, idempotency_key, delivery_name, delivery_phone, shipping_city, shipping_address, subtotal_amount, discount_amount, total_amount, status, created_at, updated_at)
            VALUES ($1, $2, $3, 'k4', 'Name 4', '212699999994', 'Casablanca', 'Boulevard Anfa', 1000.00, 0.00, 1000.00, 'CANCELLED', $4, $4)
        """, ord4, seller_a, conv2, now)
        await conn.execute("""
            INSERT INTO orders (id, seller_id, conversation_id, idempotency_key, delivery_name, delivery_phone, shipping_city, shipping_address, subtotal_amount, discount_amount, total_amount, status, created_at, updated_at)
            VALUES ($1, $2, $3::uuid, 'k5', 'Legacy', '212699999995', 'Casablanca', 'Boulevard Anfa', 200.00, 0.00, 200.00, 'CONFIRMED', $4, $4)
        """, ord5, seller_a, None, now)

        # 4. Insert conversation & order for Seller B (isolation check)
        conv_b = uuid.uuid4()
        ord_b = uuid.uuid4()
        await conn.execute("""
            INSERT INTO conversations (id, seller_id, customer_name, customer_phone, last_message, last_message_id, status, created_at, updated_at)
            VALUES ($1, $2, 'Buyer B', '212655555555', 'Msg B', 'msg-b', 'HOT_LEAD', $3, $3)
        """, conv_b, seller_b, now)
        await conn.execute("""
            INSERT INTO orders (id, seller_id, conversation_id, idempotency_key, delivery_name, delivery_phone, shipping_city, shipping_address, subtotal_amount, discount_amount, total_amount, status, created_at, updated_at)
            VALUES ($1, $2, $3, 'kb', 'Name B', '212655555555', 'Rabat', 'Avenue Mohammed V', 9999.00, 0.00, 9999.00, 'CONFIRMED', $4, $4)
        """, ord_b, seller_b, conv_b, now)

        today_start = now - timedelta(hours=2)
        current_start = now - timedelta(days=7)
        current_end = now
        prev_start = now - timedelta(days=14)

        row_a = await conn.fetchrow(
            DASHBOARD_OVERVIEW_POSTGRES_QUERY,
            seller_a,
            today_start,
            current_start,
            current_end,
            prev_start,
        )

        row_b = await conn.fetchrow(
            DASHBOARD_OVERVIEW_POSTGRES_QUERY,
            seller_b,
            today_start,
            current_start,
            current_end,
            prev_start,
        )

        # Seller A Assertions:
        # Scenario 7: Ineligible conversation without messages excluded from whatsapp_conversations_count
        assert row_a["customers_count"] == 3
        assert row_a["whatsapp_conversations_count"] == 2

        # Scenario 1 & 2: Converted customers identity is conversation-based, NOT delivery_phone-based
        # conv1 has 2 orders with 2 different delivery phones -> counts as 1
        # conv2 has 1 valid order sharing phone with conv1 -> counts as 1
        # conv3 has 0 orders
        # Total converted customers = 2
        assert row_a["converted_customers_count"] == 2

        # Scenario 3, 4, 5: Order statuses and revenue
        # Valid orders: 500 (CONFIRMED) + 700 (DELIVERED) + 800 (SHIPPED) + 200 (Legacy CONFIRMED) = 2200.00
        # CANCELLED (1000.00) is excluded
        assert row_a["confirmed_orders_count"] == 4
        assert float(row_a["confirmed_revenue"]) == 2200.00
        assert row_a["orders_today_count"] == 4
        assert float(row_a["revenue_today"]) == 2200.00
        assert row_a["weekly_orders_count"] == 4
        assert float(row_a["weekly_revenue"]) == 2200.00
        assert row_a["prev_weekly_orders_count"] == 0
        assert float(row_a["prev_weekly_revenue"]) == 0.00

        # Scenario 6: Multi-tenant seller isolation
        # Seller B only sees Seller B's conversation and order
        assert row_b["customers_count"] == 1
        assert row_b["whatsapp_conversations_count"] == 1
        assert row_b["converted_customers_count"] == 1
        assert row_b["confirmed_orders_count"] == 1
        assert float(row_b["confirmed_revenue"]) == 9999.00

        # Real migrated PostgreSQL rows exercise the urgent aggregate, decoder,
        # response validation and HTTP serialization together. Provider identity
        # remains separate from both customer and checkout phone fields.
        integration = uuid.uuid4()
        ig_conversation = uuid.uuid4()
        wa_conversation = uuid.uuid4()
        provider_id = "123456789012345678901234567890"
        wa_phone = "212666666666"
        await conn.execute("""
            INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status)
            VALUES ($1,$2,'INSTAGRAM',$3,'CONNECTED')
        """, integration, seller_a, str(integration))
        await conn.execute("""
            INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,
                customer_phone,status,last_message_id,created_at,updated_at)
            VALUES ($1,$2,'INSTAGRAM',$3,$4,NULL,'REQUIRES_ATTENTION','synthetic-ig-mid',$5,$5)
        """, ig_conversation, seller_a, integration, provider_id, now)
        await conn.execute("""
            INSERT INTO conversations(id,seller_id,customer_phone,status,last_message_id,created_at,updated_at)
            VALUES ($1,$2,$3,'REQUIRES_ATTENTION','synthetic-wa-mid',$4,$4)
        """, wa_conversation, seller_a, wa_phone, now)
        pool = MagicMock()
        acquired = AsyncMock()
        acquired.__aenter__.return_value = conn
        pool.acquire.return_value = acquired
        app.dependency_overrides[get_db] = lambda: pool
        app.dependency_overrides[get_redis] = lambda: None
        result = await client.get(f"/api/v1/dashboard/overview?merchant_id={seller_a}")
        assert result.status_code == 200
        urgent_by_id = {item["id"]: item for item in result.json()["urgent_conversations"]}
        instagram = urgent_by_id[str(ig_conversation)]
        whatsapp = urgent_by_id[str(wa_conversation)]
        assert instagram["channel"] == "INSTAGRAM"
        assert instagram["phone"] is None
        assert instagram["provider_external_id"] == provider_id
        assert whatsapp["channel"] == "WHATSAPP"
        assert whatsapp["phone"] == wa_phone
        assert whatsapp["provider_external_id"] is None
        assert all(item["phone"] != provider_id for item in urgent_by_id.values())
    finally:
        app.dependency_overrides.clear()
        await tr.rollback()
        await conn.close()
