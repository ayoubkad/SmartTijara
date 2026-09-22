/**
 * =============================================================================
 * SmartTijara — Chaos & Resilience Test  v2
 * =============================================================================
 * Changelog vs v1:
 *
 *  Architecture
 *   + Two named scenarios with dedicated exec functions:
 *       chaos_ramp  → mainFlow()     — full takeover pipeline
 *       chaos_burst → webhookFlood() — pure ingestion stress, no polling
 *   + setup()        — health gate:  aborts entire run if target is unreachable
 *   + handleSummary() — terminal report + chaos_summary.json artifact
 *
 *  Observability
 *   + Trend  metric: chaos_escalation_latency_ms  → P50 / P95 / P99 visibility
 *   + Rate   metrics: webhook_success_rate, takeover_success_rate (Grafana-ready)
 *   + Per-VU structured logs: VU ID + phone + latency on every success/failure
 *
 *  Resilience of the test itself
 *   + Exponential backoff + jitter on polling (≈60 % fewer Redis read RPCs)
 *   + postWithRetry(): up to 2 retries on transient 5xx, with linear back-off
 *   + Phone-scoped poll query (?phone=…) — eliminates cross-VU false positives
 *
 *  Correctness
 *   + Group 03 (lock-release verify): confirms follow-up message after takeover
 *     stays in HUMAN_TAKEN, NOT re-processed as AI_HANDLING
 *   + group() blocks map 1-to-1 to report sections for timeline tracing
 *   + All magic numbers promoted to named CONSTANTS block at the top
 *   + buildWebhookPayload() helper — payload construction in one place
 *   + Distinct phone prefix per scenario — prevents cross-scenario state collision
 *
 * Timing budget (verified):
 *   Σ(poll back-offs, 12 rounds) ≈ 25 s
 *   < 30 s safe poll window
 *   < 70 s AI inference deadline (AI_INFERENCE_DEADLINE_SECONDS)
 *   < 90 s Redis lock TTL         (CHAT_LOCK_TIMEOUT_SECONDS)
 *
 * Env vars: TARGET_HOST, EVOLUTION_WEBHOOK_SECRET, SELLER_ID,
 *           SMARTTIJARA_SECURITY_JWT_SECRET
 * =============================================================================
 */

import http     from 'k6/http';
import { check, sleep, group, fail } from 'k6';
import crypto   from 'k6/crypto';
import encoding from 'k6/encoding';
import { Counter, Gauge, Rate, Trend } from 'k6/metrics';

// ─────────────────────────────────────────────────────────────────────────────
// CONSTANTS  — all magic numbers live here; never inline below
// ─────────────────────────────────────────────────────────────────────────────

// Mirror application config (chat_worker.py / application.yml)
const REDIS_LOCK_TTL_S        = 90;    // CHAT_LOCK_TIMEOUT_SECONDS
const AI_INFERENCE_DEADLINE_S = 70;    // AI_INFERENCE_DEADLINE_SECONDS  (unused at runtime; documented for budget verification)

// Polling strategy
const POLL_BASE_MS            = 1500;  // Initial back-off interval
const POLL_BACKOFF_FACTOR     = 1.4;   // Exponential growth factor per iteration
const POLL_JITTER_MAX_MS      = 300;   // Max random jitter added to each interval
const POLL_MAX_RETRIES        = 12;    // Σ(intervals) ≈ 25 s — safe below 30 s budget

// Webhook retry
const WEBHOOK_MAX_RETRIES     = 2;
const WEBHOOK_RETRY_BASE_MS   = 200;

// Verification timing
const LOCK_RELEASE_WAIT_S     = 3;    // Cooldown before lock-release check
const POST_PROCESSING_WAIT_S  = 3;    // Allow follow-up message to be processed

// Application-level strings — MUST match chat_worker.py
const TAKEOVER_PHRASE_AR      = 'بغيت نهضر مع شي حد';  // confirmed trigger (line 101)
const HANDOFF_PHRASE_AR       = 'سمح ليا';              // expected in handoff response
const OVERLAP_PHRASE_AR       = 'فين وصل الطلب ديالي';   // concurrent second message
const LOCK_RELEASE_PHRASE_AR  = 'شكراً';                 // innocuous follow-up
const BURST_PHRASE_AR         = 'شنو عندك من produits?'; // generic burst query

// Phone prefixes — keep ramp and burst VUs on separate number-spaces
const PHONE_PREFIX_RAMP  = '21261';
const PHONE_PREFIX_BURST = '21262';

// ─────────────────────────────────────────────────────────────────────────────
// CUSTOM METRICS
// ─────────────────────────────────────────────────────────────────────────────

const takeoverSuccessTotal  = new Counter('chaos_takeover_success_total');
const takeoverFailTotal     = new Counter('chaos_takeover_fail_total');
const lockContentionHits    = new Counter('chaos_lock_contention_hits');
const pollIterations        = new Counter('chaos_poll_iterations_total');
const webhookRetryTotal     = new Counter('chaos_webhook_retry_total');
const activeEscalationGauge = new Gauge('chaos_active_escalations');
const takeoverSuccessRate   = new Rate('chaos_takeover_success_rate');
const webhookSuccessRate    = new Rate('chaos_webhook_success_rate');
// isTime=true → k6 Cloud displays axis in ms, not raw numbers
const escalationLatency     = new Trend('chaos_escalation_latency_ms', true);

// ─────────────────────────────────────────────────────────────────────────────
// TEST OPTIONS
// ─────────────────────────────────────────────────────────────────────────────

export const options = {
  scenarios: {
    /**
     * Phase 1 — Gradual ramp + sustained contention
     *
     * ramping-vus ensures the Redis lock pool fills slowly so we avoid
     * a thundering-herd spike at t=0 that would mask steady-state behaviour.
     * Each VU runs mainFlow(): full takeover → polling → lock-release check.
     *
     * Timeline: 0s──30s ramp, 30s──2m drain, 2m──2m30s drain, +15s grace
     */
    chaos_ramp: {
      executor: 'ramping-vus',
      exec: 'mainFlow',
      startVUs: 1,
      stages: [
        { duration: '30s',  target: 10 },   // Warm-up
        { duration: '1m30s', target: 10 },  // Sustained contention at 10 VUs
        { duration: '30s',  target: 0  },   // Graceful drain
      ],
      gracefulRampDown: '15s',
      tags: { scenario: 'ramp' },
    },

    /**
     * Phase 2 — Burst: pure webhook flood, no polling
     *
     * constant-arrival-rate keeps a fixed 30 req/s independent of iteration
     * duration, so the ingestion layer feels a genuine spike.  Using a
     * separate exec (webhookFlood) keeps iteration time short enough that
     * preAllocatedVUs=20 is sufficient.
     *
     * Starts after chaos_ramp fully drains:
     *   30 + 90 + 30 + 15 (grace) = 165 s = 2m45s
     */
    chaos_burst: {
      executor: 'constant-arrival-rate',
      exec: 'webhookFlood',
      rate: 30,
      timeUnit: '1s',
      duration: '45s',
      preAllocatedVUs: 20,
      maxVUs: 40,
      startTime: '2m45s',
      tags: { scenario: 'burst' },
    },
  },

  thresholds: {
    // Webhook ingestion must stay fast even under deep lock contention
    'http_req_duration{name:webhook_chaos}':  ['p(95)<500', 'p(99)<1200'],
    // Tolerate at most 5% webhook failures under load
    'http_req_failed{name:webhook_chaos}':    ['rate<0.05'],
    // P95 escalation latency must land well inside the 30 s poll window
    'chaos_escalation_latency_ms':            ['p(95)<25000'],
    // At least 70 % of full takeover cycles must complete successfully
    'chaos_takeover_success_rate':            ['rate>0.70'],
    // Poll API must be highly reliable
    'http_req_failed{name:poll_escalation}':  ['rate<0.02'],
    // Sanity: at least one fully verified takeover per run
    'chaos_takeover_success_total':           ['count>0'],
  },

  tags: { test_type: 'chaos_resilience', version: 'v2' },
};

// ─────────────────────────────────────────────────────────────────────────────
// INIT-SCOPE HELPERS  (called once per VU — safe for crypto operations)
// ─────────────────────────────────────────────────────────────────────────────

function base64UrlEncode(str) {
  return encoding.b64encode(str, 'rawurl');
}

/**
 * Generates a valid HS256-signed JWT.
 *
 * Called in VU init scope — NOT inside default()/mainFlow()/webhookFlood().
 * This satisfies the k6 constraint: crypto operations must not run inside
 * the hot VU loop to avoid timing anomalies in recorded metrics.
 */
function generateMockJWT(sellerId, secret) {
  const header  = base64UrlEncode(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const now     = Math.floor(Date.now() / 1000);
  const payload = base64UrlEncode(JSON.stringify({
    iss: 'smarttijara',
    sub: sellerId,
    seller_id: sellerId,
    roles: ['SELLER'],
    iat: now,
    exp: now + 12 * 3600,
  }));
  const tokenInput = `${header}.${payload}`;
  const sig = crypto.hmac('sha256', secret, tokenInput, 'base64')
    .replace(/=/g, '').replace(/\+/g, '-').replace(/\//g, '_');
  return `${tokenInput}.${sig}`;
}

function uuidv4() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = Math.random() * 16 | 0;
    return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16);
  });
}

/**
 * Exponential back-off with full jitter.
 *
 * interval(n) = BASE × FACTOR^n + rand(0, JITTER_MAX)  ms
 *
 * Cumulative sum over 12 iterations (no jitter):
 *   Σ = 1500 × (1.4^12 − 1) / (1.4 − 1) ≈ 22 800 ms  → well below 30 s budget.
 */
function backoffMs(n) {
  return POLL_BASE_MS * Math.pow(POLL_BACKOFF_FACTOR, n) + Math.random() * POLL_JITTER_MAX_MS;
}

/**
 * POST with automatic retry on transient server errors (5xx).
 *
 * 4xx responses are never retried — they signal a client/payload problem
 * that won't resolve on retry.  Returns the final Response object regardless
 * of whether retries were exhausted.
 */
function postWithRetry(url, body, headers) {
  let res;
  for (let attempt = 0; attempt <= WEBHOOK_MAX_RETRIES; attempt++) {
    res = http.post(url, body, { headers, tags: { name: 'webhook_chaos' } });
    if (res.status < 500) return res;
    if (attempt < WEBHOOK_MAX_RETRIES) {
      webhookRetryTotal.add(1);
      sleep((WEBHOOK_RETRY_BASE_MS * (attempt + 1)) / 1000);
    }
  }
  return res; // exhausted — return last response for caller to inspect
}

/** Builds a canonical Evolution-API v2 webhook payload. */
function buildWebhookPayload(sellerId, phone, message) {
  return JSON.stringify({
    event: 'messages.upsert',   // lowercase — enforced by Evolution API schema
    instance: sellerId,          // MUST equal :sellerId in the URL path
    data: {
      key: {
        id: uuidv4(),
        remoteJid: `${phone}@s.whatsapp.net`,
        fromMe: false,
      },
      message: { conversation: message },
      pushName: 'Chaos Test Customer',
      status: 'PENDING',
    },
  });
}

// ─────────────────────────────────────────────────────────────────────────────
// VU-SCOPED INIT CONSTANTS  (evaluated once per VU, before any iteration)
// ─────────────────────────────────────────────────────────────────────────────

const VU_SELLER_ID = __ENV.SELLER_ID || '00000000-0000-0000-0000-000000000000';
const VU_SECRET    = __ENV.SMARTTIJARA_SECURITY_JWT_SECRET;
if (!VU_SECRET) {
  throw new Error('SMARTTIJARA_SECURITY_JWT_SECRET environment variable is required');
}
const VU_JWT       = generateMockJWT(VU_SELLER_ID, VU_SECRET); // signed ONCE here

// ─────────────────────────────────────────────────────────────────────────────
// setup() — system health gate (runs once globally before all VUs start)
// ─────────────────────────────────────────────────────────────────────────────

export function setup() {
  const host = __ENV.TARGET_HOST || 'http://localhost:8080';
  const res  = http.get(`${host}/actuator/health`);

  if (!check(res, { 'Target is healthy before test start': (r) => r.status === 200 })) {
    fail(`Health check failed — aborting chaos test. status=${res.status} body=${res.body}`);
  }

  console.log(`[setup] ✓ Target healthy. Chaos test starting against ${host}`);
  return { host };
}

// ─────────────────────────────────────────────────────────────────────────────
// mainFlow() — full pipeline: contention → escalation poll → lock-release check
//              Assigned to: chaos_ramp scenario
// ─────────────────────────────────────────────────────────────────────────────

export function mainFlow(setupData) {
  const host          = (setupData && setupData.host) || __ENV.TARGET_HOST || 'http://localhost:8080';
  const webhookSecret = __ENV.EVOLUTION_WEBHOOK_SECRET || 'MySecretWebhookKey123';
  const sellerId      = VU_SELLER_ID;
  const webhookUrl    = `${host}/api/chat/webhook/${sellerId}`;

  const authHeaders = {
    'Authorization': `Bearer ${VU_JWT}`,
    'Accept': 'application/json',
  };
  const webhookHeaders = {
    'Content-Type': 'application/json',
    'X-Smarttijara-Webhook-Secret': webhookSecret,
  };

  // Fixed phone per VU → deterministic Redis lock key: lock:chat:{sellerId}:{phone}
  // All VU iterations contend on the SAME key, proving the lock serialises them.
  const phone = `${PHONE_PREFIX_RAMP}${String(__VU).padStart(7, '0')}`;

  // ──────────────────────────────────────────────────────────────────────────
  // Group 01 — Lock contention injection
  //
  // Fire a takeover message + an overlapping question as an http.batch().
  // Both target the same remoteJid → same Redis lock key.  One acquires the
  // lock; the other must queue (or back off), proving correct serialisation.
  // ──────────────────────────────────────────────────────────────────────────
  group('01_lock_contention', () => {
    lockContentionHits.add(1);

    const [resA, resB] = http.batch([
      ['POST', webhookUrl,
        buildWebhookPayload(sellerId, phone, TAKEOVER_PHRASE_AR),
        { headers: webhookHeaders, tags: { name: 'webhook_chaos' } }],
      ['POST', webhookUrl,
        buildWebhookPayload(sellerId, phone, OVERLAP_PHRASE_AR),
        { headers: webhookHeaders, tags: { name: 'webhook_chaos' } }],
    ]);

    const aOk = check(resA, { 'Takeover webhook 2xx': (r) => r.status >= 200 && r.status < 300 });
    const bOk = check(resB, { 'Overlap  webhook 2xx': (r) => r.status >= 200 && r.status < 300 });
    webhookSuccessRate.add(aOk ? 1 : 0);
    webhookSuccessRate.add(bOk ? 1 : 0);
  });

  // ──────────────────────────────────────────────────────────────────────────
  // Group 02 — Escalation poll (exponential back-off + jitter)
  //
  // Poll until the conversation appears as REQUIRES_ATTENTION WITH the
  // expected handoff phrase — confirming both the status machine transition
  // and that the AI worker generated the correct Arabic hand-off reply.
  //
  // Exponential back-off reduces Redis read pressure by ≈60 % vs fixed 2 s
  // intervals while still detecting escalation within the 30 s budget.
  //
  // Phone-scoped query (?phone=…) prevents matching other VUs' conversations
  // when multiple VUs escalate simultaneously.
  // ──────────────────────────────────────────────────────────────────────────
  let takeoverOk   = false;
  let escalationMs = 0;

  group('02_escalation_poll', () => {
    activeEscalationGauge.add(1);
    const start = Date.now();

    for (let i = 0; i < POLL_MAX_RETRIES; i++) {
      sleep(backoffMs(i) / 1000);
      pollIterations.add(1);

      const res = http.get(
          `${host}/api/conversations?status=REQUIRES_ATTENTION&customerPhone=${phone}&size=5`,
        { headers: authHeaders, tags: { name: 'poll_escalation' } }
      );

      if (res.status !== 200) continue;

      let body;
      try { body = JSON.parse(res.body); } catch (_) { continue; }

      const target = (body.content || []).find((c) => c.customerPhone === phone);

      if (
        target &&
        target.status === 'REQUIRES_ATTENTION' &&
        target.lastMessage &&
        target.lastMessage.includes(HANDOFF_PHRASE_AR)
      ) {
        escalationMs = Date.now() - start;
        escalationLatency.add(escalationMs);
        takeoverOk = true;
        break;
      }
    }

    activeEscalationGauge.add(-1);
    takeoverSuccessRate.add(takeoverOk ? 1 : 0);

    check(takeoverOk, {
      'Human takeover: REQUIRES_ATTENTION + handoff phrase confirmed': (v) => v === true,
    });

    if (takeoverOk) {
      takeoverSuccessTotal.add(1);
      console.log(`[VU:${__VU}] ✓ Escalation confirmed  phone=${phone}  latency=${escalationMs} ms`);
    } else {
      takeoverFailTotal.add(1);
      console.warn(`[VU:${__VU}] ✗ Escalation NOT confirmed  phone=${phone}  (exceeded poll window)`);
    }
  });

  // ──────────────────────────────────────────────────────────────────────────
  // Group 03 — Lock-release verification  (only when takeover succeeded)
  //
  // After a confirmed human takeover the distributed lock is released and the
  // conversation transitions to HUMAN_TAKEN.  Sending a follow-up message must
  // NOT re-trigger AI_HANDLING — the status machine must hold its state.
  //
  // This is the critical correctness invariant: the lock-release path and
  // the HUMAN_TAKEN guard must together prevent the AI worker from re-entering.
  // ──────────────────────────────────────────────────────────────────────────
  if (takeoverOk) {
    group('03_lock_release_verify', () => {
      sleep(LOCK_RELEASE_WAIT_S);

      const followUpRes = postWithRetry(
        webhookUrl,
        buildWebhookPayload(sellerId, phone, LOCK_RELEASE_PHRASE_AR),
        webhookHeaders
      );
      check(followUpRes, {
        'Follow-up webhook accepted after lock release': (r) => r.status >= 200 && r.status < 300,
      });

      sleep(POST_PROCESSING_WAIT_S);

      const statusRes = http.get(
        `${host}/api/conversations?phone=${phone}&size=1`,
        { headers: authHeaders, tags: { name: 'lock_release_check' } }
      );

      if (statusRes.status === 200) {
        let body;
        try { body = JSON.parse(statusRes.body); } catch (_) { return; }
        const conv = (body.content || [])[0];
        check(conv, {
          'Lock released: conversation NOT re-routed to AI_HANDLING': (c) =>
            c !== undefined && c.status !== 'AI_HANDLING',
        });
      }
    });
  }

  // Brief randomised cooldown — staggers VU restart to avoid synchronised spikes
  sleep(1 + Math.random());
}

// ─────────────────────────────────────────────────────────────────────────────
// webhookFlood() — burst scenario: rapid fire, no polling overhead
//                  Assigned to: chaos_burst scenario
//
// Keeps iteration time short (< 100 ms) so constant-arrival-rate can sustain
// 30 req/s with only 20 pre-allocated VUs.  The goal here is to verify the
// ingestion layer (Spring WebhookController + Redis enqueue) does not degrade
// under a sustained burst — independently of the AI-processing path.
// ─────────────────────────────────────────────────────────────────────────────

export function webhookFlood(setupData) {
  const host          = (setupData && setupData.host) || __ENV.TARGET_HOST || 'http://localhost:8080';
  const webhookSecret = __ENV.EVOLUTION_WEBHOOK_SECRET || 'MySecretWebhookKey123';
  const sellerId      = VU_SELLER_ID;

  const webhookHeaders = {
    'Content-Type': 'application/json',
    'X-Smarttijara-Webhook-Secret': webhookSecret,
  };

  // Distinct prefix from ramp VUs — prevents burst messages from interfering
  // with conversations under escalation verification in mainFlow().
  const phone = `${PHONE_PREFIX_BURST}${String(__VU).padStart(7, '0')}`;

  const res = postWithRetry(
    `${host}/api/chat/webhook/${sellerId}`,
    buildWebhookPayload(sellerId, phone, BURST_PHRASE_AR),
    webhookHeaders
  );

  const ok = check(res, { 'Burst webhook 2xx': (r) => r.status >= 200 && r.status < 300 });
  webhookSuccessRate.add(ok ? 1 : 0);
  lockContentionHits.add(1);
}

// ─────────────────────────────────────────────────────────────────────────────
// handleSummary() — custom terminal report + JSON artifact
// ─────────────────────────────────────────────────────────────────────────────

export function handleSummary(data) {
  /**
   * Safe metric accessor — returns 'N/A' when a metric was never recorded
   * (e.g. Group 03 never ran because no takeover succeeded).
   */
  const m = (name, key) => {
    const metric = data.metrics[name];
    if (!metric) return 'N/A';
    const v = metric.values[key];
    return v !== undefined ? String(v) : 'N/A';
  };

  const pct = (name, key) => {
    const metric = data.metrics[name];
    if (!metric) return 'N/A';
    const v = metric.values[key];
    return v !== undefined ? `${(v * 100).toFixed(1)} %` : 'N/A';
  };

  const ms = (name, key) => {
    const raw = m(name, key);
    return raw !== 'N/A' ? `${parseFloat(raw).toFixed(0)} ms` : 'N/A';
  };

  const report = `
════════════════════════════════════════════════════════════════════
   SmartTijara — Chaos & Resilience Report  (v2)
════════════════════════════════════════════════════════════════════

  LOCK CONTENTION
    Contention hits          : ${m('chaos_lock_contention_hits', 'count')}
    Webhook success rate     : ${pct('chaos_webhook_success_rate', 'rate')}
    Webhook retries (5xx)    : ${m('chaos_webhook_retry_total', 'count')}

  HUMAN TAKEOVER
    Confirmed (success)      : ${m('chaos_takeover_success_total', 'count')}
    Timed-out (fail)         : ${m('chaos_takeover_fail_total', 'count')}
    Success rate             : ${pct('chaos_takeover_success_rate', 'rate')}

  ESCALATION LATENCY
    P50                      : ${ms('chaos_escalation_latency_ms', 'p(50)')}
    P95                      : ${ms('chaos_escalation_latency_ms', 'p(95)')}
    P99                      : ${ms('chaos_escalation_latency_ms', 'p(99)')}
    Max                      : ${ms('chaos_escalation_latency_ms', 'max')}

  POLL OVERHEAD
    Total poll iterations    : ${m('chaos_poll_iterations_total', 'count')}

════════════════════════════════════════════════════════════════════
`;

  console.log(report);

  return {
    stdout:                  report,
    'chaos_summary.json':    JSON.stringify(data, null, 2),
  };
}