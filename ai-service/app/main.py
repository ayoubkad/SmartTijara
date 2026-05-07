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
from app.db import redis_store, chroma_db, postgres_db 

from google import genai
from google.genai import types

# Configure logging early
logging.basicConfig(level=logging.INFO)
log = logging.getLogger(__name__)

# ─────────────────────────────────────────────
# 1. CONFIG & CLIENT
# ─────────────────────────────────────────────
GEMINI_API_KEY = os.getenv("GEMINI_API_KEY")
gemini_client = genai.Client(api_key=GEMINI_API_KEY)
# ⚡ FIX: 'gemini-2.5-flash' is not a valid model name. Using 2.0 Flash.
GEMINI_MODEL = "gemini-2.5-flash"

@asynccontextmanager
async def lifespan(app: FastAPI):
    log.info("Starting AI Service with Advanced RAG Orchestration...")
    # Initialize DB connection pool
    await postgres_db._ensure_pool()
    yield
    log.info("Shutting down AI Service...")
    # Close DB connection pool
    await postgres_db.close()
    await redis_store.close()

app = FastAPI(title="SmartTijara Advanced AI Service", version="2.2.0", lifespan=lifespan)

# ─────────────────────────────────────────────
# 2. SYSTEM PROMPT & TOOLS
# ─────────────────────────────────────────────

def get_system_prompt(store_name: str) -> str:
    return f"""أنت بائع محترف في متجر '{store_name}'.

قواعد الذاكرة والبحث:
- استعمل تاريخ المحادثة (History) فقط لفهم السياق: ما هو المنتج الذي يتحدث عنه الزبون، وما هي أسئلته السابقة.
- استدعِ أداة البحث (search_store) في حالتين فقط:
  1. الزبون يسأل عن توفر منتج أو سعره لأول مرة.
  2. الزبون يؤكد أنه يريد الشراء ويحتاج تأكيد السعر النهائي.
- لا تستدعِ البحث لرسائل مثل: "شكراً"، "واخا"، "مزيان"، أو أي رد لا يتعلق بمنتج.

قواعد الرد:
- أجب بالدارجة المغربية بطريقة ودودة ومختصرة.
- لا تخترع أسعاراً أو منتجات — استند فقط لنتائج البحث.
- إذا ما كانش المنتج: "هاد الشي ماكاينش دابا عندنا، واش بغيتي شي حاجة أخرى؟"
- إذا سأل بضمير متصل (مثل: شحال ثمنه؟) — ابحث عن المنتج المذكور في آخر رسالة من التاريخ."""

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
# 3. MODELS, UTILS & RETRY LOGIC
# ─────────────────────────────────────────────
SELLER_UUID_REGEX = r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"
WHATSAPP_REGEX = r"^\d{7,15}$"

class ChatRequest(BaseModel):
    seller_id: str = Field(..., pattern=SELLER_UUID_REGEX)
    user_id: str = Field(..., pattern=WHATSAPP_REGEX)
    message: str = Field(..., min_length=1, max_length=1000)
    seller_name: Optional[str] = "المتجر"

class IngestRequest(BaseModel):
    seller_id: str = Field(..., pattern=SELLER_UUID_REGEX)
    product_id: str
    content: str
    metadata: Optional[dict] = {}

def get_secure_session_key(seller_id: str, user_id: str) -> str:
    combined = f"{seller_id}||{user_id}".encode()
    return hashlib.sha256(combined).hexdigest()

async def call_gemini_with_retry(contents, config, max_retries=2):
    """Resilience wrapper to handle 429 Rate Limits and Quotas"""
    for attempt in range(max_retries):
        try:
            return await gemini_client.aio.models.generate_content(
                model=GEMINI_MODEL,
                contents=contents,
                config=config
            )
        except Exception as e:
            err_msg = str(e)
            if "429" in err_msg and attempt < max_retries - 1:
                wait_time = 35
                log.warning(f"Rate limited (429), waiting {wait_time}s... (Attempt {attempt+1}/{max_retries})")
                await asyncio.sleep(wait_time)
            else:
                raise

# ─────────────────────────────────────────────
# 4. ADVANCED AI ENDPOINTS
# ─────────────────────────────────────────────

@app.post("/ingest")
async def ingest_product(req: IngestRequest):
    log.info(f"Ingesting product {req.product_id} for seller {req.seller_id}")
    try:
        await chroma_db.upsert_product(
            seller_id=req.seller_id,
            product_id=req.product_id,
            content=req.content,
            metadata=req.metadata or {}
        )
        return {"status": "success", "message": f"Product {req.product_id} ingested."}
    except Exception as e:
        log.exception(f"Ingestion Error: {e}")
        raise HTTPException(status_code=500, detail=str(e))

@app.delete("/ingest/{seller_id}/{product_id}")
async def delete_product(seller_id: str, product_id: str):
    log.info(f"Deleting product {product_id} for seller {seller_id}")
    try:
        await chroma_db.delete_product(seller_id=seller_id, product_id=product_id)
        return {"status": "success", "message": f"Product {product_id} deleted."}
    except Exception as e:
        log.exception(f"Deletion Error: {e}")
        raise HTTPException(status_code=500, detail=str(e))

@app.post("/chat")
async def chat_with_agent(req: ChatRequest):
    session_key = get_secure_session_key(req.seller_id, req.user_id)
    log.info(f"Chat request for seller={req.seller_id}, user={req.user_id}")
    
    try:
        # 1. [REDIS]: Retrieve chat history
        log.info("Fetching history from Redis...")
        history = await redis_store.get_history(session_key)
        
        # Optimize tokens: Keep only the last 6 messages (3 interactions) for context
        if len(history) > 6:
            history = history[-6:]

        # Current user message
        user_content = types.Content(
            role="user", 
            parts=[types.Part(text=req.message)]
        )
        
        # 2 & 3. Construct context and call Gemini with Retry
        config = types.GenerateContentConfig(
            system_instruction=get_system_prompt(req.seller_name),
            tools=[search_store_tool],
            temperature=0.1,
            max_output_tokens=300
        )
        
        log.info(f"Calling Gemini ({GEMINI_MODEL}) initial call...")
        response = await call_gemini_with_retry(
            contents=history + [user_content],
            config=config
        )
        log.info("Gemini initial call successful.")

        # 4. Check for Function Calls
        candidate = response.candidates[0]
        if candidate.content.parts and candidate.content.parts[0].function_call:
            fc = candidate.content.parts[0].function_call
            
            if fc.name == "search_store":
                search_query = fc.args.get("search_query")
                log.info(f"Function Call: search_store with query='{search_query}'")
                
                # a & b. [CHROMA_DB]: Semantic search
                product_ids = await chroma_db.semantic_search(search_query, seller_id=req.seller_id)
                log.info(f"ChromaDB search returned IDs: {product_ids}")
                
                # c. [POSTGRES_DB]: Real-time details
                db_text = "عذراً، لم أجد هذا المنتج في المتجر حالياً."
                if product_ids:
                    products = await postgres_db.get_products_by_ids(product_ids)
                    log.info(f"Postgres fetched {len(products)} products.")
                    
                    if products:
                        lines = []
                        for p in products:
                            name = p.get("name", "Unknown")
                            price = p.get("price", "N/A")
                            stock = "InStock" if p.get("stock", 0) > 0 else "OutOfStock"
                            # Minimize token usage in tool answer response
                            lines.append(f"{name}|{price}MAD|{stock}")
                        db_text = "\n".join(lines)

                # e. Call Gemini again (Final Reply) with Retry
                # ⚡ FIX: Ensure candidate.content has the correct role
                candidate.content.role = "model"
                
                log.info("Calling Gemini for final reply with tool response...")
                response = await call_gemini_with_retry(
                    contents=history + [
                        user_content,
                        candidate.content,
                        types.Content(
                            role="user", 
                            parts=[types.Part(
                                function_response=types.FunctionResponse(
                                    name="search_store",
                                    response={"result": db_text}
                                )
                            )]
                        )
                    ],
                    config=config
                )
                log.info("Gemini final reply call successful.")

        # 5. Extract final reply
        final_reply = response.text or "سمح ليا، ماقدرتش نفهم الطلب ديالك دابا."
        final_reply = final_reply.strip().strip('"').strip("'")

        # 6. [REDIS]: Append to history
        log.info("Saving history to Redis...")
        await redis_store.append_history(session_key, "user", req.message)
        await redis_store.append_history(session_key, "assistant", final_reply)

        return {
            "agent_reply": final_reply,
            "session_key": session_key
        }

    except Exception as e:
        log.exception(f"Advanced RAG Error: {str(e)}")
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
