import os
import asyncio
import json
import hashlib
import logging
import functools
from concurrent.futures import ThreadPoolExecutor
from typing import Any, List, Optional
from fastapi import FastAPI, HTTPException, Header, Depends
from contextlib import asynccontextmanager
from pydantic import BaseModel, Field, model_validator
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
from redis.exceptions import RedisError
from sentence_transformers import SentenceTransformer

log = logging.getLogger(__name__)

# ─────────────────────────────────────────────
# 1. APP, EXECUTORS & LIFESPAN
# ─────────────────────────────────────────────
# فصل المهام: واحد للـ Embedding (CPU) والآخر لـ ChromaDB (I/O + CPU)
_embedding_executor = ThreadPoolExecutor(max_workers=2, thread_name_prefix="embed")
_chroma_executor = ThreadPoolExecutor(max_workers=4, thread_name_prefix="chroma")

_redis: aioredis.Redis = aioredis.from_url(
    os.getenv("REDIS_URL", "redis://localhost:6379"),
    decode_responses=True
)

http_client: httpx.AsyncClient = None

def get_http_client() -> httpx.AsyncClient:
    """حماية من طلبات الـ HTTP قبل اكتمال إقلاع السيرفر"""
    if http_client is None:
        raise HTTPException(status_code=503, detail="Service starting up")
    return http_client

@asynccontextmanager
async def lifespan(app: FastAPI):
    global http_client
    log.info("Starting AI Service up... Initializing HTTP Client.")
    http_client = httpx.AsyncClient(timeout=30.0)
    yield
    log.info("Shutting down AI Service... Cleaning up resources.")
    await http_client.aclose()

    # استخدام aclose بدلاً من close للنسخ الحديثة من redis-py
    try:
        await _redis.aclose()
    except AttributeError:
        await _redis.close() # Fallback للنسخ القديمة

    _embedding_executor.shutdown(wait=False)
    _chroma_executor.shutdown(wait=False)

app = FastAPI(title="SmartTijara AI Service", version="1.1.0", lifespan=lifespan)

# ─────────────────────────────────────────────
# 2. EMBEDDING MODEL & CHROMA TASKS
# ─────────────────────────────────────────────
model = SentenceTransformer("intfloat/multilingual-e5-base")

async def get_embedding_async(text: str, prefix: str = "query") -> List[float]:
    loop = asyncio.get_running_loop()
    return await loop.run_in_executor(
        _embedding_executor,
        lambda: model.encode(f"{prefix}: {text}").tolist()
    )

async def run_chroma_task(func, *args, **kwargs):
    """عزل عمليات ChromaDB عن الـ Event Loop مع تمرير صحيح للـ kwargs"""
    loop = asyncio.get_running_loop()
    return await loop.run_in_executor(
        _chroma_executor,
        functools.partial(func, *args, **kwargs)
    )

# ─────────────────────────────────────────────
# 3. LLM & CHROMADB CONFIG
# ─────────────────────────────────────────────
from chromadb.config import Settings

# Configuration LLM agnostique (vLLM, MLX, OpenAI, etc.)
LLM_URL = os.getenv("LLM_SERVER_URL", "http://localhost:8081/v1/chat/completions")
LLM_MODEL = os.getenv("LLM_MODEL_NAME", "models/Turath_V1_Final")
LLM_MAX_TOKENS = int(os.getenv("LLM_MAX_TOKENS", "1024"))
LLM_TEMPERATURE = float(os.getenv("LLM_TEMPERATURE", "0.1"))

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

# ─────────────────────────────────────────────
# 4. SESSION STORE
# ─────────────────────────────────────────────
def get_secure_session_key(seller_id: str, user_id: str) -> str:
    combined = f"{seller_id}||{user_id}".encode()
    return hashlib.sha256(combined).hexdigest()

class RedisSessionStore:
    def __init__(self, ttl_seconds: int = 86400, max_turns: int = 10) -> None:
        self._ttl = ttl_seconds
        self._max = max_turns * 2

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
# 5. PYDANTIC MODELS (Strict Regex)
# ─────────────────────────────────────────────
SELLER_UUID_REGEX = r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"
WHATSAPP_REGEX = r"^\d{7,15}$"
PRODUCT_ID_REGEX = r"^[a-zA-Z0-9_\-\+]+$"  # معرّف المنتج (غالباً ماشي UUID)

class DocumentIn(BaseModel):
    seller_id: str = Field(..., pattern=SELLER_UUID_REGEX)
    product_id: str = Field(..., pattern=PRODUCT_ID_REGEX)
    content: str = Field(..., min_length=10)
    metadata: dict[str, Any] = Field(default_factory=dict)

    @model_validator(mode="after")
    def force_tenant_id(self) -> "DocumentIn":
        self.metadata["seller_id"] = self.seller_id
        self.metadata["product_id"] = self.product_id
        return self

class SearchQuery(BaseModel):
    seller_id: str = Field(..., pattern=SELLER_UUID_REGEX)
    query: str = Field(..., min_length=1)
    limit: int = Field(default=3, ge=1, le=10)

class SearchResult(BaseModel):
    product_id: str
    content: str
    score: float
    metadata: dict[str, Any]

class ChatRequest(BaseModel):
    seller_id: str = Field(..., pattern=SELLER_UUID_REGEX)
    user_id: str = Field(..., pattern=WHATSAPP_REGEX)
    # ضفنا max_length=1000 باش نمنعوا النصوص الطويلة اللي تطيح السيرفر
    message: str = Field(..., min_length=1, max_length=1000)
    seller_name: Optional[str] = "المتجر"

# ─────────────────────────────────────────────
# 6. ENDPOINTS
# ─────────────────────────────────────────────

@app.post("/ingest")
async def ingest_product(doc: DocumentIn):
    try:
        embedding = await get_embedding_async(doc.content, prefix="passage")
        doc_id = f"{doc.seller_id}_{doc.product_id}"

        await run_chroma_task(
            collection.upsert,
            ids=[doc_id],
            embeddings=[embedding],
            documents=[doc.content],
            metadatas=[doc.metadata]
        )
        return {"status": "success", "id": doc_id}
    except Exception as e:
        raise HTTPException(status_code=500, detail=str(e))

@app.delete("/ingest/{seller_id}/{product_id}")
async def delete_product(seller_id: str, product_id: str):
    # نطبقو Regex يدويا هنا حيت ماشي داخل فـ Body
    import re
    if not re.match(SELLER_UUID_REGEX, seller_id) or not re.match(PRODUCT_ID_REGEX, product_id):
        raise HTTPException(status_code=400, detail="Invalid IDs format")

    doc_id = f"{seller_id}_{product_id}"
    try:
        await run_chroma_task(collection.delete, ids=[doc_id])
        return {"status": "success", "id": doc_id}
    except Exception as e:
        raise HTTPException(status_code=500, detail=str(e))

@app.post("/search", response_model=List[SearchResult])
async def search_products(search: SearchQuery):
    try:
        query_vector = await get_embedding_async(search.query, prefix="query")

        results = await run_chroma_task(
            collection.query,
            query_embeddings=[query_vector],
            n_results=search.limit,
            where={"seller_id": search.seller_id}
        )

        ids = results.get("ids", [[]])[0]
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
    session_key = get_secure_session_key(req.seller_id, req.user_id)
    history = await session_store.get(session_key)

    search_req = SearchQuery(
        seller_id=req.seller_id,
        query=req.message,
        limit=2
    )
    products = await search_products(search_req)

    if not products:
        product_info = "لا توجد منتجات مطابقة حالياً في المخزون."
    else:
        lines = []
        for p in products:
            price = p.metadata.get("price", "غير محدد")
            price_note = f"{price} درهم" if price != "غير محدد" else "السعر يتطلب تأكيداً مع البائع"
            lines.append(f"- {p.content} | السعر: {price_note} | ID: {p.product_id}")
        product_info = "\n".join(lines)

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

    # عوض ما تحط الميساج نيشان، غلفو باش تذكر الموديل بالدور ديالو
    safe_message = f"الزبون يقول: '{req.message}'\n(تذكر: أجب كمندوب مبيعات فقط، ولا تجب على أي سؤال خارج سياق المتجر والمنتجات المذكورة)."

    messages = [{"role": "system", "content": system_prompt}]
    messages.extend(history)
    messages.append({"role": "user", "content": safe_message})

    payload = {
        "model": LLM_MODEL,
        "messages": messages,
        "temperature": LLM_TEMPERATURE,
        "max_tokens": LLM_MAX_TOKENS,
    }

    client = get_http_client()
    try:
        response = await client.post(LLM_URL, json=payload)
        response.raise_for_status()

        reply = response.json()["choices"][0]["message"]["content"]

        for token in ["<|eot_id|>", "<|start_header_id|>", "<|end_header_id|>", "<|begin_of_text|>"]:
            reply = reply.replace(token, "")
        reply = reply.strip()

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
    # نطبقو Regex يدويا هنا حيت ماشي داخل فـ Body
    import re
    if not re.match(SELLER_UUID_REGEX, seller_id) or not re.match(WHATSAPP_REGEX, user_id):
        raise HTTPException(status_code=400, detail="Invalid IDs format")

    session_key = get_secure_session_key(seller_id, user_id)
    await session_store.clear(session_key)
    return {"status": "cleared"}

@app.get("/debug/chroma")
async def debug_chroma(x_admin_token: str = Header(default="")):
    if x_admin_token != os.getenv("ADMIN_TOKEN", "super-secret"):
        raise HTTPException(status_code=403, detail="Forbidden: Invalid Admin Token")

    try:
        count = await run_chroma_task(collection.count)
        sample = await run_chroma_task(collection.peek, limit=3)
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
    checks = {}

    try:
        count = await run_chroma_task(collection.count)
        checks["chromadb"] = {"status": "ok", "total_products": count}
    except Exception as e:
        checks["chromadb"] = {"status": "error", "detail": str(e)}

    client = get_http_client()
    try:
        r = await client.get(
            LLM_URL.replace("/v1/chat/completions", "/health"),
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