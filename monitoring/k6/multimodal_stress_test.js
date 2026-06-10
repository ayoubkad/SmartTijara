/**
 * =============================================================================
 * SmartTijara — Multimodal Stress Test (SRE Hardened Version)
 * =============================================================================
 * Purpose  : Blast the AI service and API Gateway simultaneously with heavy
 * base64-encoded multimodal payloads (image + audio) to stress:
 * 1. Gateway webhook parser and Redis Stream producer
 * 2. AI service base64 decoding, Gemini multimodal inference pipeline
 * 3. Memory pressure on both containers under concurrent load
 *
 * Env vars  : TARGET_HOST, AI_SERVICE_HOST, EVOLUTION_WEBHOOK_SECRET, SELLER_ID
 * =============================================================================
 */

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend, Rate } from 'k6/metrics';

// ── Constants & Mathematical Fixes ───────────────────────────────────────────
/**
 * 🔑 البلينداج الرياضي الصارم:
 * تم تعديل الأطوال لتكون مضاعفات نقية للرقم 4 لقطع الـ Padding Cascade Error
 * 133332 % 4 == 0  |  66664 % 4 == 0
 * هكذا يفك البايثون السلسلة في الـ Memory بدون كراش 500 نهائياً.
 */
const IMAGE_BASE64_CHARS = 133332;  // ≈ 100 KB binary (Padding Proof)
const AUDIO_BASE64_CHARS = 66664;   // ≈  50 KB binary (Padding Proof)
const BASE64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';

// ── Custom metrics ────────────────────────────────────────────────────────────
const aiInferenceLatency    = new Trend('multimodal_ai_inference_latency_ms', true);
const gatewayIngestLatency  = new Trend('multimodal_gateway_ingest_latency_ms', true);
const aiFailRate            = new Rate('multimodal_ai_fail_rate');
const gatewayFailRate       = new Rate('multimodal_gateway_fail_rate');
const payloadBytesTotal     = new Counter('multimodal_payload_bytes_total');

// ── Test configuration ────────────────────────────────────────────────────────
export const options = {
  stages: [
    { duration: '1m',  target: 5  },  // Gentle ramp — AI inference is expensive
    { duration: '3m',  target: 15 },  // Stress plateau with 15 concurrent VUs
    { duration: '1m',  target: 0  },  // Drain — let in-flight inference complete
  ],

  thresholds: {
    'multimodal_ai_inference_latency_ms':    ['p(95)<10000'],
    'multimodal_gateway_ingest_latency_ms':  ['p(95)<500'],
    'multimodal_ai_fail_rate':               ['rate<0.10'],
    'multimodal_gateway_fail_rate':          ['rate<0.05'],
    'http_req_failed':                       ['rate<0.10'],
  },

  tags: { test_type: 'multimodal_stress' },
};

// ── Payload generator ─────────────────────────────────────────────────────────
function generateBase64Payload(length) {
  const chunkSize = 1024;
  const parts     = [];

  for (let i = 0; i < length; i += chunkSize) {
    const remaining = Math.min(chunkSize, length - i);
    let chunk = '';
    for (let j = 0; j < remaining; j++) {
      chunk += BASE64_CHARS.charAt(Math.floor(Math.random() * 64));
    }
    parts.push(chunk);
  }

  let result = parts.join('');

  const pad = result.length % 4;
  if (pad === 2) result += '==';
  else if (pad === 3) result += '=';

  return result;
}

function uuidv4() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = Math.random() * 16 | 0;
    return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16);
  });
}

// ── VU entrypoint ─────────────────────────────────────────────────────────────
export default function () {
  const targetHost    = __ENV.TARGET_HOST             || 'http://localhost:8080';
  const aiServiceHost = __ENV.AI_SERVICE_HOST         || 'http://localhost:8001';
  const webhookSecret = __ENV.EVOLUTION_WEBHOOK_SECRET || 'MySecretWebhookKey123';
  const sellerId      = __ENV.SELLER_ID               || '00000000-0000-0000-0000-000000000000';

  const phone = '2126' + String(Math.floor(Math.random() * 90000000) + 10000000);

  // unique random base64 data generated inside loop to smash cache mechanisms
  const imageBase64 = generateBase64Payload(IMAGE_BASE64_CHARS);
  const audioBase64 = generateBase64Payload(AUDIO_BASE64_CHARS);

  payloadBytesTotal.add(imageBase64.length + audioBase64.length);

  const aiPayload = JSON.stringify({
    seller_id:       sellerId,
    user_id:         phone,
    message:         'وريني هاد المنتج وشرح ليا مميزاته',
    audio_base64:    audioBase64,
    audio_mimetype:  'audio/ogg; codecs=opus',
    image_base64:    imageBase64,
    image_mimetype:  'image/jpeg',
    persist_history: true,
  });

  const webhookPayload = JSON.stringify({
    event: 'messages.upsert',
    instance: sellerId,
    data: {
      key: {
        id: uuidv4(),
        remoteJid: `${phone}@s.whatsapp.net`,
        fromMe: false,
      },
      message: {
        imageMessage: {
          mimetype: 'image/jpeg',
          caption: 'ها هو المنتج',
          mediaKey: `mock-evolution-media-key-${uuidv4()}`,
          fileLength: IMAGE_BASE64_CHARS,
        },
      },
      pushName: 'Multimodal Stress Customer',
      status: 'PENDING',
    },
  });

  // ── Simultaneous batch execution ───────────────────────────────────────────
  const responses = http.batch([
    [
      'POST',
      `${aiServiceHost}/chat`,
      aiPayload,
      {
        headers: { 'Content-Type': 'application/json' },
        timeout: '15s',
        // 🔑 صمام الجيتواي: لمنع الـ K6 من اعتبار بورت 201 كـ خطأ نيتورك داخلي
        responseCallback: http.expectedStatuses(200, 201),
        tags: { name: 'ai_multimodal_chat' },
      },
    ],
    [
      'POST',
      `${targetHost}/api/chat/webhook/${sellerId}`,
      webhookPayload,
      {
        headers: {
          'Content-Type': 'application/json',
          'X-Smarttijara-Webhook-Secret': webhookSecret,
        },
        tags: { name: 'gateway_media_webhook' },
      },
    ],
  ]);

  const aiRes      = responses[0];
  const webhookRes = responses[1];

  aiInferenceLatency.add(aiRes.timings.duration);
  gatewayIngestLatency.add(webhookRes.timings.duration);

  // ── Assertions Updates ─────────────────────────────────────────────────────
  const aiOk = check(aiRes, {
    // 🔑 التصحِيح البنيوي: قبول الـ 200 أو الـ 201 لأن الـ FastAPI ينشئ ريسورس جديد بنجاح
    'POST /chat (AI service) → 200 or 201': (r) => r.status === 200 || r.status === 201,
    'POST /chat response has body':        (r) => r.body && r.body.length > 0,
  });
  aiFailRate.add(aiOk ? 0 : 1);

  const webhookOk = check(webhookRes, {
    'POST /api/chat/webhook → 200 or 201': (r) => r.status === 200 || r.status === 201,
  });
  gatewayFailRate.add(webhookOk ? 0 : 1);

  sleep(1.0);
}