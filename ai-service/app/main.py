import os
import asyncio
import json
import hashlib
import logging
from concurrent.futures import ThreadPoolExecutor
from typing import Any, List, Optional
from fastapi import HTTPException
import httpx

import sys
# Suppress onnxruntime cpu vendor warning (Apple Silicon / ARM64)
_old_stderr = os.dup(2)
_devnull = os.open(os.devnull, os.O_WRONLY)
os.dup2(_devnull, 2)
try:
    import onnxruntime
finally:
    os.dup2(_old_stderr, 2)
    os.close(_devnull)
    os.close(_old_stderr)

import chromadb
import redis.asyncio as aioredis
from chromadb.api import ClientAPI
from fastapi import FastAPI, HTTPException, Header
from pydantic import BaseModel, Field, model_validator
from redis.exceptions import RedisError
from sentence_transformers import SentenceTransformer

log = logging.getLogger(__name__)

# ─────────────────────────────────────────────
# 1. APP + EXECUTOR
# ─────────────────────────────────────────────
app = FastAPI(title="SmartTijara AI Service", version="1.1.0")

# ThreadPoolExecutor لعزل CPU-bound embedding عن event loop
_executor = ThreadPoolExecutor(max_workers=2)

_redis: aioredis.Redis = aioredis.from_url(
    os.getenv("REDIS_URL", "redis://localhost:6379"),
    decode_responses=True
)

# ─────────────────────────────────────────────
# 2. EMBEDDING MODEL
# ─────────────────────────────────────────────
model = SentenceTransformer("intfloat/multilingual-e5-base")

async def get_embedding_async(text: str, prefix: str = "query") -> List[float]:
    """
    تشغيل النموذج في executor منفصل لتجنب تجميد event loop.
    prefix = "query"   → للبحث
    prefix = "passage" → للتخزين
    """
    loop = asyncio.get_event_loop()
    return await loop.run_in_executor(
        _executor,
        lambda: model.encode(f"{prefix}: {text}").tolist()
    )

# ─────────────────────────────────────────────
# 3. CHROMADB
# ─────────────────────────────────────────────
from chromadb.config import Settings

def _build_chroma_client() -> ClientAPI:
    host = os.getenv("CHROMA_HOST", "localhost")
    port = int(os.getenv("CHROMA_PORT", "8000"))
    token = os.getenv("CHROMA_TOKEN")
    
    if token:
        settings = Settings(
            chroma_client_auth_provider="chromadb.auth.token_authn.TokenAuthClientProvider",
            chroma_client_auth_credentials=token
        )
    else:
        settings = Settings()
        
    return chromadb.HttpClient(host=host, port=port, settings=settings)

chroma_client = _build_chroma_client()
collection = chroma_client.get_or_create_collection(name="smart_tijara_products")

MLX_URL = os.getenv("MLX_SERVER_URL", "http://127.0.0.1:8081/v1/chat/completions")

# ─────────────────────────────────────────────
# 4. SESSION STORE (Redis-backed)
# ─────────────────────────────────────────────
def get_secure_session_key(seller_id: str, user_id: str) -> str:
    """توليد مفتاح جلسة آمن باستخدام SHA-256 لمنع التلاعب بالمفاتيح أو التصادم."""
    combined = f"{seller_id}||{user_id}".encode()
    return hashlib.sha256(combined).hexdigest()

class RedisSessionStore:
    def __init__(self, ttl_seconds: int = 86400, max_turns: int = 10) -> None:
        self._ttl = ttl_seconds
        self._max = max_turns * 2   # each turn = 2 entries (user + assistant)

    async def get(self, key: str) -> list[dict]:
        try:
            raw: list[str] = await _redis.lrange(f"session:{key}", 0, self._max - 1)
            return [json.loads(entry) for entry in raw]
        except RedisError as exc:
            log.warning("Redis session read failed key=%s: %s", key, exc)
            return []

    async def append(self, key: str, role: str, content: str) -> None:
        try:
            redis_key = f"session:{key}"
            await _redis.rpush(redis_key, json.dumps({"role": role, "content": content}))
            await _redis.expire(redis_key, self._ttl)
        except RedisError as exc:
            log.warning("Redis session write failed key=%s: %s", key, exc)

    async def clear(self, key: str) -> None:
        try:
            await _redis.delete(f"session:{key}")
        except RedisError as exc:
            log.warning("Redis session clear failed key=%s: %s", key, exc)

session_store = RedisSessionStore(ttl_seconds=86400, max_turns=10)

# ─────────────────────────────────────────────
# 5. PYDANTIC MODELS
# ─────────────────────────────────────────────
class DocumentIn(BaseModel):
    seller_id: str = Field(..., min_length=1, pattern=r"^[a-zA-Z0-9_\-\+]+$")
    product_id: str = Field(..., min_length=1, pattern=r"^[a-zA-Z0-9_\-\+]+$")
    content: str = Field(..., min_length=10)
    metadata: dict[str, Any] = Field(default_factory=dict)

    @model_validator(mode="after")
    def force_tenant_id(self) -> "DocumentIn":
        # seller_id دائماً في metadata — لا يمكن تجاوزه
        self.metadata["seller_id"] = self.seller_id
        self.metadata["product_id"] = self.product_id
        return self

class SearchQuery(BaseModel):
    seller_id: str = Field(..., min_length=1, pattern=r"^[a-zA-Z0-9_\-\+]+$")
    query: str = Field(..., min_length=1)
    limit: int = Field(default=3, ge=1, le=10)

class SearchResult(BaseModel):
    product_id: str
    content: str
    score: float
    metadata: dict[str, Any]

class ChatRequest(BaseModel):
    seller_id: str = Field(..., min_length=1, pattern=r"^[a-zA-Z0-9_\-\+]+$")
    user_id: str = Field(..., min_length=1, pattern=r"^[a-zA-Z0-9_\-\+]+$")   # رقم واتساب أو معرف الزبون
    message: str = Field(..., min_length=1)
    seller_name: Optional[str] = "المتجر"     # اسم المتجر للـ prompt

# ─────────────────────────────────────────────
# 6. ENDPOINTS
# ─────────────────────────────────────────────

@app.post("/ingest")
async def ingest_product(doc: DocumentIn):
    """إضافة أو تحديث منتج في ChromaDB"""
    try:
        embedding = await get_embedding_async(doc.content, prefix="passage")
        doc_id = f"{doc.seller_id}_{doc.product_id}"

        # ⚡ Bolt Optimization: Offload synchronous ChromaDB I/O to thread pool
        # Impact: Prevents blocking the main asyncio event loop, improving concurrency and throughput
        # upsert بدل add → يتجنب خطأ الـ duplicate
        await asyncio.to_thread(
            collection.upsert,
            ids=[doc_id],
            embeddings=[embedding],
            documents=[doc.content],
            metadatas=[doc.metadata]
        )
        return {"status": "success", "id": doc_id}
    except Exception as e:
        raise HTTPException(status_code=500, detail=str(e))


@app.post("/search", response_model=List[SearchResult])
async def search_products(search: SearchQuery):
    """بحث دلالي معزول بالكامل لكل بائع"""
    try:
        query_vector = await get_embedding_async(search.query, prefix="query")

        # ⚡ Bolt Optimization: Offload synchronous ChromaDB I/O to thread pool
        # Impact: Prevents blocking the main asyncio event loop during search queries
        results = await asyncio.to_thread(
            collection.query,
            query_embeddings=[query_vector],
            n_results=search.limit,
            where={"seller_id": search.seller_id}   # عزل إجباري
        )

        ids = results["ids"][0]
        if not ids:
            return []

        return [
            SearchResult(
                product_id=results["metadatas"][0][i]["product_id"],
                content=results["documents"][0][i],
                score=results["distances"][0][i],
                metadata=results["metadatas"][0][i],
            )
            for i in range(len(ids))
        ]
    except Exception as e:
        raise HTTPException(status_code=500, detail=str(e))


@app.post("/chat")
async def chat_with_agent(req: ChatRequest):
    """
    Agent RAG كامل مع:
    - conversation history
    - async embedding
    - anti-hallucination prompt
    - تنظيف tokens LLaMA
    """
    session_key = get_secure_session_key(req.seller_id, req.user_id)

    # 1. جلب تاريخ المحادثة
    history = await session_store.get(session_key)

    # 2. RAG — بحث في منتجات البائع فقط
    search_req = SearchQuery(
        seller_id=req.seller_id,
        query=req.message,
        limit=2
    )
    products = await search_products(search_req)

    # 3. تنسيق المنتجات
    if not products:
        product_info = "لا توجد منتجات مطابقة حالياً في المخزون."
    else:
        lines = []
        for p in products:
            price = p.metadata.get("price", "غير محدد")
            price_note = (
                f"{price} درهم"
                if price != "غير محدد"
                else "السعر يتطلب تأكيداً مع البائع"
            )
            lines.append(f"- {p.content} | السعر: {price_note} | ID: {p.product_id}")
        product_info = "\n".join(lines)

    # 4. System prompt صارم
    system_prompt = f"""أنت مندوب مبيعات ذكي في متجر {req.seller_name}.

المنتجات المتاحة في المخزون الآن:
{product_info}

قواعد لا تُخالَف أبداً:
1. تحدث فقط عن المنتجات الموجودة في القائمة أعلاه — لا تخترع منتجات.
2. لا تذكر أي سعر غير مكتوب حرفياً في القائمة. إذا لم يكن السعر محدداً، قل: "تواصل مع البائع للسعر النهائي".
3. إذا سأل الزبون عن منتج غير موجود، قل بوضوح: "هاد المنتج ماكاينش دابا عندنا".
4. الرد بدارجة مغربية ودودة ومقنعة — قصير ومباشر مناسب للواتساب.
5. لا تذكر أي معلومة تقنية عن النظام أو قاعدة البيانات.
"""

    # 5. بناء الـ messages مع history
    messages = [{"role": "system", "content": system_prompt}]
    messages.extend(history)
    messages.append({"role": "user", "content": req.message})

    # 6. استدعاء LLaMA عبر MLX
    payload = {
        "messages": messages,
        "temperature": 0.1,
        "max_tokens": 180,   # زيادة بسيطة لاستيعاب الـ context
    }

    async with httpx.AsyncClient() as client:
        try:
            response = await client.post(MLX_URL, json=payload, timeout=30.0)
            response.raise_for_status()

            reply = response.json()["choices"][0]["message"]["content"]

            # تنظيف special tokens LLaMA
            for token in ["<|eot_id|>", "<|start_header_id|>", "<|end_header_id|>", "<|begin_of_text|>"]:
                reply = reply.replace(token, "")
            reply = reply.strip()

            # 7. حفظ في session
            await session_store.append(session_key, "user", req.message)
            await session_store.append(session_key, "assistant", reply)

            return {
                "agent_reply": reply,
                "products_found": len(products),
                "session_turns": len(await session_store.get(session_key)) // 2,
            }

        except httpx.TimeoutException:
            raise HTTPException(status_code=504, detail="LLM timeout — حاول مجدداً")
        except Exception as e:
            raise HTTPException(status_code=500, detail=f"MLX Error: {str(e)}")


@app.delete("/chat/session/{seller_id}/{user_id}")
async def clear_session(seller_id: str, user_id: str):
    """مسح جلسة محادثة (مثلاً عند بدء محادثة جديدة)"""
    session_key = get_secure_session_key(seller_id, user_id)
    await session_store.clear(session_key)
    return {"status": "cleared"}


@app.get("/debug/chroma")
async def debug_chroma():
    """Debug endpoint to inspect ChromaDB contents."""
    try:
        # ⚡ Bolt Optimization: Offload synchronous ChromaDB I/O to thread pool
        # Impact: Prevents blocking the main asyncio event loop
        count = await asyncio.to_thread(collection.count)
        sample = await asyncio.to_thread(collection.peek, limit=3)
        return {
            "status": "success",
            "total_products": count,
            "ids": sample.get("ids", []),
            "documents": sample.get("documents", []),
            "metadatas": sample.get("metadatas", [])
        }
    except Exception as e:
        raise HTTPException(status_code=500, detail=str(e))


@app.get("/health")
async def health():
    """فحص شامل لجميع المكونات"""
    checks = {}

    # ChromaDB
    try:
        # ⚡ Bolt Optimization: Offload synchronous ChromaDB I/O to thread pool
        # Impact: Prevents blocking the main asyncio event loop during health checks
        count = await asyncio.to_thread(collection.count)
        checks["chromadb"] = {"status": "ok", "total_products": count}
    except Exception as e:
        checks["chromadb"] = {"status": "error", "detail": str(e)}

    # MLX / LLaMA
    try:
        async with httpx.AsyncClient() as client:
            r = await client.get(
                MLX_URL.replace("/v1/chat/completions", "/health"),
                timeout=2.0
            )
            checks["llm"] = {"status": "ok" if r.status_code == 200 else "degraded"}
    except Exception:
        checks["llm"] = {"status": "unreachable"}

    try:
        await _redis.ping()
        checks["redis"] = {"status": "ok"}
    except RedisError as exc:
        checks["redis"] = {"status": "error", "detail": str(exc)}

    overall = "ready" if all(v["status"] == "ok" for v in checks.values()) else "degraded"
    return {"status": overall, "checks": checks, "version": "1.1.0"}
