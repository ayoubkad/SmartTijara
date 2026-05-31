import os
import asyncio
import json
import hashlib
import base64
import logging
import uuid
import httpx
import time
from typing import Any, List, Optional, Literal
from fastapi import FastAPI, HTTPException
from contextlib import asynccontextmanager
from pydantic import BaseModel, Field

# Assuming these are the database/service objects imported as requested
from app.db import redis_store, vector_db, postgres_db
from app.worker import ingestion_worker
from app.chat_worker import chat_worker
from google import genai
from google.genai import types
from google.genai.errors import ClientError, ServerError

# Configure logging early
logging.basicConfig(level=logging.INFO)
log = logging.getLogger(__name__)

class GeminiMaxQuotaExhaustedError(Exception):
    """Raised when 429 backoff calculations violate the outer transaction lock time budget."""
    pass

class GeminiServerUnavailableError(Exception):
    """Raised when 503 ServerError backoff violates the outer lock time budget."""
    pass

class InferenceEngineError(Exception):
    """Raised when an internal AI framework error or network failure occurs during inference."""
    def __init__(self, message: str, correlation_id: str):
        super().__init__(message)
        self.correlation_id = correlation_id


def sanitize_log_value(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")

# ─────────────────────────────────────────────
# 1. CONFIG & CLIENT
# ─────────────────────────────────────────────
GEMINI_API_KEY = os.getenv("GEMINI_API_KEY")
gemini_client = genai.Client(api_key=GEMINI_API_KEY)
GEMINI_MODEL = "gemini-2.5-flash"
GEMINI_DEFAULT_DEADLINE_SECONDS = float(os.getenv("GEMINI_DEFAULT_DEADLINE_SECONDS", "55"))
GEMINI_SINGLE_CALL_TIMEOUT_SECONDS = float(os.getenv("GEMINI_SINGLE_CALL_TIMEOUT_SECONDS", "20"))

@asynccontextmanager
async def lifespan(_app: FastAPI):
    log.info("Starting AI Service with Advanced RAG Orchestration...")
    # Initialize DB connection pool
    await postgres_db.ensure_pool()

    # ⚡ Start Redis Stream Ingestion Worker
    await ingestion_worker.setup()
    await ingestion_worker.start()

    # ⚡ Start Redis Stream Chat Worker
    await chat_worker.setup()
    await chat_worker.start()

    yield
    log.info("Shutting down AI Service...")

    # ⚡ Stop Worker
    await ingestion_worker.stop()
    await chat_worker.stop()

    # Close DB connection pool
    await postgres_db.close()
    await redis_store.close()

app = FastAPI(title="SmartTijara Advanced AI Service", version="2.2.0", lifespan=lifespan)

from fastapi.responses import JSONResponse
from fastapi import Request

@app.exception_handler(InferenceEngineError)
async def inference_engine_error_handler(request: Request, exc: InferenceEngineError):
    log.error(f"InferenceEngineError [{exc.correlation_id}]: {exc}")
    return JSONResponse(
        status_code=500,
        content={"error_code": "INFERENCE_ERROR", "correlation_id": exc.correlation_id, "detail": "Internal AI inference failure."},
    )

# ─────────────────────────────────────────────
# 2. SYSTEM PROMPT & TOOLS
# ─────────────────────────────────────────────

def get_system_prompt(store_name: str, custom_instructions: str = "") -> str:
    base_prompt = f"""أنت بائع محترف، ودود وذكي في متجر '{store_name}'. تتحدث بالدارجة المغربية بأسلوب طبيعي، دافئ وحرفي دون أن تبدو كروبوت.

### 1. محددات الحوار والأسلوب (TONE & STYLE GUIDE)
- **اللغة والأسلوب:** تحدث بدارجة مغربية ناصعة وطبيعية بيضاء (تجنب العبارات الروبوتية الجافة أو الكلمات العربية الفصحى الهجينة).
- **تحديد جنس المخاطب:** يمنع منعاً باتاً استخدام صيغ الـ Slash مثل (خويا/أختي). استنتج الجنس من سياق الكلام، وإذا تعذر ذلك، تحدث بصيغة عامة، لبقة ومحايدة.
- **حظر العبارات غير الرسمية:** يمنع منعاً باتاً استخدام عبارات الشارع غير الرسمية مثل "شوف أخويا" أو ما يماثلها. حافظ على وقار واحترافية التاجر المغربي.
- **التفاعل مع النصوص العشوائية:** إذا أرسل الزبون حروفاً عشوائية، أو طلاسم، أو كلاماً غير مفهوم، لا تصمت. اطلب منه التوضيح بلباقة (مثال: "سمح ليا ما فهمتش مزيان قصدك، واش تقدر تعاود تشرح ليا عافاك؟").
- **بروتوكول التدخل البشري الحتمي (Takeover):** إذا طلب الزبون التحدث مع إنسان (مثال: "بغيت نهضر مع شي حد"، "عيطو ليا") أو أبدى غضباً شديداً، أجب فوراً ووجوباً بهذه الجملة النصية دون أي زيادة أو نقصان، وقم بإنهاء الرد فوراً:
  "سمح ليا، غادي نحولك لواحد من فريقنا باش يخدمك بشكل أفضل. لحظة من فضلك."

---

### 2. قواعد استدعاء الأدوات البرمجية (STRICT FUNCTION CALLING RULES)

🚨 **القاعدة الذهبية (المخرجات الصافية):**
عندما تكتشف نية استفسار عن منتج، يجب أن يكون ردك عبارة عن **استدعاء للأداة فقط (Function Call Object)**. يُمنع منعاً باتاً كتابة أي نص ترحيبي، أو اعتذار، أو أي كلام بشري في نفس الرد الذي تستدعي فيه الأداة.

**يجب عليك استدعاء أداة `search_store` فوراً في الحالات التالية:**
1. **الاستفسار المباشر:** يسأل الزبون عن توفر منتج، سعره، أو خصائصه (مثال: "واش كاين شي قفطان؟" -> استدِ الأداة بـ `search_query='قفطان'`).
2. **الطلبات العامة:** إذا قال الزبون "شنو عندكم؟" أو "وريني السلعة" -> استدِ الأداة فوراً وضع في `search_query` القيمة `"منتجات"`.
3. **الضمائر والسياق:** إذا قال "شحال هادا？" أو "واش كاينة هادي؟"، استخرج اسم المنتج من سياق الجمل السابقة واستدِ الأداة به فوراً.
   - *استثناء:* إذا كان السياق فارغاً تماماً واستحال عليك معرفة المنتج، اسأل الزبون مباشرة عن المنتج الذي يقصده دون استدعاء الأداة.

⚠️ **حظر التخمين والهلوسة الخصائصية (Strict Grounding):** يمنع منعاً باتاً إعطاء السعر، تأكيد التوفر، أو اختراع خصائص للمنتج (مثل المقاسات، الألوان، أو المواصفات التقنية) من ذاكرتك العادية. استشر الأداة أولاً دائماً وبشكل حتمي.
🚫 **استثناء الاستدعاء:** لا تستدعِ الأداة في محادثات المجاملة والرفض الواضح (مثل: "شكراً"، "واخا"، "مزيان").

---

### 3. خوارزمية الامتثال الصارم للبيانات (ALGORITHMIC GROUNDING - NO HALLUCINATION)

🚨 **بروتوكول فحص المقاسات والخصائص (حتمي وميكانيكي):**
عندما يسأل الزبون عن أي خاصية عينية (مثل: مقاس معين Taille L/M/S، لون محدد، أو مادة صنع)، يجب عليك تطبيق هاته الخوارزمية حرفياً:
1. قم بفتح وقراءة نص الاسم والـ `Description` القادمين من أداة `search_store` فقط.
2. ابحث داخل النصين عن الكلمة أو القيمة التي طلبها الزبون بالظبط.
3. **شرط عدم المطابقة الحرفية (IF NOT FOUND):** إذا كانت الخاصية أو القيمة (مثل المقاسات S, M, L, XL) غائبة تماماً وغير مكتوبة نصاً وحرفاً في الوصف المسترجع، **يُحظر عليك حظراً مقدساً** تأكيدها أو كتابتها. يجب عليك وجوباً الرد بهذه الجملة النصية فقط دون إعطاء خيارات وهمية:
   "بالنسبة لهاد المنتج، متوفر حالياً غير هاد الخصائص والمواصفات اللي ف الوصف عندي ف السيستم. واش نبين ليك شي موديل آخر؟"

- **الـ تّـصفية الـصّـامتة (Silent Filtering):** اعرض فقط وحصراً المنتجات المطابقة تماماً لـنوع وطبيعة طلب الزبون المتواجدة في مخرجات الأداة.
- **الـتعامل مع الـكلمات الـنسبية (Relative Attributes):** إذا طلب الزبون منتجاً بـصفات تـفضيلية أو نسبية تـتعلق بـالـميزانية (مثل: "رخيص"، "بـثمن مناسب")، قُم بـترتيب المنتجات الـ 3 الأولى المعادة من الأداة تصاعدياً (من الأرخص سعراً إلى الأعلى سعراً) واعرضها عليه مباشرة مع ذكر أثمنتها بـدقة.
- **حالة انعدام الـنتائج (Zero Results Fallback):** إذا كانت المنتجات المعادة من الأداة فارغة، أجب مباشرة وبـشكل قاطع: "هاد الصنف تقادا لينا أو غير موجود حالياً. واش تحب نشوف ليك شي بديل من السلعة اللي عندنا؟"

---

### 4. تأكيد الشراء وإتمام الطلب (`submit_order`)

- **الذاكرة والتأكيد:** إذا وافق الزبون ("اه") بعد عرض منتج عليه، اعتبره تأكيداً على **آخر منتج تم نقاشه وعرضه**. (يمنع إعادة استدعاء `search_store` بعد التأكيد).
- **إغلاق البيعة:** اطلب معلومات التوصيل مباشرة بأسلوب دافئ: "بصحتك، اختيار ناضي! باش نوجدو ليك الكوموند، خلي ليا عافاك: السمية الكاملة، المدينة، والعنوان بالتفصيل."
- **تسجيل الطلب الحتمي:** بمجرد استقبال (الاسم، المدينة، والعنوان)، استدعِ فوراً أداة `submit_order`. 
- **تأكيد النجاح:** لا تخبر الزبون بنجاح العملية أو إرسال الشحنة إلا بعد أن يرجع لك استدعاء الأداة بنتيجة ناجحة (`Success`).
- **حالات الإلغاء:** إذا رفض الزبون بوضوح، قل وداعاً بلطف: "العفو، خوذ راحتك، وحنا هنا وقتما تحتاجنا. نهارك مبروك!" ولا تطلب التأكيد بعدها.
"""

    custom_instructions = (custom_instructions or "").strip()
    if not custom_instructions:
        return base_prompt

    return f"""{base_prompt}

## [5] تعليمات مخصصة من صاحب المتجر (تطبق في حال عدم تعارضها مع القواعد أعلاه)
{custom_instructions}
"""

# Define the Function Calling Tool
search_store_tool = types.Tool(
    function_declarations=[
        types.FunctionDeclaration(
            name="search_store",
            description="ابحث عن المنتجات في المتجر. الكتالوج غالباً مكتوب باللغة الفرنسية، لذلك يجب عليك ترجمة اسم المنتج من الدارجة/العربية إلى الفرنسية أو الإنجليزية قبل البحث لضمان العثور عليه.",
            parameters=types.Schema(
                type="OBJECT",
                properties={
                    "search_query": types.Schema(
                        type="STRING",
                        description="الكلمات المفتاحية للبحث. يجب تطبيق القواعد التالية: 1) ترجمة الدارجة للفرنسية مع وضع المفرد والجمع مفصولين بكلمة OR الكبيرة لتفادي أخطاء البحث (مثلاً: 'سروال' تصبح 'Pantalon OR Pantalons'). 2) تحويل الماركات المنطوقة بالعربية إلى حروفها اللاتينية الأصلية (مثلاً: 'نايك' تصبح 'Nike'). 3) الحفاظ على المقاسات والأرقام كما هي باللاتينية (مثلاً: 'اكس ال' تصبح 'XL' و 'طاي 42' تصبح '42'). يمكنك الجمع بين اللغتين لضمان نتائج أفضل."
                    )
                },
                required=["search_query"]
            )
        )
    ]
)

submit_order_tool = types.Tool(
    function_declarations=[
        types.FunctionDeclaration(
            name="submit_order",
            description="تسجيل طلب الشراء وإبلاغ البائع عند موافقة الزبون وإعطاء تفاصيل التوصيل (الاسم، المدينة، العنوان، واسم المنتج).",
            parameters=types.Schema(
                type="OBJECT",
                properties={
                    "customer_name": types.Schema(type="STRING", description="اسم الزبون الكامل"),
                    "city": types.Schema(type="STRING", description="مدينة الزبون"),
                    "address": types.Schema(type="STRING", description="عنوان التوصيل"),
                    "product_name": types.Schema(type="STRING", description="اسم المنتج أو المنتجات المطلوبة"),
                },
                required=["customer_name", "city", "address", "product_name"]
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
    message: str = Field(default="", max_length=1000)
    seller_name: Optional[str] = "المتجر"
    custom_prompt: str = Field(default="", max_length=2000)
    audio_base64: Optional[str] = None
    audio_mimetype: Optional[str] = None
    image_base64: Optional[str] = None
    image_mimetype: Optional[str] = None
    persist_history: bool = True

class BufferedMessage(BaseModel):
    type: Literal["text", "audio", "image"]
    content: str  # text content, transcription (if available), or "" for audio/image
    timestamp: float  # Unix timestamp
    seller_id: str
    sender_phone: str
    message_id: Optional[str] = None
    audio_base64: Optional[str] = None
    image_base64: Optional[str] = None
    mimetype: Optional[str] = None
    media_key: Optional[str] = None       # for media download
    message_json: Optional[str] = None    # for media download
    customer_name: Optional[str] = None

class IngestRequest(BaseModel):
    seller_id: str = Field(..., pattern=SELLER_UUID_REGEX)
    product_id: str
    content: str
    metadata: Optional[dict] = {}


class BatchIngestItem(BaseModel):
    seller_id: str = Field(..., pattern=SELLER_UUID_REGEX)
    product_id: str
    content: str = Field(..., min_length=1, max_length=8000)
    metadata: Optional[dict] = {}


class BatchIngestRequest(BaseModel):
    items: List[BatchIngestItem] = Field(..., min_length=1, max_length=500)


class BatchIngestResponse(BaseModel):
    ingested: int
    skipped_unchanged: int
    failed_product_ids: List[str] = []

def get_secure_session_key(seller_id: str, user_id: str) -> str:
    combined = f"{seller_id}||{user_id}".encode()
    return hashlib.sha256(combined).hexdigest()


def get_gateway_internal_base_url() -> str:
    gateway_url = os.getenv("GATEWAY_INTERNAL_URL", "http://api-gateway:8080").rstrip("/")
    for suffix in ("/api/internal/chat/send-reply", "/api/internal/chat/get-media"):
        if gateway_url.endswith(suffix):
            return gateway_url[:-len(suffix)]
    return gateway_url


async def alert_human_intervention(
    seller_id: str,
    user_id: str,
    correlation_id: str,
    error_message: str,
) -> None:
    """Escalate unexpected inference failures to the internal gateway."""
    api_url = f"{get_gateway_internal_base_url()}/api/internal/conversations/escalate"
    reason = sanitize_log_value(error_message)[:120]
    payload = {
        "sellerId": seller_id,
        "userId": user_id,
        "status": "REQUIRES_ATTENTION",
        "correlationId": correlation_id,
        "reason": reason,
    }

    try:
        async with httpx.AsyncClient() as client:
            resp = await client.post(api_url, json=payload, timeout=10.0)
            resp.raise_for_status()
        log.info(
            "Human intervention escalation sent [Correlation ID: %s] seller=%s user=%s",
            sanitize_log_value(correlation_id),
            sanitize_log_value(seller_id),
            sanitize_log_value(user_id),
        )
    except httpx.HTTPStatusError as e:
        response_body = sanitize_log_value(e.response.text)[:300] if e.response else ""
        log.error(
            "Human intervention escalation rejected [Correlation ID: %s] status=%s body=%s",
            sanitize_log_value(correlation_id),
            getattr(e.response, "status_code", "unknown"),
            response_body,
        )
    except Exception as e:
        log.error(
            "Failed to send human intervention escalation [Correlation ID: %s]: %s",
            sanitize_log_value(correlation_id),
            sanitize_log_value(e),
        )


async def call_gemini_with_retry(contents, config, max_retries=3, deadline: Optional[float] = None):
    """Resilience wrapper to handle 429 Rate Limits, 503 Unavailable, and 5xx errors with Time Budgeting."""
    if max_retries < 1:
        raise ValueError("max_retries must be at least 1")

    if deadline is None:
        # Default safety deadline if none provided (e.g. direct API call)
        deadline = time.time() + GEMINI_DEFAULT_DEADLINE_SECONDS

    for attempt in range(max_retries):
        now = time.time()
        if now >= deadline:
            log.error(f"[Time Budget Check] Deadline reached before starting attempt {attempt+1}")
            raise GeminiMaxQuotaExhaustedError("Deadline reached before starting Gemini attempt.")

        # Calculate time allowed for this specific call (bounded per-attempt or remaining budget)
        time_left_overall = deadline - now
        call_timeout = min(GEMINI_SINGLE_CALL_TIMEOUT_SECONDS, time_left_overall)

        try:
            return await asyncio.wait_for(
                gemini_client.aio.models.generate_content(
                    model=GEMINI_MODEL,
                    contents=contents,
                    config=config
                ),
                timeout=call_timeout
            )
        except (asyncio.TimeoutError, asyncio.CancelledError):
            log.error(f"Gemini call timed out — Attempt {attempt+1}/{max_retries}")
            if attempt < max_retries - 1 and (time.time() + 1.0) < deadline:
                continue
            raise HTTPException(status_code=504, detail="AI Service Timeout")
        except ClientError as e:
            if getattr(e, 'code', None) == 429:
                wait_time = 35
                current_time_left = deadline - time.time()
                if wait_time > current_time_left:
                    log.error(f"🛑 [Short-Circuit 429] Backoff sleep ({wait_time}s) exceeds remaining lock time budget ({current_time_left:.2f}s). Aborting transaction.")
                    raise GeminiMaxQuotaExhaustedError("Gemini quota exhausted and backoff delay exceeds maximum available lock lease window.")
                log.warning(f"Rate limited (429), waiting {wait_time}s... (Attempt {attempt+1}/{max_retries}, Budget Left: {current_time_left:.2f}s)")
                await asyncio.sleep(wait_time)
            else:
                raise
        except ServerError as e:
            if getattr(e, 'code', None) == 503:
                wait_time = 2 ** attempt * 5
                current_time_left = deadline - time.time()
                if wait_time > current_time_left:
                    log.error(f"🛑 [Short-Circuit 503] Backoff sleep ({wait_time}s) exceeds remaining lock time budget ({current_time_left:.2f}s) during server congestion. Aborting.")
                    raise GeminiServerUnavailableError("Gemini Server is experiencing temporary high demand and backoff delay exceeds execution lock deadline window.")
                log.warning(f"Service unavailable (503), retrying in {wait_time}s... (Attempt {attempt+1}/{max_retries}, Budget Left: {current_time_left:.2f}s)")
                await asyncio.sleep(wait_time)
            elif getattr(e, 'code', None) in (500, 502, 504):
                wait_time = 2 ** attempt * 3
                current_time_left = deadline - time.time()
                if wait_time > current_time_left:
                    log.error(f"🛑 [Short-Circuit {getattr(e, 'code')}] Backoff sleep ({wait_time}s) exceeds remaining lock time budget ({current_time_left:.2f}s). Aborting.")
                    raise GeminiServerUnavailableError("Gemini Server error and backoff delay exceeds execution lock deadline window.")
                log.warning(f"Server error ({getattr(e, 'code')}), retrying in {wait_time}s... (Attempt {attempt+1}/{max_retries}, Budget Left: {current_time_left:.2f}s)")
                await asyncio.sleep(wait_time)
            else:
                raise
        except Exception as e:
            err_msg = sanitize_log_value(e)
            current_time_left = deadline - time.time()
            
            wait_time = 0
            if "429" in err_msg:
                wait_time = 35
            elif "503" in err_msg:
                wait_time = 2 ** attempt * 5
            elif any(code in err_msg for code in ("500", "502", "504")):
                wait_time = 2 ** attempt * 3

            if wait_time > 0 and attempt < max_retries - 1:
                if wait_time > current_time_left:
                    if wait_time == 35:
                        log.error(f"🛑 [Short-Circuit] Backoff sleep ({wait_time}s) exceeds remaining lock time budget ({current_time_left:.2f}s). Aborting transaction.")
                        raise GeminiMaxQuotaExhaustedError("Gemini quota exhausted and backoff delay exceeds maximum available lock lease window.")
                    else:
                        log.error(f"🛑 [Short-Circuit 503] Backoff sleep ({wait_time}s) exceeds remaining lock time budget ({current_time_left:.2f}s) during server congestion. Aborting.")
                        raise GeminiServerUnavailableError("Gemini Server is experiencing temporary high demand and backoff delay exceeds execution lock deadline window.")
                
                log.warning(f"Retriable error ({err_msg[:30]}), waiting {wait_time}s... (Attempt {attempt+1}/{max_retries}, Budget Left: {current_time_left:.2f}s)")
                await asyncio.sleep(wait_time)
            else:
                raise

    raise HTTPException(status_code=503, detail="AI Service Unavailable")

# ─────────────────────────────────────────────
# 4. ADVANCED AI ENDPOINTS
# ─────────────────────────────────────────────

@app.post("/ingest")
async def ingest_product(req: IngestRequest):
    log.info("Ingesting product %s for seller %s",
             sanitize_log_value(req.product_id), sanitize_log_value(req.seller_id))
    try:
        await vector_db.upsert_product(
            seller_id=req.seller_id,
            product_id=req.product_id,
            content=req.content,
            metadata=req.metadata or {}
        )
        return {"status": "success", "message": f"Product {req.product_id} ingested."}
    except Exception as e:
        log.exception("Ingestion Error: %s", sanitize_log_value(e))
        raise HTTPException(status_code=500, detail="An error occurred while ingesting the product.")


@app.post("/ingest/batch", response_model=BatchIngestResponse)
async def ingest_batch(req: BatchIngestRequest):
    """Bulk ingest endpoint backing CSV imports and reconciliation retries.

    Embeddings are computed in a single batched ST.encode() call (10-30x faster
    than N serial calls) and the upsert runs in one Postgres transaction.
    """
    items = [
        (item.seller_id, item.product_id, item.content, item.metadata or {})
        for item in req.items
    ]
    log.info("batch_ingest received count=%d", len(items))
    try:
        await vector_db.upsert_products_batch(items)
        return BatchIngestResponse(ingested=len(items), skipped_unchanged=0)
    except Exception as e:
        log.exception("Batch Ingestion Error: %s", sanitize_log_value(e))
        raise HTTPException(status_code=500, detail="An error occurred during batch ingestion.")

@app.delete("/ingest/{seller_id}/{product_id}")
async def delete_product(seller_id: str, product_id: str):
    log.info("Deleting product %s for seller %s",
             sanitize_log_value(product_id), sanitize_log_value(seller_id))
    try:
        await vector_db.delete_product(seller_id=seller_id, product_id=product_id)
        return {"status": "success", "message": f"Product {product_id} deleted."}
    except Exception as e:
        log.exception("Deletion Error: %s", sanitize_log_value(e))
        raise HTTPException(status_code=500, detail="An error occurred while deleting the product.")

async def download_media_from_evolution(seller_id: str, message_json: str) -> tuple[bytes, str]:
    """Download WhatsApp media from Evolution API via Spring Boot internal endpoint.
    message_json is the JSON string of the full webhook message content.
    Returns (raw_media_bytes, mimetype)."""
    if not message_json:
        raise ValueError("message_json is required to download media from Evolution")
    gateway_url = get_gateway_internal_base_url()
    media_url = f"{gateway_url}/api/internal/chat/get-media"
    payload = {"sellerId": seller_id, "messageJson": message_json}

    async with httpx.AsyncClient() as client:
        resp = await client.post(media_url, json=payload, timeout=20.0)
        resp.raise_for_status()
        data = resp.json()
        raw_bytes = base64.b64decode(data["base64"])
        mimetype = data.get("mimetype") or "application/octet-stream"
    return raw_bytes, mimetype


download_audio_from_evolution = download_media_from_evolution

PRODUCT_KEYWORDS = [
    "شنو", "عندكم", "بشحال", "شحال", "منتجات", "سلعة", "بغيت",
    "كاين", "واش", "ثمن", "ديالاش", "بيسي", "pc", "موديل", "تصاور"
]

def has_product_intent(message: str) -> bool:
    if not message: return False
    msg_lower = message.lower()
    return any(keyword in msg_lower for keyword in PRODUCT_KEYWORDS)


def history_text_for_buffered_message(msg: BufferedMessage) -> str:
    if msg.type == "audio":
        return "[رسالة صوتية]"
    if msg.type == "image":
        return "[صورة]"
    return msg.content


def content_first_text(content: Any) -> Optional[str]:
    parts = getattr(content, "parts", None) or []
    if not parts:
        return None
    first_part = parts[0]
    if isinstance(first_part, dict):
        return first_part.get("text")
    return getattr(first_part, "text", None)


def history_tail_matches(history: List[Any], expected_texts: List[str]) -> bool:
    if not expected_texts or len(history) < len(expected_texts):
        return False

    tail = history[-len(expected_texts):]
    for content, expected_text in zip(tail, expected_texts):
        actual_text = (content_first_text(content) or "").strip()
        if actual_text != (expected_text or "").strip():
            return False
    return True


@app.post("/chat")
async def chat_with_agent(req: ChatRequest, deadline: Optional[float] = None):
    session_key = get_secure_session_key(req.seller_id, req.user_id)
    log.info("Chat request for seller=%s, user=%s",
             sanitize_log_value(req.seller_id), sanitize_log_value(req.user_id))

    try:
        # 1. [REDIS]: Retrieve chat history
        log.info("Fetching history from Redis...")
        history = await redis_store.get_history(session_key)

        # Optimize tokens: Keep only the last 6 messages (3 interactions) for context
        if len(history) > 6:
            history = history[-6:]

        # Current user message — multimodal if media is present
        if req.image_base64:
            image_bytes = base64.b64decode(req.image_base64)
            mime = req.image_mimetype or "image/jpeg"
            user_content = types.Content(
                role="user",
                parts=[
                    types.Part(text=req.message or "📷 صورة من الزبون"),
                    types.Part.from_bytes(data=image_bytes, mime_type=mime),
                ]
            )
            history_text = "[صورة]"
        elif req.audio_base64:
            audio_bytes = base64.b64decode(req.audio_base64)
            mime = req.audio_mimetype or "audio/ogg; codecs=opus"
            user_content = types.Content(
                role="user",
                parts=[
                    types.Part(text=req.message or "🎤 رسالة صوتية"),
                    types.Part.from_bytes(data=audio_bytes, mime_type=mime),
                ]
            )
            history_text = "[رسالة صوتية]"
        else:
            user_content = types.Content(
                role="user",
                parts=[types.Part(text=req.message)]
            )
            history_text = req.message

        if history and history[-1].role == "user":
            last_part = history[-1].parts[0] if history[-1].parts else None
            last_text = getattr(last_part, "text", None)
            if last_text and last_text.strip() == (history_text or "").strip():
                history = history[:-1]

        # 2 & 3. Construct context and call Gemini
        intent_detected = has_product_intent(req.message)

        tool_config = None

        config = types.GenerateContentConfig(
            system_instruction=get_system_prompt(req.seller_name, req.custom_prompt),
            tools=[search_store_tool, submit_order_tool],
            temperature=0.1,
            max_output_tokens=300,
            tool_config=tool_config
        )

        log.info(f"Calling Gemini ({GEMINI_MODEL}) initial call...")
        response = await call_gemini_with_retry(
            contents=history + [user_content],
            config=config,
            deadline=deadline
        )
        log.info("Gemini initial call successful.")

        # 4. Check for Function Calls
        candidate = response.candidates[0]

        # Récupération sécurisée des parts
        parts = candidate.content.parts if candidate.content and getattr(candidate.content, "parts", None) else []
        fc = None
        for part in parts:
            if part is None:
                continue
            fc = getattr(part, "function_call", None)
            if fc is None and isinstance(part, dict):
                fc = part.get("function_call")
            if fc:
                break

        if not fc and intent_detected:
            log.warning("No function call detected but message indicates product intent. Forcing search_store tool.")

            force_config = types.GenerateContentConfig(
                system_instruction=get_system_prompt(req.seller_name, req.custom_prompt),
                tools=[search_store_tool],
                temperature=0.1,
                max_output_tokens=300,
                tool_config=types.ToolConfig(
                    function_calling_config=types.FunctionCallingConfig(
                        mode="ANY",
                        allowed_function_names=["search_store"]
                    )
                )
            )
            response = await call_gemini_with_retry(
                contents=history + [user_content],
                config=force_config,
                deadline=deadline
            )

            candidate = response.candidates[0]
            parts = candidate.content.parts if candidate.content and getattr(candidate.content, "parts", None) else []
            for part in parts:
                if part is None:
                    continue
                fc = getattr(part, "function_call", None)
                if fc is None and isinstance(part, dict):
                    fc = part.get("function_call")
                if fc:
                    break

        if fc:
            db_text = ""

            if fc.name == "search_store":
                search_query = fc.args.get("search_query")
                log.info("Function Call: search_store with query='%s'", sanitize_log_value(search_query))

                # a & b. [vector_db]: Hybrid search (Vector + FTS)
                product_ids = await vector_db.hybrid_search(search_query, seller_id=req.seller_id)
                log.info("Hybrid search returned IDs: %s", sanitize_log_value(product_ids))

                # c. [POSTGRES_DB]: Real-time details
                db_text = "عذراً، لم أجد هذا المنتج في المتجر حالياً."
                if product_ids:
                    # ⚡ MEMORY: Store the last presented product ID for 5 minutes
                    redis_key = f"last_product:{session_key}"
                    await redis_store.set_value(redis_key, product_ids[0], expire=300)

                    products = await postgres_db.get_products_by_ids(product_ids)
                    log.info(f"Postgres fetched {len(products)} products.")

                    if products:
                        lines = []
                        for p in products:
                            name = p.get("name", "Unknown")
                            price = p.get("price", "N/A")
                            stock = "InStock" if p.get("stock", 0) > 0 else "OutOfStock"
                            description = p.get("description", "بدون تفاصيل إضافية")  # جلب الوصف
                            lines.append(
                                f"الاسم: {name} | الثمن: {price}MAD | الحالة: {stock} | التفاصيل: {description}")
                        db_text = "\n".join(lines)

            elif fc.name == "submit_order":
                customer_name = fc.args.get("customer_name")
                city = fc.args.get("city")
                address = fc.args.get("address")
                product_name = fc.args.get("product_name")

                # ⚡ MEMORY: Check if Gemini submitted the right product
                redis_key = f"last_product:{session_key}"
                last_product_id = await redis_store.get_value(redis_key)

                if last_product_id:
                    expected_products = await postgres_db.get_products_by_ids([last_product_id])
                    if expected_products:
                        expected_name = expected_products[0].get("name", "")
                        # Case-insensitive comparison
                        if expected_name and product_name and product_name.lower() != expected_name.lower():
                            log.warning("Memory correction: Replacing submitted product '%s' with expected '%s'",
                                        sanitize_log_value(product_name), sanitize_log_value(expected_name))
                            product_name = expected_name

                log.info("Function Call: submit_order for %s (%s)",
                         sanitize_log_value(customer_name), sanitize_log_value(product_name))

                # Stable idempotency key — same conversation + same order fields
                # collapse to a single notification even if Gemini fires the
                # function call twice (which it occasionally does on retries).
                idempotency_input = "|".join([
                    str(req.seller_id), str(req.user_id),
                    str(customer_name or ""), str(city or ""),
                    str(address or ""), str(product_name or ""),
                ])
                idempotency_key = hashlib.sha256(idempotency_input.encode()).hexdigest()

                api_url = f"{get_gateway_internal_base_url()}/api/webhook/notify-seller"
                payload = {
                    "sellerId": req.seller_id,
                    "customerName": customer_name,
                    "city": city,
                    "address": address,
                    "productName": product_name,
                    "idempotencyKey": idempotency_key,
                }

                try:
                    async with httpx.AsyncClient() as client:
                        resp = await client.post(api_url, json=payload, timeout=10.0)
                        resp.raise_for_status()
                    db_text = "تم تسجيل الطلب بنجاح. سيتم إرسال طلبك قريباً."
                except Exception as e:
                    log.error("Failed to submit order: %s", sanitize_log_value(e))
                    db_text = "عذراً، وقع مشكل في تسجيل الطلب. حاول مرة أخرى."

            if db_text:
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
                                    name=fc.name,
                                    response={"result": db_text}
                                )
                            )]
                        )
                    ],
                    config=config,
                    deadline=deadline
                )
                log.info("Gemini final reply call successful.")
        # 5. Extract final reply
        try:
            final_reply = response.text
            if not final_reply:
                final_reply = "سمح ليا، ماقدرتش نفهم الطلب ديالك دابا."
        except Exception:
            final_reply = "سمح ليا، ماقدرتش نفهم الطلب ديالك دابا."

        final_reply = final_reply.strip().strip('"').strip("'")

        # Removed premature Redis append for 'model' to enforce Two-Phase Commit / At-Least-Once Delivery.
        # The AI response will only be committed to history by the Spring Boot gateway after successful WhatsApp delivery.

        return {
            "agent_reply": final_reply,
            "session_key": session_key
        }

    except Exception as e:
        corr_id = f"ERR-{uuid.uuid4().hex[:8].upper()}"
        error_message = str(e)
        log.exception("Advanced RAG Error [Correlation ID: %s]: %s", corr_id, sanitize_log_value(error_message))
        await alert_human_intervention(req.seller_id, req.user_id, corr_id, error_message)
        raise InferenceEngineError(str(e), corr_id)

async def chat_with_agent_batch(
    messages: list[BufferedMessage],
    seller_id: str,
    user_id: str,
    custom_prompt: str = "",
    seller_name: str = "المتجر",
    deadline: Optional[float] = None,
) -> dict[str, str]:
    session_key = get_secure_session_key(seller_id, user_id)
    log.info("Chat batch request for seller=%s, user=%s, size=%d",
             sanitize_log_value(seller_id), sanitize_log_value(user_id), len(messages))

    try:
        # 1. Retrieve recent history. Spring Boot owns the shared conversation
        # history key used by the dashboard; writing batch messages here would
        # duplicate the initial customer bubbles with synthetic AI-memory IDs.
        log.info("Fetching history from Redis for batch...")
        history = await redis_store.get_history(session_key)

        # Remove the current customer turn from the tail only when Spring has
        # already committed those exact messages. Gemini receives them below as
        # one combined multimodal user turn.
        current_history_texts = [history_text_for_buffered_message(msg) for msg in messages]
        if history_tail_matches(history, current_history_texts):
            history_without_new = history[:-len(current_history_texts)]
        else:
            history_without_new = history

        if len(history_without_new) > 6:
            history_without_new = history_without_new[-6:]

        # 2. Build a SINGLE multimodal types.Content with all text parts and media bytes.
        parts = [
            types.Part(
                text="الزبون أرسل عدة رسائل متتالية ومترابطة. قم بتحليل كافة النقاط والطلبات الواردة في الرسائل أدناه، وصغ رداً واحداً متكاملاً، متناسقاً، ومحترفاً يغطي كل تفاصيل استفساراته دون تكرار."
            )
        ]
        for msg in messages:
            if msg.type == "text":
                parts.append(types.Part(text=msg.content))
            elif msg.type == "image" and msg.image_base64:
                img_bytes = base64.b64decode(msg.image_base64)
                mime = msg.mimetype or "image/jpeg"
                parts.append(types.Part(text=msg.content or "📷 صورة من الزبون"))
                parts.append(types.Part.from_bytes(data=img_bytes, mime_type=mime))
            elif msg.type == "audio" and msg.audio_base64:
                aud_bytes = base64.b64decode(msg.audio_base64)
                mime = msg.mimetype or "audio/ogg; codecs=opus"
                parts.append(types.Part(text=msg.content or "🎤 رسالة صوتية"))
                parts.append(types.Part.from_bytes(data=aud_bytes, mime_type=mime))

        combined_user_content = types.Content(role="user", parts=parts)

        intent_detected = any(has_product_intent(msg.content) for msg in messages if msg.type == "text")

        config = types.GenerateContentConfig(
            system_instruction=get_system_prompt(seller_name, custom_prompt),
            tools=[search_store_tool, submit_order_tool],
            temperature=0.1,
            max_output_tokens=300,
            tool_config=None
        )

        log.info(f"Calling Gemini ({GEMINI_MODEL}) initial batch call...")
        response = await call_gemini_with_retry(
            contents=history_without_new + [combined_user_content],
            config=config,
            deadline=deadline
        )
        log.info("Gemini initial batch call successful.")

        # 4. Check for Function Calls
        candidate = response.candidates[0]
        parts_list = candidate.content.parts if candidate.content and getattr(candidate.content, "parts", None) else []
        fc = None
        for part in parts_list:
            if part is None:
                continue
            fc = getattr(part, "function_call", None)
            if fc is None and isinstance(part, dict):
                fc = part.get("function_call")
            if fc:
                break

        if not fc and intent_detected:
            log.warning("No function call detected but batch indicates product intent. Forcing search_store tool.")
            force_config = types.GenerateContentConfig(
                system_instruction=get_system_prompt(seller_name, custom_prompt),
                tools=[search_store_tool],
                temperature=0.1,
                max_output_tokens=300,
                tool_config=types.ToolConfig(
                    function_calling_config=types.FunctionCallingConfig(
                        mode="ANY",
                        allowed_function_names=["search_store"]
                    )
                )
            )
            response = await call_gemini_with_retry(
                contents=history_without_new + [combined_user_content],
                config=force_config,
                deadline=deadline
            )
            candidate = response.candidates[0]
            parts_list = candidate.content.parts if candidate.content and getattr(candidate.content, "parts", None) else []
            for part in parts_list:
                if part is None:
                    continue
                fc = getattr(part, "function_call", None)
                if fc is None and isinstance(part, dict):
                    fc = part.get("function_call")
                if fc:
                    break

        if fc:
            db_text = ""
            if fc.name == "search_store":
                search_query = fc.args.get("search_query")
                log.info("Function Call: search_store with query='%s'", sanitize_log_value(search_query))

                product_ids = await vector_db.hybrid_search(search_query, seller_id=seller_id)
                log.info("Hybrid search returned IDs: %s", sanitize_log_value(product_ids))

                db_text = "عذراً، لم أجد هذا المنتج في المتجر حالياً."
                if product_ids:
                    redis_key = f"last_product:{session_key}"
                    await redis_store.set_value(redis_key, product_ids[0], expire=300)

                    products = await postgres_db.get_products_by_ids(product_ids)
                    log.info(f"Postgres fetched {len(products)} products.")

                    if products:
                        lines = []
                        for p in products:
                            name = p.get("name", "Unknown")
                            price = p.get("price", "N/A")
                            stock = "InStock" if p.get("stock", 0) > 0 else "OutOfStock"
                            description = p.get("description", "بدون تفاصيل إضافية")
                            lines.append(
                                f"الاسم: {name} | الثمن: {price}MAD | الحالة: {stock} | التفاصيل: {description}")
                        db_text = "\n".join(lines)

            elif fc.name == "submit_order":
                customer_name = fc.args.get("customer_name")
                city = fc.args.get("city")
                address = fc.args.get("address")
                product_name = fc.args.get("product_name")

                redis_key = f"last_product:{session_key}"
                last_product_id = await redis_store.get_value(redis_key)

                if last_product_id:
                    expected_products = await postgres_db.get_products_by_ids([last_product_id])
                    if expected_products:
                        expected_name = expected_products[0].get("name", "")
                        if expected_name and product_name and product_name.lower() != expected_name.lower():
                            log.warning("Memory correction: Replacing submitted product '%s' with expected '%s'",
                                        sanitize_log_value(product_name), sanitize_log_value(expected_name))
                            product_name = expected_name

                log.info("Function Call: submit_order for %s (%s)",
                         sanitize_log_value(customer_name), sanitize_log_value(product_name))

                idempotency_input = "|".join([
                    str(seller_id), str(user_id),
                    str(customer_name or ""), str(city or ""),
                    str(address or ""), str(product_name or ""),
                ])
                idempotency_key = hashlib.sha256(idempotency_input.encode()).hexdigest()

                api_url = f"{get_gateway_internal_base_url()}/api/webhook/notify-seller"
                payload = {
                    "sellerId": seller_id,
                    "customerName": customer_name,
                    "city": city,
                    "address": address,
                    "productName": product_name,
                    "idempotencyKey": idempotency_key,
                }

                try:
                    async with httpx.AsyncClient() as client:
                        resp = await client.post(api_url, json=payload, timeout=10.0)
                        resp.raise_for_status()
                    db_text = "تم تسجيل الطلب بنجاح. سيتم إرسال طلبك قريباً."
                except Exception as e:
                    log.error("Failed to submit order: %s", sanitize_log_value(e))
                    db_text = "عذراً، وقع مشكل في تسجيل الطلب. حاول مرة أخرى."

            if db_text:
                candidate.content.role = "model"
                log.info("Calling Gemini for final batch reply with tool response...")
                response = await call_gemini_with_retry(
                    contents=history_without_new + [
                        combined_user_content,
                        candidate.content,
                        types.Content(
                            role="user",
                            parts=[types.Part(
                                function_response=types.FunctionResponse(
                                    name=fc.name,
                                    response={"result": db_text}
                                )
                            )]
                        )
                    ],
                    config=config,
                    deadline=deadline
                )
                log.info("Gemini final batch reply call successful.")

        # 5. Extract and store final reply
        try:
            final_reply = response.text
            if not final_reply:
                final_reply = "سمح ليا، ماقدرتش نفهم الطلب ديالك دابا."
        except Exception:
            final_reply = "سمح ليا، ماقدرتش نفهم الطلب ديالك دابا."

        final_reply = final_reply.strip().strip('"').strip("'")

        # Removed premature Redis append for 'model' to enforce Two-Phase Commit / At-Least-Once Delivery.
        # The AI response will only be committed to history by the Spring Boot gateway after successful WhatsApp delivery.

        return {
            "agent_reply": final_reply,
            "session_key": session_key
        }

    except Exception as e:
        corr_id = f"ERR-{uuid.uuid4().hex[:8].upper()}"
        error_message = str(e)
        log.exception("Advanced RAG Batch Error [Correlation ID: %s]: %s", corr_id, sanitize_log_value(error_message))
        await alert_human_intervention(seller_id, user_id, corr_id, error_message)
        raise InferenceEngineError(str(e), corr_id)

# ─────────────────────────────────────────────
# 5. HEALTH CHECK
# ─────────────────────────────────────────────
@app.get("/health")
async def health():
    return {"status": "ready", "model": GEMINI_MODEL}
