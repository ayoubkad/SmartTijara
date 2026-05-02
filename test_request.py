import httpx
import json

try:
    response = httpx.post(
        "http://127.0.0.1:8001/ingest", 
        json={"seller_id": "a75fb482-5acc-4c21-9086-e093666814d1", "product_id": "a22fde49-4dc9-42c4-9cb5-1a3269dfdf05", "content": "Test Product | Category | Description is long enough", "metadata": {}}
    )
    print(response.status_code, response.text)
except Exception as e:
    print(e)
