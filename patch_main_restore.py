import re
with open("ai-service/app/main.py", "r") as f:
    text = f.read()
text = text.replace(
"""        # 🟢 الصّياغة القانونية والآمنة ف الـ Langfuse SDK v4 للـ Root Traces
        root_cm = langfuse.start_as_current_trace(
            name="api.chat",
            session_id=session_key,              # حقن الـ Session ID ف المكان الصّحيح د الـ Trace
            user_id=safe_user_id(req.user_id),   # الـ Hashing المأمن لـ نمرة الواتساب د الكليان
            tags=[req.seller_id, "production"]   # الـ Tenant Isolation د التاجر
        )""",
"""        root_cm = langfuse.start_as_current_observation(
            as_type="span",
            name="api.chat",
            session_id=session_key,
            user_id=safe_user_id(req.user_id),
            metadata={
                "seller": safe_seller_id(req.seller_id),
                "endpoint": "/chat",
                "has_audio": bool(req.audio_base64),
                "has_image": bool(req.image_base64),
                "persist_history": bool(req.persist_history),
            },
            input={"message_len": len(req.message or "")},
            **trace_kwargs,
        )""")
with open("ai-service/app/main.py", "w") as f:
    f.write(text)
print("Restored.")
