# SmartTijara
Omnichannel AI Sales Agent for E-commerce (WhatsApp &amp; Web)

## Evolution API → webhook (gateway)

Point Evolution at the gateway URL for each WhatsApp instance. The path includes
your seller UUID. Send `EVOLUTION_WEBHOOK_SECRET` in the
`X-Smarttijara-Webhook-Secret` outbound header, configured through
`webhook.headers`; keep credentials out of the webhook URL.

### Configure `/webhook/set/{instance}`

- Evolution URL on the host: `http://localhost:8082`.
- Request header: `apikey: <EVOLUTION_API_KEY>`.
- Use the nested `webhook` body below, as used by SmartTijara's automatic
  provisioning integration.
- Inside Docker, use `api-gateway` as the gateway hostname; from a host process,
  use the gateway's reachable address.

**Nested body with outbound authentication header**

Evolution accepts a nested `webhook` object that includes `headers`. The gateway verifies that header against `EVOLUTION_WEBHOOK_SECRET`:

```bash
curl -sS -X POST "http://localhost:8082/webhook/set/smarttijara-00000000-0000-4000-8000-000000000001" \
  -H "apikey: YOUR_EVOLUTION_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "webhook": {
      "enabled": true,
      "url": "http://api-gateway:8080/api/chat/webhook/00000000-0000-4000-8000-000000000001",
      "byEvents": false,
      "base64": false,
      "events": ["MESSAGES_UPSERT"],
      "headers": {
        "X-Smarttijara-Webhook-Secret": "PASTE_EVOLUTION_WEBHOOK_SECRET"
      }
    }
  }'
```

**Auto-registration (recommended on provision)**

After creating or binding a WhatsApp instance, the gateway can call Evolution’s `/webhook/set` for you (nested body + headers above). Enable with `smarttijara.evolution.webhook-gateway.auto-register-on-instance-provision` (default `true`; override with env `SMARTTIJARA_EVOLUTION_AUTO_WEBHOOK`). Point `SMARTTIJARA_GATEWAY_WEBHOOK_URL` at whatever base URL Evolution must use to reach the gateway (default inside Compose: `http://api-gateway:8080`). For already-running instances created before this feature, trigger provisioning again once or apply the nested `curl` manually.

Legacy `webhook_secret` query authentication remains accepted for existing integrations. Migrate those instances to the header configuration above; URLs can be recorded by proxies and provider tooling.

### Résumé (FR / الدارجة)

Utilisez `webhook.headers` pour envoyer `X-Smarttijara-Webhook-Secret`, ou laissez
le gateway enregistrer le webhook pendant le provisioning. Ne mettez pas le
secret dans l'URL. خدمو بالهيدر ولا خليو الـ Gateway يدير التسجيل أوتوماتيك.

## Docker deployment and CI

The default stack runs the core application and Evolution. Enable the `crawl`
and `observability` profiles when those integrations are needed. Configuration,
secret generation, production cookie settings, and the isolated CI smoke stack
are documented in [Docker deployment](docs/docker-deployment.md).
