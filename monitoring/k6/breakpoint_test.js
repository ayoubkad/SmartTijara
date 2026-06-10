/**
 * =============================================================================
 * SmartTijara — Breakpoint Test
 * =============================================================================
 * Purpose  : Discover the absolute breaking point of the SaaS engine by
 *            linearly ramping virtual users from 1 to 500 over 10 minutes
 *            with NO plateau — a true non-stopping ramp-up.
 *
 * Endpoints : GET  /api/auth/profile          (expects 200 OR 401 — both valid)
 *             POST /api/chat/webhook/:sellerId (expects 200 or 201)
 *
 * Security  : webhook secret via X-Smarttijara-Webhook-Secret header.
 *             JWT passed via BEARER_TOKEN env var (smoke token sufficient here;
 *             we care about system saturation, not auth pass-rate).
 *
 * Constraints:
 *   - event field lowercase ("messages.upsert", "connection.update")
 *   - instance value MUST match the URL :sellerId path parameter
 *   - expectedStatuses(200, 401) on the auth endpoint suppresses false failures
 *
 * Env vars  : TARGET_HOST, BEARER_TOKEN, EVOLUTION_WEBHOOK_SECRET, SELLER_ID
 * =============================================================================
 */

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

// ── Custom metrics ────────────────────────────────────────────────────────────
const webhookErrors    = new Counter('breakpoint_webhook_errors');
const authErrors       = new Counter('breakpoint_auth_errors');
const webhookLatency   = new Trend('breakpoint_webhook_latency_ms', true);
const requestFailRate  = new Rate('breakpoint_request_fail_rate');

// ── Test configuration ────────────────────────────────────────────────────────
export const options = {
  /**
   * A true linear non-stopping ramp-up: k6 adds users continuously over 10 min.
   * No plateau means the SUT is always under increasing pressure until it breaks.
   */
  stages: [
    { duration: '10m', target: 500 },
  ],

  thresholds: {
    // Informational — we expect these to FAIL during breakpoint discovery.
    // The goal is to OBSERVE where they break, not enforce a pass.
    'http_req_failed':                   ['rate<0.50'],
    'http_req_duration':                 ['p(95)<3000'],
    'breakpoint_webhook_latency_ms':     ['p(95)<2000'],
    'breakpoint_request_fail_rate':      ['rate<0.50'],
  },

  /**
   * Tag every metric with scenario=breakpoint for Prometheus/Grafana filtering
   * using the Docker Desktop cAdvisor label selectors:
   *   container_label_com_docker_compose_service
   *   container_label_com_docker_compose_project="smarttijara"
   */
  tags: { test_type: 'breakpoint' },
};

// ── UUID helper ───────────────────────────────────────────────────────────────
function uuidv4() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = Math.random() * 16 | 0;
    return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16);
  });
}

// ── VU entrypoint ─────────────────────────────────────────────────────────────
export default function () {
  const targetHost    = __ENV.TARGET_HOST             || 'http://localhost:8080';
  const bearerToken   = __ENV.BEARER_TOKEN            || 'mock_jwt_token_for_load_testing';
  const webhookSecret = __ENV.EVOLUTION_WEBHOOK_SECRET || 'MySecretWebhookKey123';
  // Instance MUST match the sellerId in the URL path — enforce alignment here.
  const sellerId      = __ENV.SELLER_ID               || '00000000-0000-0000-0000-000000000000';

  const authHeaders = {
    'Authorization': `Bearer ${bearerToken}`,
    'Accept': 'application/json',
    'Content-Type': 'application/json',
  };

  const webhookHeaders = {
    'Content-Type': 'application/json',
    'X-Smarttijara-Webhook-Secret': webhookSecret,
  };

  // Each iteration gets a unique phone to avoid DB-level unique-constraint blocks.
  const phone = '2126' + String(Math.floor(Math.random() * 90000000) + 10000000);

  // Event name MUST be lowercase to match the Gateway's WebhookEvent enum.
  const webhookPayload = JSON.stringify({
    event: 'messages.upsert',           // lowercase — enforced constraint
    instance: sellerId,                 // MUST match URL :sellerId
    data: {
      key: {
        id: uuidv4(),
        remoteJid: `${phone}@s.whatsapp.net`,
        fromMe: false,
      },
      message: {
        conversation: 'كيف داير، عندي سؤال على المنتج',
      },
      pushName: 'Breakpoint Test Customer',
      status: 'PENDING',
    },
  });

  // ── Batch: auth profile check + webhook ingestion ─────────────────────────
  const responses = http.batch([
    [
      'GET',
      `${targetHost}/api/auth/profile`,
      null,
      {
        headers: authHeaders,
        // Declare 401 as an EXPECTED status so k6 does not count it as an error.
        // A valid JWT will get 200; a stale/mock one will get 401 — both acceptable.
        responseCallback: http.expectedStatuses(200, 401),
        tags: { name: 'auth_profile' },
      },
    ],
    [
      'POST',
      `${targetHost}/api/chat/webhook/${sellerId}`,
      webhookPayload,
      {
        headers: webhookHeaders,
        tags: { name: 'webhook_ingest' },
      },
    ],
  ]);

  const authRes    = responses[0];
  const webhookRes = responses[1];

  // ── Auth check ─────────────────────────────────────────────────────────────
  const authOk = check(authRes, {
    'GET /api/auth/profile → 200 or 401': (r) => r.status === 200 || r.status === 401,
  });
  if (!authOk) {
    authErrors.add(1);
    requestFailRate.add(1);
  } else {
    requestFailRate.add(0);
  }

  // ── Webhook check ──────────────────────────────────────────────────────────
  webhookLatency.add(webhookRes.timings.duration);
  const webhookOk = check(webhookRes, {
    'POST /api/chat/webhook → 200 or 201': (r) => r.status === 200 || r.status === 201,
  });
  if (!webhookOk) {
    webhookErrors.add(1);
    requestFailRate.add(1);
  } else {
    requestFailRate.add(0);
  }

  /**
   * Dynamic pacing: sleep shrinks as VU count grows to model real traffic spike.
   * At VU=1 → ~0.5s think time. At VU=500 → ~0.1s.
   * This prevents artificial idle time that would mask true saturation.
   */
  const thinkTime = Math.max(0.1, 0.5 - (__VU / 1000));
  sleep(thinkTime);
}
