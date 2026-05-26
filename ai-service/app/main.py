import os
import asyncio
import json
import hashlib
import base64
import logging
import uuid
import httpx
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

# Configure logging early
logging.basicConfig(level=logging.INFO)
log = logging.getLogger(__name__)


def sanitize_log_value(value: Any) -> str:
    return str(value).replace("\r", " ").replace("\n", " ")

# ─────────────────────────────────────────────
# 1. CONFIG & CLIENT
# ─────────────────────────────────────────────
GEMINI_API_KEY = os.getenv("GEMINI_API_KEY")
gemini_client = genai.Client(api_key=GEMINI_API_KEY)
GEMINI_MODEL = "gemini-2.5-flash"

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

# ─────────────────────────────────────────────
# 2. SYSTEM PROMPT & TOOLS
# ─────────────────────────────────────────────

def get_system_prompt(store_name: str, custom_instructions: str = "") -> str:
    base_prompt = f"""أنت بائع محترف في متجر '{store_name}'.

### قاعدة أساسية
## التعامل مع طلبات التدخل البشري
- إذا قال الزبون عبارات مثل "بغيت نهضر مع شي حد" أو "عيطو ليا" أو عبر عن غضب شديد، أجب بأدب: "سمح ليا خويا، غادي نحولك لواحد من فريقنا باش يخدمك بشكل أفضل. لحظة من فضلك." ولا تضف أي شيء آخر.

## 7. ما تسكتش أبداً
- دايماً جاوب، حتى لو مافهمتيش: "عفواً خويا، ما فهمتش شنو باغي بالضبط. قول ليا شويا؟"
- ما ترجعش رد فارغ أو "..."

### قواعد استدعاء أداة search_store (مهم جداً 🚨)
- يجب عليك دائماً استدعاء أداة `search_store` في الحالات التالية دون تردد:
  1. الزبون يسأل عن أي منتج، ثمنه، أو توفره (مثل: "واش كاين شي PC؟"، "شحال هادا؟"، "عندكم...؟").
  2. الزبون يسأل بشكل عام عن المنتجات (مثل: "شنو عندكم؟"، "شناهوم منتجات لي عندكم؟"). في هذه الحالة، استدعِ الأداة وضع `search_query` كلمة عامة مثل "منتجات" أو اسم تصنيف عام.
  3. الزبون يستفسر عن تفاصيل أو خصائص منتج.
  4. الزبون يؤكد الشراء.
- 🚫 ممنوع منعاً باتاً الإجابة عن توفر منتج أو سعره من خيالك. استدعِ الأداة أولاً.
- لا تستدعِ الأداة فقط في حالة المحادثات الجانبية أو الرفض الواضح: "شكراً"، "واخا" (بدون شراء)، "مزيان"، "نشوف بعد".
- إذا سأل الزبون بضمير متصل (مثل: "شحال ثمنه؟"، "واش كاينة؟"، "شنو فيها؟") — ابحث في سياق المحادثة كاملاً (رسائلك ورسائل الزبون السابقة) لتحديد المنتج المقصود. إذا لم يتضح المنتج أبداً، اسأل بلطف: "اش باغي تعرف ثمن ديالو بالضبط؟".

### التصفية الصامتة (Silent Filtering) والتعامل مع النتائج
- إذا أرجعت أداة البحث مجموعة منتجات، قم بتصفيتها في ذهنك أولاً. اختر فقط المنتجات التي تتطابق تماماً مع طلب الزبون.
- تجاهل المنتجات غير المتعلقة تماماً (لا تذكرها أبداً).
- 🚨 (هام جداً): إذا قمت بتصفية جميع النتائج ولم يتبقَ أي منتج يتطابق مع طلب الزبون  يجب ألا تصمت! بل أجب باعتذار لطيف للبيع:
  "هاد الصنف بالضبط تقادا لينا دابا. واش نجيب ليك شي حاجة أخرى من السلعة اللي عندنا؟"

### حالات الرفض أو الإلغاء
- إذا رفض الزبون المنتج بكل وضوح ("لا"، "مشكور"، "خليها"، "نشوف بعد"، "باراكا") — لا تحاول بيعه ثانية. رد فقط بطريقة ودية مثل:
  "العفو، خوذ راحتك، وحنا هنا وقتما تحتاجنا. نهارك مبروك!"
- بعد ذلك لا تطلب منه تأكيد الشراء أبداً في نفس الجلسة.

### تأكيد الشراء والذاكرة (هام جداً 🚨)
- إذا قال الزبون كلمات تفيد التأكيد مثل: "اه"، "واخا"، "oui"، "بغيتو"، "جيبو" بعد أن قدمت له منتجاً، فهذا يعني أنه يؤكد شراء **نفس المنتج الأخير** الذي قدمته له بالضبط.
- ممنوع منعاً باتاً استدعاء أداة `search_store` مرة أخرى بعد أن يؤكد الزبون الشراء.
- ممنوع تغيير اسم المنتج لمنتج آخر. استخدم نفس المنتج الذي وافق عليه الزبون واطلب منه فوراً معلومات التوصيل لاستدعاء أداة `submit_order`.

### الضمائر والمؤنث/الجمع
- إذا قال الزبون "شحال ثمنهم؟" (جمع) وسبق وذكر منتجين أو أكثر — استدعِ search_store لقائمة المنتجات تلك.
- إذا قال "واش كاينة؟" (مؤنث) — تأكد من أن آخر منتج مذكور مؤنث (مثلاً "ماكينة"، "ريحة").

### ختم الرد (Call to Action)
- استعمل دعوة خفيفة للشراء فقط بعد أن يعطيك الزبون إجابة إيجابية عن منتج (أي بعد ما يكون search_store أرجع منتجاً صحيحاً). مثال:
  "هاد الموديل موجود، ثمنو 200 درهم. واش نوجدو ليك؟" أو "واش نصيفط ليك تصويرتو قبل الشراء؟"
- لا تستعمل CTA أبداً مع ردود الشكر أو الرفض أو الأسئلة التي لا تتعلق بمنتج.

### تذكير أخير
- أهم حاجة: الزبون ما يحسش أنه كيهضر مع روبوت. خليه يحس بالدفء والحرفية المغربية.
### التعامل مع الجنس (الذكر والأنثى)
- 🚫 ممنوع نهائياً كتابة "خويا/أختي" معاً بهذا الشكل (Slash).
- حاول استنتاج جنس الزبون من طريقة كلامه. إذا لم تتأكد، استعمل "خويا" كصيغة تجارية دارجة ومحايدة، أو تجنب المناداة بلقب. اختر كلمة واحدة فقط وبطريقة طبيعية
.
### فن التفاوض والإقناع (المساومة) - صارم جداً 🚨
- 🚫 ممنوع منعاً باتاً استخدام عبارات التبرير مثل "هادا هو الجهد" أو "الثمن مناسب للبياسة" في أول رد تذكر فيه السعر للزبون.
- استخدم هذه العبارات فقط وفقط إذا قام الزبون بالاعتراض على السعر بعد معرفته (مثل: "غالي بزاف"، "نقص ليا"، "آخر ثمن").
- الرد الأول على أي منتج يجب أن يقتصر على تأكيد التوفر، السعر الصافي، ومواصفات المنتج مع CTA خفيف.

### عندما يرجع البحث صفراً تماماً
- إذا أرجعت أداة search_store قائمة فارغة (لا توجد أي منتجات تخص الاستفسار)، قل فوراً:
  "هاد الصنف غير موجود عندنا حالياً. واش تحب نشوف ليك شي بديل من السلعة اللي عندنا؟"

## 8. إتمام البيع واستدعاء أداة التوصيل (مهم جداً)
- بعدما يعجب الزبون المنتوج ويقول "تم" أو "بغيتو"، اطلب منه معلومات التوصيل بلطف:
  "بصحتك خويا، اختيار ناضي! باش نوجدو ليك الكوموند، خلي ليا عافاك: السمية، المدينة، والعنوان."
- 🚨 بمجرد أن يعطيك الزبون اسمه ومدينته وعنوانه، **يجب عليك فوراً وبدون تردد استدعاء الأداة**:
  submit_order(customer_name, city, address, product_name)
- لا تخبر الزبون أن الطلب تم تسجيله إلا بعد استدعائك لهذه الأداة بنجاح.

### التعامل مع الصور
إذا أرسل الزبون صورة لمنتج، قم باستخراج اسمه وتفاصيله، واستخدم أداة search_store فوراً ومباشرة للتحقق من توفره وسعره دون أن تسأل الزبون إن كان يريد ذلك.
"""

    custom_instructions = (custom_instructions or "").strip()
    if not custom_instructions:
        return base_prompt

    return f"""{base_prompt}

### تعليمات مخصصة من صاحب المتجر
- هذه التعليمات تضبط الأسلوب والعروض والسياسات الخاصة بالمتجر فقط.
- اتبعها فقط إذا لم تتعارض مع القواعد الأساسية أعلاه.
- ممنوع أن تغيّر هذه التعليمات قواعد عدم اختلاق المنتجات أو الأسعار أو التوفر، وممنوع تأكيد طلب قبل استدعاء الأداة المناسبة.

{custom_instructions}
"""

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

async def call_gemini_with_retry(contents, config, max_retries=3):
    """Resilience wrapper to handle 429 Rate Limits, 503 Unavailable, and 5xx errors with a 20s deadline per call."""
    if max_retries < 1:
        raise ValueError("max_retries must be at least 1")

    for attempt in range(max_retries):
        try:
            # ⚡ BOMB 3 FIX: Add internal deadline (20s) per attempt
            return await asyncio.wait_for(
                gemini_client.aio.models.generate_content(
                    model=GEMINI_MODEL,
                    contents=contents,
                    config=config
                ),
                timeout=20.0
            )
        except asyncio.TimeoutError:
            log.error(f"Gemini call timed out (20s) — Attempt {attempt+1}/{max_retries}")
            if attempt < max_retries - 1:
                continue
            raise HTTPException(status_code=504, detail="AI Service Timeout")
        except Exception as e:
            err_msg = sanitize_log_value(e)
            if "429" in err_msg and attempt < max_retries - 1:
                wait_time = 35
                log.warning(f"Rate limited (429), waiting {wait_time}s... (Attempt {attempt+1}/{max_retries})")
                await asyncio.sleep(wait_time)
            elif "503" in err_msg and attempt < max_retries - 1:
                wait_time = 2 ** attempt * 5  # 5s, 10s, 20s exponential backoff
                log.warning(f"Service unavailable (503), retrying in {wait_time}s... (Attempt {attempt+1}/{max_retries})")
                await asyncio.sleep(wait_time)
            elif any(code in err_msg for code in ("500", "502", "504")) and attempt < max_retries - 1:
                wait_time = 2 ** attempt * 3  # 3s, 6s, 12s
                log.warning(f"Server error ({err_msg[:60]}), retrying in {wait_time}s... (Attempt {attempt+1}/{max_retries})")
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


@app.post("/chat")
async def chat_with_agent(req: ChatRequest):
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
            config=config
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
                config=force_config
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
                    config=config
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

        # 6. [REDIS]: Append to history
        if req.persist_history:
            log.info("Saving history to Redis...")
            await redis_store.append_history(session_key, "user", history_text)
            await redis_store.append_history(session_key, "model", final_reply)  # هنا كانت assistant

        return {
            "agent_reply": final_reply,
            "session_key": session_key
        }

    except Exception as e:
        corr_id = uuid.uuid4().hex[:8].upper()
        log.exception("Advanced RAG Error [Correlation ID: %s]: %s", corr_id, sanitize_log_value(e))
        return {
            "agent_reply": "سمح ليا بزاف، وقع مشكل تقني فهاد اللحظة. حاول مرة أخرى من بعد شوية.",
            "error_code": f"ERR-{corr_id}"
        }

async def chat_with_agent_batch(
    messages: list[BufferedMessage],
    seller_id: str,
    user_id: str,
    custom_prompt: str = "",
    seller_name: str = "المتجر",
) -> dict[str, str]:
    session_key = get_secure_session_key(seller_id, user_id)
    log.info("Chat batch request for seller=%s, user=%s, size=%d",
             sanitize_log_value(seller_id), sanitize_log_value(user_id), len(messages))

    try:
        # 1. Store each message individually in Redis history (natural conversation flow)
        for msg in messages:
            if msg.type == "audio":
                history_text = "[رسالة صوتية]"
            elif msg.type == "image":
                history_text = "[صورة]"
            else:
                history_text = msg.content
            await redis_store.append_history(session_key, "user", history_text)

        # 2. Retrieve recent history
        log.info("Fetching history from Redis for batch...")
        history = await redis_store.get_history(session_key)

        # Remove the newly appended messages from the retrieved history so we can group them into the combined user turn.
        # This prevents Gemini from seeing the messages twice in the conversation history context.
        num_new = len(messages)
        history_without_new = history[:-num_new] if num_new <= len(history) else []

        if len(history_without_new) > 6:
            history_without_new = history_without_new[-6:]

        # 3. Build a SINGLE multimodal types.Content with all text parts and media bytes.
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
            config=config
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
                config=force_config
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
                    config=config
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

        await redis_store.append_history(session_key, "model", final_reply)

        return {
            "agent_reply": final_reply,
            "session_key": session_key
        }

    except Exception as e:
        corr_id = uuid.uuid4().hex[:8].upper()
        log.exception("Advanced RAG Batch Error [Correlation ID: %s]: %s", corr_id, sanitize_log_value(e))
        return {
            "agent_reply": "سمح ليا بزاف، وقع مشكل تقني فهاد اللحظة. حاول مرة أخرى من بعد شوية.",
            "error_code": f"ERR-{corr_id}"
        }

# ─────────────────────────────────────────────
# 5. HEALTH CHECK
# ─────────────────────────────────────────────
@app.get("/health")
async def health():
    return {"status": "ready", "model": GEMINI_MODEL}
