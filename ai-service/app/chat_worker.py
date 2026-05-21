from __future__ import annotations
import asyncio
import logging
import os
import traceback
import base64
import hashlib
import json
import httpx
from datetime import datetime, timezone
from typing import List, Dict, Tuple

import redis.asyncio as aioredis

log = logging.getLogger(__name__)

STREAM_KEY = os.getenv("CHAT_STREAM_KEY", "chat:events")
DEAD_LETTER_KEY = os.getenv("CHAT_DEAD_KEY", "chat:dead")
GROUP_NAME = os.getenv("CHAT_GROUP", "chat-group")
CONSUMER_NAME = os.getenv("CHAT_CONSUMER", f"fastapi-chat-worker-{os.getpid()}")
BATCH_SIZE = int(os.getenv("CHAT_BATCH_SIZE", "10"))
MAX_RETRIES = 3

ESCALATION_KEYWORDS = (
    "بغيت نهضر", "عيطو ليا", "مشكل", "غلط", "ما خدمتش", "إرجاع",
)
HOT_LEAD_KEYWORDS = (
    "شحال", "الثمن", "التوصيل", "كيفاش ندفع", "واش كاين", "بغيت نشري",
)


def classify_message(message: str) -> str:
    if not message:
        return "AI_HANDLING"
    if any(keyword in message for keyword in ESCALATION_KEYWORDS):
        return "REQUIRES_ATTENTION"
    if any(keyword in message for keyword in HOT_LEAD_KEYWORDS):
        return "HOT_LEAD"
    return "AI_HANDLING"


def priority_delta(status: str) -> int:
    if status == "REQUIRES_ATTENTION":
        return 50
    if status == "HOT_LEAD":
        return 20
    return 0


class ChatWorker:
    def __init__(self):
        self.redis = aioredis.from_url(
            os.getenv("REDIS_URL", "redis://localhost:6379"),
            decode_responses=True
        )
        self._running = False
        self._task = None
        self.consecutive_failures = 0

    async def setup(self):
        try:
            await self.redis.xgroup_create(STREAM_KEY, GROUP_NAME, id="0", mkstream=True)
            log.info(f"Created Redis Stream consumer group: {GROUP_NAME} on {STREAM_KEY}")
        except Exception as e:
            if "BUSYGROUP" in str(e):
                log.info(f"Redis Stream consumer group {GROUP_NAME} already exists.")
            else:
                log.error(f"Failed to setup Redis Stream group: {e}")

    async def start(self):
        self._running = True
        self._task = asyncio.create_task(self._loop())
        log.info(f"Chat worker started: {CONSUMER_NAME}")

    async def stop(self):
        self._running = False
        if self._task:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
        await self.redis.close()
        log.info("Chat worker stopped.")

    async def _loop(self):
        while self._running:
            if self.consecutive_failures >= 3:
                log.critical("Circuit breaker triggered: >= 3 consecutive failures. Backing off for 30 seconds.")
                await asyncio.sleep(30)
                
            try:
                # 1. PENDING
                pending = await self.redis.xreadgroup(
                    GROUP_NAME, CONSUMER_NAME, {STREAM_KEY: "0"},
                    count=BATCH_SIZE, block=1000
                )
                if pending:
                    for _stream, messages in pending:
                        await self._process_messages(messages)

                # 2. NEW
                response = await self.redis.xreadgroup(
                    GROUP_NAME, CONSUMER_NAME, {STREAM_KEY: ">"},
                    count=BATCH_SIZE, block=5000
                )

                if not response:
                    continue

                for _stream, messages in response:
                    await self._process_messages(messages)

            except Exception as e:
                log.error(f"Error in chat worker loop: {e}")
                self.consecutive_failures += 1
                await asyncio.sleep(5)

    async def _process_messages(self, messages: List[Tuple[str, Dict[str, str]]]):
        success_count = 0
        for msg_id, data in messages:
            try:
                await self._process_single_message(msg_id, data)
                success_count += 1
            except Exception as e:
                log.error(f"Error processing chat message {msg_id}: {e}")
                await self._handle_failure(msg_id, data, str(e))
                
        if success_count > 0:
            self.consecutive_failures = 0

    async def _process_single_message(self, msg_id: str, data: Dict[str, str]):
        seller_id = data.get("sellerId")
        sender_phone = data.get("senderPhone")
        message_type = data.get("messageType", "text")
        message_text = data.get("messageText", "")

        if not seller_id or not sender_phone:
            log.warning(f"Invalid chat message msg_id={msg_id}, missing fields.")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        if message_type == "text" and not message_text:
            log.warning(f"Text message without text msg_id={msg_id}")
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        message_id = data.get("messageId")
        if message_id:
            dedup_key = f"chat:processed:{message_id}"
            try:
                # Set key with a 1-hour expiration, only if it doesn't exist
                acquired = await self.redis.set(dedup_key, "1", ex=3600, nx=True)
                if not acquired:
                    log.info(f"Duplicate WhatsApp message detected: messageId={message_id}. Performing instant ACK and skipping.")
                    await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                    return
            except Exception as e:
                # Fallback: if Redis fails, proceed with processing the message
                log.error(f"Redis error during deduplication check for messageId={message_id}: {e}. Falling back to processing.")

        last_message = data.get("lastMessage") or self._last_message_for(message_type, message_text)
        conversation_status = data.get("conversationStatus") or classify_message(message_text)
        conversation = await self._upsert_conversation(
            seller_id=seller_id,
            sender_phone=sender_phone,
            customer_name=data.get("customerName") or None,
            last_message=last_message,
            status=conversation_status,
            delta=priority_delta(conversation_status),
        )

        if conversation.get("status") == "HUMAN_TAKEN":
            log.info(f"Conversation is HUMAN_TAKEN; ACKing without AI call messageId={msg_id}")
            await self._append_customer_history(seller_id, sender_phone, last_message)
            await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            return

        # 1. Call AI Chat Logic directly to avoid local HTTP networking issues
        from app.main import chat_with_agent, ChatRequest, download_media_from_evolution

        audio_base64 = None
        audio_mimetype = None
        image_base64 = None
        image_mimetype = None

        if message_type in {"audio", "image"}:
            media_key = data.get("mediaKey")
            message_json = data.get("messageJson", "")
            if not media_key:
                log.warning(f"{message_type.title()} message without mediaKey msg_id={msg_id}")
                await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                return
            if not message_json:
                log.warning(f"{message_type.title()} message without messageJson msg_id={msg_id} — cannot download from Evolution")
                await self._send_fallback_reply(seller_id, sender_phone, message_type)
                await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                return

            try:
                log.info(f"Downloading {message_type} for messageId={msg_id} mediaKey={media_key}")
                media_bytes, media_mimetype = await download_media_from_evolution(seller_id, message_json)
                if media_mimetype == "application/octet-stream":
                    media_mimetype = data.get("mimetype") or media_mimetype
                if message_type == "audio":
                    audio_base64 = base64.b64encode(media_bytes).decode("utf-8")
                    audio_mimetype = media_mimetype or "audio/ogg; codecs=opus"
                else:
                    image_base64 = base64.b64encode(media_bytes).decode("utf-8")
                    image_mimetype = media_mimetype or "image/jpeg"
                log.info(f"{message_type.title()} downloaded: {len(media_bytes)} bytes, mimetype={media_mimetype}")
            except Exception as e:
                log.error(f"Failed to download {message_type} for msg_id={msg_id}: {e}")
                await self._send_fallback_reply(seller_id, sender_phone, message_type)
                await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                return

        log.info(f"Calling internal AI chat logic for messageId={msg_id} type={message_type}")
        custom_prompt = await self._fetch_custom_prompt(seller_id)
        chat_req = ChatRequest(
            seller_id=seller_id,
            user_id=sender_phone,
            message=message_text,
            custom_prompt=custom_prompt,
            audio_base64=audio_base64,
            audio_mimetype=audio_mimetype,
            image_base64=image_base64,
            image_mimetype=image_mimetype,
        )

        try:
            ai_data = await chat_with_agent(chat_req)
            agent_reply = ai_data.get("agent_reply")

            if not agent_reply:
                raise Exception("Empty reply from AI service")
        except Exception as e:
            log.error(f"AI Chat Logic failed: {e}")
            raise

        # 2. Call Spring Boot to send reply
        spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
        reply_payload = {
            "sellerId": seller_id,
            "phone": sender_phone,
            "agentReply": agent_reply
        }
        
        log.info(f"Sending reply to Spring Boot for messageId={msg_id}")
        async with httpx.AsyncClient() as client:
            sb_resp = await client.post(spring_boot_url, json=reply_payload, timeout=15.0)
            sb_resp.raise_for_status()

        # 3. ACK
        await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
        log.info(f"Successfully processed and ACKed chat messageId={msg_id}")

    async def _handle_failure(self, msg_id: str, data: Dict[str, str], error_msg: str):
        try:
            message_id = data.get("messageId")
            if message_id:
                dedup_key = f"chat:processed:{message_id}"
                try:
                    await self.redis.delete(dedup_key)
                    log.info(f"Cleared dedup key {dedup_key} due to failure, allowing retry.")
                except Exception as re:
                    log.error(f"Failed to delete dedup key {dedup_key} on failure: {re}")

            retries = int(data.get("retries", 0))

            if retries >= MAX_RETRIES:
                log.error(f"FATAL: Chat message {msg_id} reached MAX_RETRIES. Moving to DLQ.")
                dlq_payload = {
                    **data,
                    "original_id": msg_id,
                    "final_error": error_msg,
                    "failed_at": str(asyncio.get_event_loop().time())
                }
                await self.redis.xadd(DEAD_LETTER_KEY, dlq_payload)
                await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
            else:
                log.info(f"Retrying chat message {msg_id} (attempt {retries + 1}/{MAX_RETRIES})")
                new_payload = {**data, "retries": str(retries + 1)}
                await self.redis.xadd(STREAM_KEY, new_payload)
                await self.redis.xack(STREAM_KEY, GROUP_NAME, msg_id)
                
        except Exception as e:
            log.error(f"Critical error in failure handler for chat {msg_id}: {e}")
            traceback.print_exc()

    async def _send_fallback_reply(self, seller_id: str, sender_phone: str, message_type: str = "audio"):
        """Send a graceful fallback message when media processing fails."""
        spring_boot_url = f"{self._gateway_base_url()}/api/internal/chat/send-reply"
        fallback_text = (
            "سمح ليا خويا، ما قدرتش نشوف الصورة ديالك مزيان. تقدر تكتب ليا شنو بغيتي نعاونك فيه؟"
            if message_type == "image"
            else "سمح ليا خويا، ما قدرتش نسمع الرسالة الصوتية ديالك مزيان. تقدر تكتب ليا الرسالة ديالك؟"
        )
        reply_payload = {
            "sellerId": seller_id,
            "phone": sender_phone,
            "agentReply": fallback_text
        }
        try:
            async with httpx.AsyncClient() as client:
                await client.post(spring_boot_url, json=reply_payload, timeout=15.0)
        except Exception as e:
            log.error(f"Failed to send fallback reply: {e}")

    async def _upsert_conversation(
            self,
            seller_id: str,
            sender_phone: str,
            customer_name: str | None,
            last_message: str,
            status: str,
            delta: int,
    ) -> Dict[str, str]:
        upsert_url = f"{self._gateway_base_url()}/api/internal/conversations/upsert"
        payload = {
            "sellerId": seller_id,
            "customerPhone": sender_phone,
            "customerName": customer_name,
            "lastMessage": last_message,
            "lastMessageRole": "CUSTOMER",
            "status": status,
            "priorityDelta": delta,
        }
        async with httpx.AsyncClient() as client:
            response = await client.put(upsert_url, json=payload, timeout=10.0)
            response.raise_for_status()
            return response.json()

    async def _append_customer_history(self, seller_id: str, sender_phone: str, content: str):
        if not content:
            return
        session_key = hashlib.sha256(f"{seller_id}||{sender_phone}".encode()).hexdigest()
        redis_key = f"session:{session_key}"
        payload = json.dumps({
            "role": "user",
            "content": content,
            "createdAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        }, ensure_ascii=False)
        async with self.redis.pipeline(transaction=True) as pipe:
            pipe.rpush(redis_key, payload)
            pipe.expire(redis_key, 86400)
            await pipe.execute()

    @staticmethod
    def _last_message_for(message_type: str, message_text: str) -> str:
        if message_type == "image":
            return "Image message"
        if message_type == "audio":
            return "Audio message"
        return message_text or ""

    async def _fetch_custom_prompt(self, seller_id: str) -> str:
        prompt_url = f"{self._gateway_base_url()}/api/internal/seller/{seller_id}/prompt"
        try:
            async with httpx.AsyncClient() as client:
                response = await client.get(prompt_url, timeout=5.0)
                response.raise_for_status()
                data = response.json()
        except Exception as e:
            log.warning(f"Could not fetch custom prompt for seller={seller_id}: {e}")
            return ""

        custom_prompt = data.get("customPrompt", "")
        return custom_prompt if isinstance(custom_prompt, str) else ""

    @staticmethod
    def _gateway_base_url() -> str:
        gateway_url = os.getenv("GATEWAY_INTERNAL_URL", "http://api-gateway:8080").rstrip("/")
        for suffix in ("/api/internal/chat/send-reply", "/api/internal/chat/get-media"):
            if gateway_url.endswith(suffix):
                return gateway_url[:-len(suffix)]
        return gateway_url

chat_worker = ChatWorker()
