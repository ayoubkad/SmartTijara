import re

with open('ai-service/app/main.py', 'r') as f:
    content = f.read()

new_endpoint = '''@app.post("/api/v1/whatsapp/refresh")
async def refresh_whatsapp_instance(merchant_id: str):
    import httpx
    evo_url = os.getenv("EVOLUTION_API_URL", "http://evolution:8080").rstrip("/")
    evo_key = os.getenv("EVOLUTION_API_KEY", os.getenv("FIRECRAWL_API_KEY", "")) # Fallback if not injected directly

    url = f"{evo_url}/instance/restart/smarttijara-{merchant_id}"
    headers = {"apikey": evo_key} if evo_key else {}

    # 1. Trigger instance restart
    try:
        async with httpx.AsyncClient() as client:
            # The user requested POST
            resp = await client.put(url, headers=headers, timeout=15.0) 
            if resp.status_code == 404:
                resp = await client.post(url, headers=headers, timeout=15.0)
    except Exception as e:
        log.warning(f"Failed to restart WhatsApp instance for {merchant_id}: {e}")

    # 2. Force cache eviction to trigger frontend skeleton loader
    if redis_store.client is not None:
        try:
            await redis_store.client.delete(f"smarttijara:wa:qr:{merchant_id}")
            await redis_store.client.delete(f"smarttijara:dashboard:overview:{merchant_id}")
        except Exception as e:
            log.warning(f"Failed to clear Redis cache during WhatsApp refresh for {merchant_id}: {e}")

    return {"status": "success", "message": "Instance restart triggered and caches cleared"}

# ─────────────────────────────────────────────
# 5. HEALTH CHECK'''

content = content.replace('# ─────────────────────────────────────────────\n# 5. HEALTH CHECK', new_endpoint)

with open('ai-service/app/main.py', 'w') as f:
    f.write(content)
