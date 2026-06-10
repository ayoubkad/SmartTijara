/**
 * =============================================================================
 * SmartTijara — Noisy Neighbor Isolation Test (Hardened v3)
 * =============================================================================
 */

import http from 'k6/http';
import { check, sleep } from 'k6';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import { Counter, Rate } from 'k6/metrics';

// ── Constants ─────────────────────────────────────────────────────────────────
const TOKEN_POOL_SIZE    = 100;
const ROGUE_VUS          = 40;
const HEALTHY_VUS        = 10;
const TEST_DURATION      = '3m';

// ── Custom metrics ────────────────────────────────────────────────────────────
const rogueRequestsSent     = new Counter('noisy_rogue_requests_total');
const healthyRequestsSent   = new Counter('noisy_healthy_requests_total');
const neighborInterference  = new Rate('noisy_healthy_sla_violation_rate');

// ── Test configuration ────────────────────────────────────────────────────────
export const options = {
  scenarios: {
    rogue_tenant: {
      executor: 'constant-vus',
      exec: 'rogueTenantAction',
      vus: ROGUE_VUS,
      duration: TEST_DURATION,
    },
    healthy_tenants: {
      executor: 'constant-vus',
      exec: 'healthyTenantsAction',
      vus: HEALTHY_VUS,
      duration: TEST_DURATION,
    },
  },

  thresholds: {
    'http_req_failed{scenario:healthy_tenants}':    ['rate<0.01'],
    'http_req_duration{scenario:healthy_tenants}':  ['p(95)<200'],
    'http_req_failed{scenario:rogue_tenant}':       ['rate>=0.80'],
    'noisy_healthy_sla_violation_rate':             ['rate<0.05'],
  },

  tags: { test_type: 'noisy_neighbor_hardened' },
};

// ── JWT helpers ───────────────────────────────────────────────────────────────

function base64UrlEncode(str) {
  return encoding.b64encode(str, 'rawurl');
}

function generateMockJWT(sellerId, secret) {
  const header  = base64UrlEncode(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const now     = Math.floor(Date.now() / 1000);
  const payload = base64UrlEncode(JSON.stringify({
    iss: 'smarttijara',
    sub: sellerId,
    seller_id: sellerId,
    roles: ['ROLE_SELLER', 'SELLER'],
    authorities: ['ROLE_SELLER', 'SELLER'],
    iat: now,
    exp: now + 12 * 3600,
  }));
  const tokenInput      = `${header}.${payload}`;
  const signatureBase64 = crypto.hmac('sha256', secret, tokenInput, 'base64');
  const signature = signatureBase64.replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
  return `${tokenInput}.${signature}`;
}

function uuidv4() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = Math.random() * 16 | 0;
    return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16);
  });
}

// ── setup(): Load pre-registered tokens from tokens.json ──────────────────────
const tokensData = JSON.parse(open('./tokens.json'));
export function setup() {
  console.log(`[setup] Loaded ${tokensData.tokens.length} pre-registered healthy tenant JWT tokens.`);
  return tokensData;
}

// ── Scenario A: Rogue Tenant — floods webhook at max throughput ───────────────
export function rogueTenantAction() {
  const targetHost    = __ENV.TARGET_HOST             || 'http://localhost:8080';
  const webhookSecret = __ENV.EVOLUTION_WEBHOOK_SECRET || 'MySecretWebhookKey123';

  // الـتّاجر الـمُشاغب كايـبقى وهمي بّاش يـحرّك الـ Negative Caching ويـتّـفـرْمل ف الـ جدار الـخارجي
  const rogueId = '00000000-0000-0000-0000-000000000099';

  const headers = {
    'Content-Type': 'application/json',
    'X-Smarttijara-Webhook-Secret': webhookSecret,
  };

  const phone = '2126' + String(Math.floor(Math.random() * 90000000) + 10000000);

  const payload = JSON.stringify({
    event: 'messages.upsert',
    instance: rogueId,
    data: {
      key: { id: uuidv4(), remoteJid: `${phone}@s.whatsapp.net`, fromMe: false },
      message: { conversation: 'Flood attack simulation' },
      pushName: 'Rogue Noisy Neighbor',
      status: 'PENDING',
    },
  });

  const res = http.post(
      `${targetHost}/api/chat/webhook/${rogueId}`,
      payload,
      { headers, tags: { name: 'rogue_webhook' } }
  );

  rogueRequestsSent.add(1);

  check(res, {
    'Rogue POST webhook rejected/handled': (r) => r.status === 401 || r.status === 429 || r.status === 404,
  });

  sleep(0.02); // High frequency pacing
}

// ── Scenario B: Healthy Tenants — normal dashboard activity ──────────────────
export function healthyTenantsAction(data) {
  const targetHost = __ENV.TARGET_HOST || 'http://localhost:8080';
  const tokens     = data.tokens;

  const index  = (__VU - 1) % tokens.length;
  const tenant = tokens[index];

  const authHeaders = {
    'Authorization': `Bearer ${tenant.token}`,
    'Accept': 'application/json',
  };

  healthyRequestsSent.add(1);

  const responses = http.batch([
    ['GET', `${targetHost}/api/auth/profile`, null, { headers: authHeaders, tags: { name: 'healthy_profile' } }],
    ['GET', `${targetHost}/api/conversations?status=REQUIRES_ATTENTION&size=5`, null, { headers: authHeaders, tags: { name: 'healthy_counts' } }],
  ]);

  const profileOk = check(responses[0], { 'Healthy Profile 200 OK': (r) => r.status === 200 });
  const countsOk  = check(responses[1], { 'Healthy Content 200 OK': (r) => r.status === 200 });

  const slaViolated = responses[0].timings.duration > 200 || responses[1].timings.duration > 200;
  neighborInterference.add(slaViolated ? 1 : 0);

  sleep(1.0);
}