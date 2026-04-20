import os
import asyncio
import json
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
from typing import Any, List, Optional

import httpx
import chromadb
from chromadb.api import ClientAPI
from fastapi import FastAPI, HTTPException, Header
from pydantic import BaseModel, Field, model_validator
from sentence_transformers import SentenceTransformer

# ─────────────────────────────────────────────
# 1. APP + EXECUTOR
# ─────────────────────────────────────────────
app = FastAPI(title="SmartTijara AI Service", version="1.1.0")

# ThreadPoolExecutor لعزل CPU-bound embedding عن event loop
_executor = ThreadPoolExecutor(max_workers=2)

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
def _build_chroma_client() -> ClientAPI:
    host = os.getenv("CHROMA_HOST", "localhost")
    port = int(os.getenv("CHROMA_PORT", "8000"))
    return chromadb.HttpClient(host=host, port=port)

chroma_client = _build_chroma_client()
collection = chroma_client.get_or_create_collection(name="smart_tijara_products")

MLX_URL = os.getenv("MLX_SERVER_URL", "http://127.0.0.1:8081/v1/chat/completions")

# ─────────────────────────────────────────────
# 4. SESSION STORE (in-memory → Redis لاحقاً)
# ─────────────────────────────────────────────
class SessionStore:
    """
    يحفظ آخر 10 رسائل لكل جلسة.
    TTL = 60 دقيقة من آخر نشاط.
    """
    def __init__(self, ttl_minutes: int = 60, max_turns: int = 10):
        self._store: dict[str, list] = defaultdict(list)
        self._last_activity: dict[str, datetime] = {}
        self._ttl = timedelta(minutes=ttl_minutes)
        self._max_turns = max_turns

    def _is_expired(self, key: str) -> bool:
        if key not in self._last_activity:
            return True
        return datetime.now() - self._last_activity[key] > self._ttl

    def get(self, key: str) -> list:
        if self._is_expired(key):
            self._store.pop(key, None)
            self._last_activity.pop(key, None)
            return []
        return self._store[key][-self._max_turns:]

    def append(self, key: str, role: str, content: str):
        self._store[key].append({"role": role, "content": content})
        self._last_activity[key] = datetime.now()

    def clear(self, key: str):
        self._store.pop(key, None)
        self._last_activity.pop(key, None)

session_store = SessionStore()

# ─────────────────────────────────────────────
# 5. PYDANTIC MODELS
# ─────────────────────────────────────────────
class DocumentIn(BaseModel):
    seller_id: str = Field(..., min_length=1)
    product_id: str = Field(..., min_length=1)
    content: str = Field(..., min_length=10)
    metadata: dict[str, Any] = Field(default_factory=dict)

    @model_validator(mode="after")
    def force_tenant_id(self) -> "DocumentIn":
        # seller_id دائماً في metadata — لا يمكن تجاوزه
        self.metadata["seller_id"] = self.seller_id
        self.metadata["product_id"] = self.product_id
        return self

class SearchQuery(BaseModel):
    seller_id: str = Field(..., min_length=1)
    query: str = Field(..., min_length=1)
    limit: int = Field(default=3, ge=1, le=10)

class SearchResult(BaseModel):
    product_id: str
    content: str
    score: float
    metadata: dict[str, Any]

class ChatRequest(BaseModel):
    seller_id: str = Field(..., min_length=1)
    user_id: str = Field(..., min_length=1)   # رقم واتساب أو معرف الزبون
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

        # upsert بدل add → يتجنب خطأ الـ duplicate
        collection.upsert(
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

        results = collection.query(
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
    session_key = f"{req.seller_id}:{req.user_id}"

    # 1. جلب تاريخ المحادثة
    history = session_store.get(session_key)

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
            session_store.append(session_key, "user", req.message)
            session_store.append(session_key, "assistant", reply)

            return {
                "agent_reply": reply,
                "products_found": len(products),
                "session_turns": len(session_store.get(session_key)) // 2,
            }

        except httpx.TimeoutException:
            raise HTTPException(status_code=504, detail="LLM timeout — حاول مجدداً")
        except Exception as e:
            raise HTTPException(status_code=500, detail=f"MLX Error: {str(e)}")


@app.delete("/chat/session/{seller_id}/{user_id}")
async def clear_session(seller_id: str, user_id: str):
    """مسح جلسة محادثة (مثلاً عند بدء محادثة جديدة)"""
    session_store.clear(f"{seller_id}:{user_id}")
    return {"status": "cleared"}


@app.get("/health")
async def health():
    """فحص شامل لجميع المكونات"""
    checks = {}

    # ChromaDB
    try:
        count = collection.count()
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

    overall = "ready" if all(v["status"] == "ok" for v in checks.values()) else "degraded"
    return {"status": overall, "checks": checks, "version": "1.1.0"}