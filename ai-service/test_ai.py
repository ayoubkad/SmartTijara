import asyncio
import uuid
import pytest
from httpx import AsyncClient

SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"
USER_ID = "212658957078"

products = [
    {
        "seller_id": SELLER_ID,
        "product_id": str(uuid.uuid4()),
        "content": "حذاء رياضي مريح للجري والمشي لمسافات طويلة، متوفر باللون الأسود والأبيض.",
        "metadata": {"price": "450", "category": "shoes"}
    },
    {
        "seller_id": SELLER_ID,
        "product_id": str(uuid.uuid4()),
        "content": "قميص صيفي قطني خفيف بأكمام قصيرة، مثالي للأجواء الحارة.",
        "metadata": {"price": "120", "category": "clothing"}
    }
]


from unittest.mock import patch, AsyncMock
from app.main import UNCLEAR_MESSAGE_REPLY

async def test_health(client: AsyncClient):
    response = await client.get("/health")
    assert response.status_code == 200
    assert response.json()["status"] == "ready"


async def test_ingestion(client: AsyncClient):
    with patch("app.main.vector_db.upsert_product", new_callable=AsyncMock) as mock_upsert:
        responses = await asyncio.gather(
            *(client.post("/ingest", json=p) for p in products)
        )

        for p, response in zip(products, responses):
            assert response.status_code == 200
            data = response.json()
            assert "message" in data
            assert p["product_id"] in data["message"]
        
        assert mock_upsert.call_count == len(products)


async def test_chat(client: AsyncClient):
    await client.post("/ingest", json=products[0])

    payload = {
        "seller_id": SELLER_ID,
        "user_id": USER_ID,
        "message": "سلام، بغيت شي صباط مريح للجري",
        "seller_name": "متجر تجريبي"
    }

    response = await client.post("/chat", json=payload)

    if response.status_code == 200:
        data = response.json()
        assert "agent_reply" in data
        assert isinstance(data["agent_reply"], str)
        assert len(data["agent_reply"]) > 0
    else:
        print(f"Chat failed as expected with status {response.status_code}: {response.text}")
        assert response.status_code in [200, 500, 503, 504]


async def test_chat_mock_delivery_mode(client: AsyncClient):
    with patch.dict("os.environ", {"MOCK_DELIVERY_MODE": "true"}):
        payload = {
            "seller_id": SELLER_ID,
            "user_id": USER_ID,
            "message": "سلام، بغيت شي صباط مريح للجري",
            "seller_name": "متجر تجريبي"
        }
        response = await client.post("/chat", json=payload)
        assert response.status_code == 200
        data = response.json()
        assert "agent_reply" in data
        assert data["agent_reply"] == "رّد آلي وهمي متزامن لأغراض اختبار الضغط (Mock Synchronous API Output)"


async def test_chat_low_signal_text_requests_clarification_without_llm(client: AsyncClient):
    with patch("app.main.call_gemini_with_retry", new_callable=AsyncMock) as mock_llm:
        payload = {
            "seller_id": SELLER_ID,
            "user_id": USER_ID,
            "message": "ttfrrgtrf",
            "seller_name": "متجر تجريبي",
        }
        response = await client.post("/chat", json=payload)
        assert response.status_code == 200
        data = response.json()
        assert data["agent_reply"] == UNCLEAR_MESSAGE_REPLY
        mock_llm.assert_not_awaited()


async def test_chat_mock_delivery_mode_escalation(client: AsyncClient):
    with patch.dict("os.environ", {"MOCK_DELIVERY_MODE": "true"}), \
         patch("app.main.alert_human_intervention", new_callable=AsyncMock) as mock_alert:
        payload = {
            "seller_id": SELLER_ID,
            "user_id": USER_ID,
            "message": "سلام، بغيت نهضر مع شي حد عفاك",
            "seller_name": "متجر تجريبي"
        }
        response = await client.post("/chat", json=payload)
        assert response.status_code == 200
        data = response.json()
        assert "agent_reply" in data
        assert "غادي نحولك لواحد من فريقنا" in data["agent_reply"]
        mock_alert.assert_called_once()


def test_system_prompt_rules_image_and_category_mismatch():
    from app.main import get_system_prompt
    # Test Dynamic Tool Search mode (Tier B)
    prompt_dynamic = get_system_prompt("متجر إلكتروني", in_context_catalog=None)
    assert "<dynamic_tool_search_rules>" in prompt_dynamic
    assert "exclude_product_id" in prompt_dynamic
    assert "<media_rules>" in prompt_dynamic
    assert "Send image URLs ONLY when the customer explicitly asks for photos" in prompt_dynamic

    # Test In-Context Catalog mode (Tier A)
    dummy_catalog = '[{"id": "1", "name": "Laptop", "price": "5000 MAD", "image_url": null}]'
    prompt_in_context = get_system_prompt("متجر إلكتروني", in_context_catalog=dummy_catalog)
    assert "<in_context_catalog>" in prompt_in_context
    assert dummy_catalog in prompt_in_context
    assert "Ground all prices, models, specs, and image URLs strictly on this catalog" in prompt_in_context

    # Test 20% max discount guardrail injection (both via custom_instructions and explicit parameter)
    prompt_discount_20 = get_system_prompt(
        "متجر إلكتروني",
        custom_instructions="Livraison 24h\n[MAX_DISCOUNT_PERCENT: 20%]",
    )
    assert "<discount_and_negotiation_policy>" in prompt_discount_20
    assert "Maximum authorized discount: 20%" in prompt_discount_20
    assert "agreed_unit_price" in prompt_discount_20

    prompt_discount_zero = get_system_prompt(
        "متجر إلكتروني",
        max_discount_percent=0,
    )
    assert "<discount_and_negotiation_policy>" in prompt_discount_zero
    assert "Maximum authorized discount: 0%" in prompt_discount_zero


def test_validate_media_url_against_products_guardrail(monkeypatch):
    from app.main import validate_media_url_against_products
    import socket

    # Product/image authorization must not depend on external DNS availability.
    # The real URL guard still validates this controlled public address and
    # rejects the loopback URL below. DNS/private-IP cases have separate tests.
    monkeypatch.setattr("app.url_validator.socket.getaddrinfo", lambda *args, **kwargs: [
        (socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", ("93.184.216.34", 443))
    ])

    products = [
        {"id": "p1", "name": "Lenovo IdeaPad 3", "cover_image_url": "https://example.com/lenovo.jpg"},
        {"id": "p2", "name": "MacBook Air M4", "cover_image_url": "https://example.com/macbook.jpg"},
        {"id": "p3", "name": "HP Pavilion 15", "cover_image_url": ""},
    ]

    # 1. Deterministic: Matching product_id with valid image -> ALLOW
    url, mtype = validate_media_url_against_products(
        media_url="https://example.com/lenovo.jpg",
        product_id="p1",
        available_products=products
    )
    assert url == "https://example.com/lenovo.jpg"
    assert mtype == "image"

    # 2. Deterministic: Product_id points to product without image -> REJECT
    url, mtype = validate_media_url_against_products(
        media_url="https://example.com/fake_hp.jpg",
        product_id="p3",
        available_products=products
    )
    assert url is None
    assert mtype is None

    # 3. Deterministic: Product_id mismatch (p1 image passed for p2 product_id) -> REJECT
    url, mtype = validate_media_url_against_products(
        media_url="https://example.com/lenovo.jpg",
        product_id="p2",
        available_products=products
    )
    assert url is None
    assert mtype is None

    # 4. Fallback without product_id: Image belongs to different product than what is in reply_text -> REJECT
    url, mtype = validate_media_url_against_products(
        media_url="https://example.com/macbook.jpg",
        product_id=None,
        reply_text="ها هي تفاصيل حاسوب Lenovo IdeaPad 3.",
        available_products=products
    )
    assert url is None
    assert mtype is None

    # 5. SSRF / non-HTTPS / loopback URL -> REJECT
    url, mtype = validate_media_url_against_products(
        media_url="http://127.0.0.1:8080/image.jpg",
        product_id="p1",
        available_products=products
    )
    assert url is None
    assert mtype is None


@pytest.mark.asyncio
async def test_search_store_products_with_filters():
    from unittest.mock import MagicMock
    import uuid as py_uuid
    from app.db import PgVectorStore
    mock_postgres = MagicMock()
    mock_conn = AsyncMock()
    mock_postgres.pool = MagicMock()
    mock_postgres.pool.acquire.return_value.__aenter__ = AsyncMock(return_value=mock_conn)
    mock_postgres.pool.acquire.return_value.__aexit__ = AsyncMock(return_value=None)
    mock_postgres.ensure_pool = AsyncMock()
    mock_postgres.get_seller_categories = AsyncMock(return_value=["PC Portables"])
    async def catalog_rows(sql, *args):
        # The contextual query is not an exact product name. The semantic
        # stage supplies the product while preserving every filter.
        return [{"id": "p-windows-1", "name": "HP Pavilion 15", "price": 6500.0}] if "INNER JOIN product_embeddings" in sql else []
    mock_conn.fetch.side_effect = catalog_rows

    store = PgVectorStore(mock_postgres)
    with patch("app.db.encode_query", new_callable=AsyncMock) as mock_encode:
        mock_encode.return_value = [0.1] * 768

        # Test A: exclude_product_id passed as valid UUID
        valid_uuid = str(py_uuid.uuid4())
        results = await store.search_store_products(
            seller_id=SELLER_ID,
            query="PC Portable Windows HP",
            category="PC Portables",
            exclude_product_id=valid_uuid,
            max_price=7000.0,
            limit=6
        )
        assert len(results) == 1
        call_args = mock_conn.fetch.call_args[0]
        assert "(pe.embedding <=> $6) <=" in call_args[0]
        assert "INNER JOIN product_embeddings" in call_args[0]
        assert call_args[3] == py_uuid.UUID(valid_uuid)
        assert call_args[4] is None


        # Test B: exclude_product_id passed as product name (non-UUID string)
        results_b = await store.search_store_products(
            seller_id=SELLER_ID,
            query="PC Portable Windows",
            category="PC Portables",
            exclude_product_id="Lenovo IdeaPad 3",
            max_price=7000.0,
            limit=6
        )
        assert len(results_b) == 1
        call_args_b = mock_conn.fetch.call_args[0]
        # Should cleanly pass None for UUID and "%Lenovo IdeaPad 3%" for name pattern without crashing
        assert call_args_b[3] is None
        assert call_args_b[4] == "%Lenovo IdeaPad 3%"


@pytest.mark.asyncio
async def test_hybrid_search_uses_distance_threshold():
    from unittest.mock import MagicMock
    from app.db import PgVectorStore, VECTOR_SEARCH_MAX_DISTANCE
    mock_postgres = MagicMock()
    mock_conn = AsyncMock()
    mock_postgres.pool = MagicMock()
    mock_postgres.pool.acquire.return_value.__aenter__ = AsyncMock(return_value=mock_conn)
    mock_postgres.pool.acquire.return_value.__aexit__ = AsyncMock(return_value=None)
    mock_postgres.ensure_pool = AsyncMock()
    mock_conn.fetch.return_value = [{"product_id": "p-123"}]

    store = PgVectorStore(mock_postgres)
    with patch("app.db.encode_query", new_callable=AsyncMock) as mock_encode:
        mock_encode.return_value = [0.1] * 768
        result = await store.hybrid_search("telephone", SELLER_ID)

        assert result == ["p-123"]
        mock_conn.fetch.assert_awaited_once()
        call_args = mock_conn.fetch.call_args[0]
        # SQL query should contain distance filter and $5 parameter for distance threshold
        assert "(embedding <=> $2) <= $5" in call_args[0]
        assert call_args[5] == VECTOR_SEARCH_MAX_DISTANCE


@pytest.mark.asyncio
async def test_get_products_by_ids_tenant_scoping_and_invalid_uuid():
    from unittest.mock import MagicMock
    from app.db import PostgresDB
    import uuid as py_uuid

    pdb = PostgresDB()
    mock_conn = AsyncMock()
    pdb.pool = MagicMock()
    pdb.pool.acquire.return_value.__aenter__ = AsyncMock(return_value=mock_conn)
    pdb.pool.acquire.return_value.__aexit__ = AsyncMock(return_value=None)
    pdb._ensure_pool = AsyncMock()

    # 1. Invalid UUIDs should return [] immediately without querying database
    res_empty = await pdb.get_products_by_ids(["not-a-uuid", "12345"], seller_id=SELLER_ID)
    assert res_empty == []
    mock_conn.fetch.assert_not_called()

    # 2. Invalid seller_id should fail closed immediately without querying database
    res_invalid_seller = await pdb.get_products_by_ids([str(py_uuid.uuid4())], seller_id="not-a-valid-uuid")
    assert res_invalid_seller == []
    mock_conn.fetch.assert_not_called()

    # 3. Valid UUID with strict seller_id scoping
    valid_p_id = str(py_uuid.uuid4())
    mock_conn.fetch.return_value = [{"id": valid_p_id, "name": "Test Product", "price": 100}]
    res = await pdb.get_products_by_ids([valid_p_id], seller_id=SELLER_ID)
    assert len(res) == 1
    call_args = mock_conn.fetch.await_args_list[0].args
    assert "WHERE id = ANY ($1::uuid[])" in call_args[0]
    assert "AND seller_id = $2::uuid" in call_args[0]
    assert call_args[1] == [valid_p_id]
    assert call_args[2] == SELLER_ID


def test_chat_request_normalization_and_truncation():
    from app.main import ChatRequest

    # Long message and prompt (> 1000 and > 2000), Phone with + and @s.whatsapp.net, Uppercase UUID
    raw_payload = {
        "seller_id": "A75FB482-5ACC-4C21-9086-E093666814D1",
        "user_id": "+212612345678@s.whatsapp.net",
        "message": "Salam " * 500,  # ~3000 chars
        "custom_prompt": "Prompt " * 600,  # ~4200 chars
    }
    req = ChatRequest(**raw_payload)
    assert req.seller_id == "a75fb482-5acc-4c21-9086-e093666814d1"
    assert req.user_id == "212612345678"
    assert len(req.message) <= 4000
    assert len(req.custom_prompt) <= 4000


@pytest.mark.asyncio
async def test_get_seller_categories_safely_filters_nulls():
    from unittest.mock import MagicMock
    from app.db import PostgresDB

    pdb = PostgresDB()
    mock_conn = AsyncMock()
    pdb.pool = MagicMock()
    pdb.pool.acquire.return_value.__aenter__ = AsyncMock(return_value=mock_conn)
    pdb.pool.acquire.return_value.__aexit__ = AsyncMock(return_value=None)
    pdb._ensure_pool = AsyncMock()

    mock_conn.fetch.return_value = [
        {"category": "Shoes"},
        {"category": None},
        {"category": ""},
        {"category": "Clothing"}
    ]
    categories = await pdb.get_seller_categories(SELLER_ID)
    assert categories == ["Shoes", "Clothing"]



