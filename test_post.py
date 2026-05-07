import urllib.request
import json

data = {
    "seller_id": "a75fb482-5acc-4c21-9086-e093666814d1",
    "user_id": "212658957078",
    "message": "سلام، واش عندكم صباط رياضي؟",
    "seller_name": "متجر التجربة"
}

req = urllib.request.Request(
    "http://localhost:8001/chat",
    data=json.dumps(data).encode(),
    headers={"Content-Type": "application/json"}
)

try:
    with urllib.request.urlopen(req) as response:
        print(response.read().decode())
except Exception as e:
    print(f"Error: {e}")
