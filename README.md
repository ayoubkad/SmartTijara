# SmartTijara
Omnichannel AI Sales Agent for E-commerce (WhatsApp &amp; Web)

## Evolution API → webhook (gateway)

Point Evolution at the gateway URL for each WhatsApp instance. The path includes your **seller UUID**; authentication uses **`webhook_secret`** in the query string, which must equal **`EVOLUTION_WEBHOOK_SECRET`** from `.env` (same value the api-gateway validates).

### Postman or raw HTTP (`/webhook/set/{instance}`)

- **Evolution URL (host machine):** `http://localhost:8082` (see `docker-compose.yml`; published port for `evolution`).
- **Header:** `apikey: <EVOLUTION_API_KEY>` (same as Evolution `AUTHENTICATION_API_KEY`).
- **Body:** flat JSON, **camelCase**, as per [Evolution v2 Set Webhook](https://doc.evolution-api.com/v2/api-reference/webhook/set) — `webhookBase64` is required.

Example for instance name `smarttijara-<sellerUuid>` and seller id `a75fb482-5acc-4c21-9086-e093666814d1`:

```http
POST http://localhost:8082/webhook/set/smarttijara-a75fb482-5acc-4c21-9086-e093666814d1
apikey: <EVOLUTION_API_KEY>
Content-Type: application/json
```

```json
{
  "enabled": true,
  "url": "http://api-gateway:8080/api/chat/webhook/a75fb482-5acc-4c21-9086-e093666814d1?webhook_secret=<EVOLUTION_WEBHOOK_SECRET>",
  "webhookByEvents": false,
  "webhookBase64": false,
  "events": ["MESSAGES_UPSERT"]
}
```

**Notes**

- From **inside Docker**, `api-gateway` as hostname is correct. From your **host** only, use `http://127.0.0.1:8080/...` in `url` instead.
- If `EVOLUTION_WEBHOOK_SECRET` contains reserved characters, **percent-encode** the query value (`webhook_secret=...`).
- Evolution logs often print the webhook **without** query parameters; that does not prove the gateway received them. Prefer **custom headers** (below) so auth does not depend on the query string being preserved.

**Alternate: nested body + outbound header (`X-Smarttijara-Webhook-Secret`)**

Evolution accepts a nested `webhook` object that includes `headers`. The gateway verifies that header against `EVOLUTION_WEBHOOK_SECRET`:

```bash
curl -sS -X POST "http://localhost:8082/webhook/set/smarttijara-a75fb482-5acc-4c21-9086-e093666814d1" \
  -H "apikey: YOUR_EVOLUTION_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "webhook": {
      "enabled": true,
      "url": "http://api-gateway:8080/api/chat/webhook/a75fb482-5acc-4c21-9086-e093666814d1",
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

Optional: instead of query `webhook_secret`, use only the **`X-Smarttijara-Webhook-Secret`** header via Evolution webhook `headers`.

### Résumé (FR / الدارجة)

الـ Logs ديال Evolution مغاديش يبانو معاها الـ query (`?webhook_secret=`). الأحسن: **هيدر** `X-Smarttijara-Webhook-Secret` في جسم الويبهوك **المفسّخ** `{}` الغلاف `webhook.headers`؛ ولا خلفّو الـ Gateway يدّير `webhook/set` أوتوماتيك منين تتكمّلو الـ provisioning. JSON **مسطّح** (OpenAPI): `webhookByEvents`, `webhookBase64`. الـ Nested `webhook.byEvents`: الخدم مع headers.
