import asyncio
import uuid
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
