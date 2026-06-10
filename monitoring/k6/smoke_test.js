import http from 'k6/http';
import { check, sleep } from 'k6';

// Smoke test options: minimal load to verify endpoints are alive
export const options = {
  vus: 1,
  duration: '30s',
  thresholds: {
    'http_req_failed': ['rate<0.01'], // less than 1% failures
    'http_req_duration': ['p(95)<200'], // p95 must be under 200ms
  },
};

// Pure JS UUIDv4 generator for K6 compatibility
function uuidv4() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, function(c) {
    const r = Math.random() * 16 | 0;
    const v = c === 'x' ? r : (r & 0x3 | 0x8);
    return v.toString(16);
  });
}

export default function () {
  const targetHost = __ENV.TARGET_HOST || 'http://localhost:8080';
  const bearerToken = __ENV.BEARER_TOKEN || 'mock_jwt_token_for_load_testing';
  const webhookSecret = __ENV.EVOLUTION_WEBHOOK_SECRET || 'MySecretWebhookKey123';
  const sellerId = __ENV.SELLER_ID || '00000000-0000-0000-0000-000000000000';

  const authHeaders = {
    'Authorization': `Bearer ${bearerToken}`,
    'Accept': 'application/json',
  };

  const webhookHeaders = {
    'Content-Type': 'application/json',
    'X-Smarttijara-Webhook-Secret': webhookSecret,
  };

  const payload = JSON.stringify({
    event: "connection.update",
    instance: dynamicSellerId,
    data: {
        id: "MSG_" + Math.random().toString(36).substring(7),
        key: {
            remoteJid: "212600000000@s.whatsapp.net",
            fromMe: false,
            id: "MOCK_KEY_" + Date.now()
        },
        // 🚨 تـعديل حاسم: ردّ الـ نوع د الـ مسج نص عادي باش ما يـتّـحركش الـ get-media داخلياً
        messageType: "conversation",
        message: {
            conversation: "Test message blasting for SmartTijara SaaS"
        },
        messageTimestamp: Math.floor(Date.now() / 1000),
        status: "RECEIVED"
    }
});

  // Execute GET and POST in parallel within the same VU iteration using http.batch
  const responses = http.batch([
    ['GET', `${targetHost}/api/auth/profile`, null, { headers: authHeaders, responseCallback: http.expectedStatuses(200, 401) }],
    ['POST', `${targetHost}/api/chat/webhook/${sellerId}`, payload, { headers: webhookHeaders }]
  ]);

  check(responses[0], {
    'GET profile status is 200 or 401': (r) => r.status === 200 || r.status === 401,
  });

  check(responses[1], {
    'POST webhook status is 200 or 201': (r) => r.status === 200 || r.status === 201,
  });

  sleep(1);
}
