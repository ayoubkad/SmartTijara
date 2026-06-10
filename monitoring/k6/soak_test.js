import http from 'k6/http';
import { check, sleep } from 'k6';

// Soak test options: continuous stable load over 10m to catch memory leaks
export const options = {
  stages: [
    { duration: '1m', target: 20 },  // Ramp up to 20 users
    { duration: '8m', target: 20 },  // Stay at 20 users for 8m
    { duration: '1m', target: 0 },   // Ramp down to 0 users
  ],
  thresholds: {
    'http_req_failed': ['rate<0.01'], // less than 1% failures
    'http_req_duration': ['p(95)<200'], // p95 must be under 200ms
  },
};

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
    instance: sellerId,
    data: { status: "open" }
  });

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
