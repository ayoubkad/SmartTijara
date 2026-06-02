import re
with open("ai-service/app/main.py", "r") as f:
    text = f.read()
# 1. Location 1413 (root_cm)
text = re.sub(
    r'root_cm = langfuse\.start_as_current_observation\(\s*as_type="span",\s*name="api\.chat",\s*session_id=session_key,\s*user_id=safe_user_id\(req\.user_id\),\s*metadata=\{[^}]+\},\s*input=\{[^}]+\},\s*\*\*trace_kwargs,\s*\)',
    r'''root_cm = langfuse.start_as_current_trace(
            name="api.chat",
            session_id=session_key,
            user_id=safe_user_id(req.user_id),
            tags=[req.seller_id, "production"]
        )''',
    text,
    count=1
)
# 2. Location 982 (observation_cm / llm.call_with_retry)
text = re.sub(
    r'observation_cm = langfuse\.start_as_current_observation\(\s*as_type="span",\s*name="llm\.call_with_retry",',
    r'observation_cm = langfuse.start_as_current_span(\n            name="llm.call_with_retry",',
    text,
)
# 3. Location 1014 (attempt_cm / gemini.generate_content)
text = re.sub(
    r'attempt_cm = langfuse\.start_as_current_observation\(\s*as_type="generation",\s*name="gemini\.generate_content",',
    r'attempt_cm = langfuse.start_as_current_span(\n                    name="gemini.generate_content",',
    text,
)
# 4. Location 1720 (return langfuse)
text = re.sub(
    r'return langfuse\.start_as_current_observation\(\s*as_type="span",\s*name=name,',
    r'return langfuse.start_as_current_span(\n        name=name,',
    text,
)
with open("ai-service/app/main.py", "w") as f:
    f.write(text)
print("Applied 4 replacements.")
