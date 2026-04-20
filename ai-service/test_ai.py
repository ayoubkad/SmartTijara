import requests
import json

BASE_URL = "http://127.0.0.1:8080"
SELLER_ID = "boutique_marrakech_01"

# 1. قائمة منتجات تجريبية (مزيج بين الفصحى والدوارج)
products = [
    {
        "seller_id": SELLER_ID,
        "product_id": "p1",
        "content": "حذاء رياضي مريح للجري والمشي لمسافات طويلة، متوفر باللون الأسود والأبيض.",
        "metadata": {"price": 450, "category": "shoes"}
    },
    {
        "seller_id": SELLER_ID,
        "product_id": "p2",
        "content": "قميص صيفي قطني خفيف بأكمام قصيرة، مثالي للأجواء الحارة.",
        "metadata": {"price": 120, "category": "clothing"}
    },
    {
        "seller_id": SELLER_ID,
        "product_id": "p3",
        "content": "ساعة يد ذكية مقاومة للماء مع حساس لنبضات القلب وشاشة AMOLED.",
        "metadata": {"price": 850, "category": "electronics"}
    }
]

def test_ingestion():
    print("--- Ingesting Products ---")
    for p in products:
        res = requests.post(f"{BASE_URL}/ingest", json=p)
        print(f"Product {p['product_id']}: {res.status_code} - {res.json()['message']}")

def test_search(query_text):
    print(f"\n--- Searching for: '{query_text}' ---")
    payload = {
        "seller_id": SELLER_ID,
        "query": query_text,
        "limit": 2
    }
    res = requests.post(f"{BASE_URL}/search", json=payload)
    if res.status_code == 200:
        results = res.json()
        for r in results:
            print(f"Found: {r['content']} (Score: {r['score']:.4f})")
    else:
        print(f"Error: {res.text}")

if __name__ == "__main__":
    # تنفيذ الاختبار
    test_ingestion()
    
    # تجربة البحث بالدارجة المغربية أو كلمات قريبة
    test_search("بغيت شي صباط ديال الجري") # سيفهم أنها تطابق الحذاء الرياضي
    test_search("حاجة نلبسها في الصهد")     # سيفهم أنها تطابق القميص الصيفي

def test_chat(user_message):
    print(f"\n[الزبون]: {user_message}")
    payload = {
        "seller_id": SELLER_ID,
        "message": user_message
    }
    res = requests.post(f"{BASE_URL}/chat", json=payload)
    if res.status_code == 200:
        print(f"[المندوب]: {res.json()['agent_reply']}")
    else:
        print(f"Error: {res.text}")

if __name__ == "__main__":
    # (قم بتعليق دوال test_ingestion و test_search القديمة إذا أردت)
    # جرب محادثة حقيقية:
    test_chat("سلام، بغيت شي صباط يكون مريح نتريني بيه، شحال التمن ديالو؟")
    test_chat("واش عندكم شي تيشيرت ديال الصيف؟")