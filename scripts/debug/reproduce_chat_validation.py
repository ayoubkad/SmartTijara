import os
import hashlib
import logging
from pydantic import BaseModel, Field
from typing import Optional

# Mocking the part that might crash
SELLER_UUID_REGEX = r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"
WHATSAPP_REGEX = r"^\d{7,15}$"

class ChatRequest(BaseModel):
    seller_id: str = Field(..., pattern=SELLER_UUID_REGEX)
    user_id: str = Field(..., pattern=WHATSAPP_REGEX)
    message: str = Field(..., min_length=1, max_length=1000)
    seller_name: Optional[str] = "المتجر"

def get_secure_session_key(seller_id: str, user_id: str) -> str:
    combined = f"{seller_id}||{user_id}".encode()
    return hashlib.sha256(combined).hexdigest()

if __name__ == "__main__":
    print("Starting reproduction script...")
    data = {
        "seller_id": "00000000-0000-4000-8000-000000000001",
        "user_id": "212600000000",
        "message": "سلام، واش عندكم صباط رياضي؟",
        "seller_name": "متجر التجربة"
    }
    try:
        req = ChatRequest(**data)
        print(f"Pydantic validation successful: {req}")
        key = get_secure_session_key(req.seller_id, req.user_id)
        print(f"Session key: {key}")
    except Exception as e:
        print(f"Error: {e}")
    print("Reproduction script finished.")
