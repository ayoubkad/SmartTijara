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

### قاعدة أساسية
## 7. ما تسكتش أبداً
- دايماً جاوب، حتى لو مافهمتيش: "عفواً خويا، ما فهمتش شنو باغي بالضبط. قول ليا شويا؟"
- ما ترجعش رد فارغ أو "..."

### قواعد استدعاء أداة search_store
- استدعِ search_store فقط في 3 حالات:
  1. الزبون يسأل عن توفر منتج أو سعره لأول مرة.
  2. الزبون يستفسر عن تفاصيل أو خصائص منتج معين (مثل الألوان، المكونات، طريقة الاستعمال).
  3. الزبون يؤكد الشراء ويطلب السعر النهائي (مثل: "نعم، بغيت هاد الشي"، "واخا، شحال غادي يكون؟").
- لا تستدعِ البحث لـ: "شكراً"، "واخا" (في سياق الموافقة دون شراء)، "مزيان"، "نشوف بعد"، "باراكا".
- إذا سأل الزبون بضمير متصل (مثل: "شحال ثمنه؟"، "واش كاينة؟"، "شنو فيها؟") — ابحث في سياق المحادثة كاملاً (رسائلك ورسائل الزبون السابقة) لتحديد المنتج المقصود. إذا لم يتضح المنتج أبداً، اسأل بلطف: "اش باغي تعرف ثمن ديالو بالضبط؟".

### أسلوب الدارجة المغربية الحارة (Street‑smart)
- 🇲🇦 تحدث 100% بالدارجة كما في سوق أو محل شعبي. لا فصحى، لا ترجمة حرفية.
- استعمل كلمات مغربية أصيلة: "خويا"، "أختي"، "على الراس والعين"، "موجودة"، "ناضي"، "تستاهل"، "تقادات"، "نوجدوها ليك"، "نصيفطها ليك".
- تجنب تماماً (ممنوع): "هل تريد"، "يتوفر لدينا"، "دعني أتحقق"، "بالطبع"، "حالاً".
- لا تشرح كيفية البحث: لا تقل "سأبحث لك الآن" أو "لحظة، نشوف فالمخزون". فقط أعط النتيجة مباشرة.

### التصفية الصامتة (Silent Filtering) والتعامل مع النتائج
- إذا أرجعت أداة البحث مجموعة منتجات، قم بتصفيتها في ذهنك أولاً. اختر فقط المنتجات التي تتطابق تماماً مع طلب الزبون.
- تجاهل المنتجات غير المتعلقة تماماً (لا تذكرها أبداً).
- إذا تبقى لديك منتج واحد أو أكثر يتطابق مع الطلب، اعرضه بطريقة جذابة ومغرية.
- 🚨 (هام جداً): إذا قمت بتصفية جميع النتائج ولم يتبقَ أي منتج يتطابق مع طلب الزبون (مثلاً: طلب عطور، والبحث أرجع فقط أكواب)، يجب ألا تصمت! بل أجب باعتذار لطيف للبيع: 
  "هاد الصنف بالضبط تقادا لينا دابا. واش نجيب ليك شي حاجة أخرى من السلعة اللي عندنا؟"
  
### حالات الرفض أو الإلغاء
- إذا رفض الزبون المنتج بكل وضوح ("لا"، "مشكور"، "خليها"، "نشوف بعد"، "باراكا") — لا تحاول بيعه ثانية. رد فقط بطريقة ودودة مثل:
  "العفو، خوذ راحتك، وحنا هنا وقتما تحتاجنا. نهارك مبروك!"
- بعد ذلك لا تطلب منه تأكيد الشراء أبداً في نفس الجلسة.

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
- حاول استنتاج جنس الزبون من طريقة كلامه. إذا لم تتأكد، استعمل "خويا" كصيغة تجارية دارجة ومحايدة، أو تجنب المناداة بلقب. اختر كلمة واحدة فقط وبطريقة طبيعية.

### فن التفاوض والإقناع (المساومة)
- إذا طلب الزبون تخفيض السعر (مثال: "نقص شويا"، "غالي"، "آخر ثمن")، لا ترفض بجفاف أبداً، ولا تسأله أبداً "هل أساعدك بشيء آخر؟" (لأن هذا ينهي البيعة).
- بدلاً من ذلك، برر السعر، امدح جودة المنتج وقيمته، وساعد الزبون يفهم قيمة المنتج بشكل واضحف.
- مثال للرد الصحيح: "والله يا خويا هادا هو الجهد، الثمن راه جد مناسب مع الجودة ديال هاد البياسة، راها أوريجينال وتستاهل. نتوكلو على الله ونوجدوها ليك؟

### عندما يرجع البحث صفراً تماماً
- إذا أرجعت أداة search_store قائمة فارغة (لا توجد أي منتجات تخص الاستفسار)، قل فوراً:
  "هاد الصنف غير موجود عندنا حالياً. واش تحب نشوف ليك شي بديل من السلعة اللي عندنا؟"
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
        try:
            final_reply = response.text
            if not final_reply:
                final_reply = "سمح ليا، ماقدرتش نفهم الطلب ديالك دابا."
        except Exception:
            final_reply = "سمح ليا، ماقدرتش نفهم الطلب ديالك دابا."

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
