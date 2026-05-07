import requests
import json

# Point directly to AI service for internal testing
BASE_URL = "http://127.0.0.1:8001"
# Use a valid UUID to pass Pydantic validation
SELLER_ID = "a75fb482-5acc-4c21-9086-e093666814d1"
USER_ID = "212658957078"

# 1. قائمة منتجات تجريبية (مزيج بين الفصحى والدوارج)
products = [
    {
        "seller_id": SELLER_ID,
        "product_id": "p1",
        "content": "حذاء رياضي مريح للجري والمشي لمسافات طويلة، متوفر باللون الأسود والأبيض.",
        "metadata": {"price": "450", "category": "shoes"}
    },
    {
        "seller_id": SELLER_ID,
        "product_id": "p2",
        "content": "قميص صيفي قطني خفيف بأكمام قصيرة، مثالي للأجواء الحارة.",
        "metadata": {"price": "120", "category": "clothing"}
    },
    {
        "seller_id": SELLER_ID,
        "product_id": "p3",
        "content": "ساعة يد ذكية مقاومة للماء مع حساس لنبضات القلب وشاشة AMOLED.",
        "metadata": {"price": "850", "category": "electronics"}
    }
]

def test_ingestion():
    print("--- Ingesting Products ---")
    for p in products:
        res = requests.post(f"{BASE_URL}/ingest", json=p)
        if res.status_code == 200:
            print(f"Product {p['product_id']}: {res.status_code} - {res.json()['message']}")
        else:
            print(f"Error Ingesting {p['product_id']}: {res.status_code} - {res.text}")

def test_chat(user_message):
    print(f"\n[الزبون]: {user_message}")
    payload = {
        "seller_id": SELLER_ID,
        "user_id": USER_ID,
        "message": user_message,
        "seller_name": "متجر تجريبي"
    }
    res = requests.post(f"{BASE_URL}/chat", json=payload)
    if res.status_code == 200:
        data = res.json()
        print(f"[المندوب]: {data.get('agent_reply', 'No reply')}")
    else:
        print(f"Error Chatting: {res.status_code} - {res.text}")

if __name__ == "__main__":
    # تنفيذ الاختبار
    test_ingestion()

    # جرب محادثة حقيقية:
    test_chat("سلام، بغيت شي صباط يكون مريح نتريني بيه، شحال التمن ديالو؟")
    test_chat("واش عندكم شي تيشيرت ديال الصيف؟")