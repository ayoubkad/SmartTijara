import os
import asyncio
import json
import hashlib
import logging
from typing import Any, List, Optional
from fastapi import FastAPI, HTTPException
from contextlib import asynccontextmanager
from pydantic import BaseModel, Field

# Assuming these are the database/service objects imported as requested
# In a real scenario, these would be initialized in their respective modules
from app.db import redis_store, chroma_db, postgres_db 

from google import genai
from google.genai import types

log = logging.getLogger(__name__)

# ─────────────────────────────────────────────
# 1. CONFIG & CLIENT
# ─────────────────────────────────────────────
GEMINI_API_KEY = os.getenv("GEMINI_API_KEY")
gemini_client = genai.Client(api_key=GEMINI_API_KEY)
GEMINI_MODEL = "gemini-2.5-flash"

@asynccontextmanager
async def lifespan(app: FastAPI):
    log.info("Starting AI Service with Advanced RAG Orchestration...")
    yield
    log.info("Shutting down AI Service...")

app = FastAPI(title="SmartTijara Advanced AI Service", version="2.0.0", lifespan=lifespan)

# ─────────────────────────────────────────────
# 2. SYSTEM PROMPT & TOOLS
# ─────────────────────────────────────────────

def get_system_prompt(store_name: str) -> str:
    return f"""أنت بائع محترف في متجر '{store_name}'.
- أجب بالدارجة المغربية المكتوبة بحروف عربية بطريقة ودودة ومختصرة.
- لا تخترع أسعاراً أو منتجات أبداً (No Hallucination).
- استخدم دائماً المعلومات المقدمة لك من أداة البحث.
- إذا لم يتوفر المنتج في المتجر، اعتذر بلباقة واقترح بديلاً إن أمكن.
- إذا سألك الزبون بضمير متصل (مثل: شحال ثمنه؟) ولم تكن تعرف المنتج، اطلب منه توضيح اسم المنتج."""

# Define the Function Calling Tool
search_store_tool = types.Tool(
    function_declarations=[
        types.FunctionDeclaration(
            name="search_store",
            description="ابحث عن المنتجات في المتجر باستخدام الكلمات المفتاحية لمعرفة توفرها، أسعارها، وتفاصيلها.",
            parameters=types.Schema(
                type="OBJECT",
                properties={
                    "search_query": types.Schema(
                        type="STRING",
                        description="الكلمات المفتاحية للبحث، مثلا: 'حذاء رياضي أسود'"
                    )
                },
                required=["search_query"]
            )
        )
    ]
)

# ─────────────────────────────────────────────
# 3. MODELS & UTILS
# ─────────────────────────────────────────────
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

# ─────────────────────────────────────────────
# 4. ADVANCED CHAT ENDPOINT
# ─────────────────────────────────────────────

@app.post("/chat")
async def chat_with_agent(req: ChatRequest):
    session_key = get_secure_session_key(req.seller_id, req.user_id)
    
    try:
        # 1. [REDIS]: Retrieve chat history
        # Assuming redis_store.get_history returns a list of types.Content or similar
        history = await redis_store.get_history(session_key)
        
        # Current user message
        user_content = types.Content(
            role="user", 
            parts=[types.Part(text=req.message)]
        )
        
        # 2 & 3. Construct context and call Gemini
        response = await gemini_client.aio.models.generate_content(
            model=GEMINI_MODEL,
            contents=history + [user_content],
            config=types.GenerateContentConfig(
                system_instruction=get_system_prompt(req.seller_name),
                tools=[search_store_tool],
                temperature=0.1,
                max_output_tokens=300
            )
        )

        # 4. Check for Function Calls
        # We look at the first candidate's first part
        candidate = response.candidates[0]
        if candidate.content.parts and candidate.content.parts[0].function_call:
            fc = candidate.content.parts[0].function_call
            
            if fc.name == "search_store":
                search_query = fc.args.get("search_query")
                log.info(f"Function Call: search_store with query='{search_query}'")
                
                # a & b. [CHROMA_DB]: Semantic search to get product IDs
                product_ids = await chroma_db.semantic_search(search_query, seller_id=req.seller_id)
                
                # c. [POSTGRES_DB]: Get real-time details
                db_text = "عذراً، لم أجد هذا المنتج في المتجر حالياً."
                if product_ids:
                    products = await postgres_db.get_products_by_ids(product_ids)
                    
                    # d. Format results
                    if products:
                        lines = []
                        for p in products:
                            name = p.get("name", "منتج بدون اسم")
                            price = p.get("price", "غير محدد")
                            stock = "متوفر" if p.get("stock", 0) > 0 else "غير متوفر"
                            lines.append(f"- {name} | الثمن: {price} درهم | الحالة: {stock}")
                        db_text = "المعلومات الحقيقية من المخزون:\n" + "\n".join(lines)

                # e. Call Gemini again with the function response
                response = await gemini_client.aio.models.generate_content(
                    model=GEMINI_MODEL,
                    contents=history + [
                        user_content,
                        candidate.content, # The model's function call part
                        types.Content(
                            parts=[types.Part(
                                function_response=types.FunctionResponse(
                                    name="search_store",
                                    response={"result": db_text}
                                )
                            )]
                        )
                    ],
                    config=types.GenerateContentConfig(
                        system_instruction=get_system_prompt(req.seller_name),
                        tools=[search_store_tool]
                    )
                )

        # 5. Extract final reply
        final_reply = response.text or "سمح ليا، ماقدرتش نفهم الطلب ديالك دابا."
        
        # 6. [REDIS]: Append to history
        await redis_store.append_history(session_key, "user", req.message)
        await redis_store.append_history(session_key, "assistant", final_reply)

        # 7. Return Response
        return {
            "agent_reply": final_reply.strip(),
            "session_key": session_key
        }

    except Exception as e:
        log.error(f"Advanced RAG Error: {str(e)}")
        # Safe fallback message in Moroccan Darija
        return {
            "agent_reply": "سمح ليا بزاف، وقع مشكل تقني فهاد اللحظة. حاول مرة أخرى من بعد شوية.",
            "error_detail": str(e) if os.getenv("DEBUG") else None
        }

# ─────────────────────────────────────────────
# 5. HEALTH CHECK
# ─────────────────────────────────────────────
@app.get("/health")
async def health():
    return {"status": "ready", "model": GEMINI_MODEL}
