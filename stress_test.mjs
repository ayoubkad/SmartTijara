
import { Worker, isMainThread, parentPort, workerData } from 'worker_threads';
import { fileURLToPath } from 'url';
import crypto from 'crypto';

/**
 * SmartTijara Robustness & Stress Test Suite
 * 
 * Scenarios:
 * A: Webhook Flooding (Concurrent updates, dynamic bypass)
 * B: Dashboard Burst (Authenticated profile & layout fetches)
 * C: Bulk AI Ingestion (Non-blocking async pipeline)
 */

const CONFIG = {
    BASE_URL: process.env.BASE_URL || 'http://localhost:8080',
    SELLER_ID: process.env.SELLER_ID || '00000000-0000-0000-0000-000000000000',
    JWT_TOKEN: process.env.JWT_TOKEN || '',
    EVOLUTION_KEY: process.env.EVOLUTION_KEY || 'test-key',
    WEBHOOK_SECRET: process.env.EVOLUTION_WEBHOOK_SECRET || 'MySecretWebhookKey123',
    SCENARIO_A_CONCURRENCY: 30,
    SCENARIO_B_CONCURRENCY: 10,
    SCENARIO_C_BATCH_SIZE: 50,
};
 
const stats = {
    scenario_a: { success: 0, fail: 0, latencies: [], errors: {} },
    scenario_b: { success: 0, fail: 0, latencies: [], errors: {} },
    scenario_c: { success: 0, fail: 0, latencies: [], errors: {} },
};
 
async function runScenarioA() {
    console.log(`\n🚀 [SCENARIO A] Upstream Webhook Flooding: Sending ${CONFIG.SCENARIO_A_CONCURRENCY} concurrent requests...`);
    
    const url = `${CONFIG.BASE_URL}/api/chat/webhook/${CONFIG.SELLER_ID}`;
    const payload = {
        event: "connection.update",
        instance: CONFIG.SELLER_ID,
        data: { status: "open" }
    };
 
    const requests = Array.from({ length: CONFIG.SCENARIO_A_CONCURRENCY }).map(async () => {
        const start = Date.now();
        try {
            const res = await fetch(url, {
                method: 'POST',
                headers: {
                    'Content-Type': 'application/json',
                    'X-Evolution-Key': CONFIG.EVOLUTION_KEY,
                    'apikey': CONFIG.EVOLUTION_KEY,
                    'Authorization': `Bearer ${CONFIG.JWT_TOKEN}`,
                    'X-Forwarded-For': '172.18.0.19',
                    'X-Smarttijara-Webhook-Secret': CONFIG.WEBHOOK_SECRET,
                },
                body: JSON.stringify(payload)
            });
            
            const duration = Date.now() - start;
            stats.scenario_a.latencies.push(duration);
            
            if (res.ok) {
                stats.scenario_a.success++;
            } else {
                stats.scenario_a.fail++;
                const status = res.status;
                stats.scenario_a.errors[status] = (stats.scenario_a.errors[status] || 0) + 1;
            }
        } catch (e) {
            stats.scenario_a.fail++;
            stats.scenario_a.errors['NETWORK_ERROR'] = (stats.scenario_a.errors['NETWORK_ERROR'] || 0) + 1;
        }
    });

    await Promise.all(requests);
}

async function runScenarioB() {
    console.log(`\n🚀 [SCENARIO B] Dashboard Layout Burst: Sending ${CONFIG.SCENARIO_B_CONCURRENCY} concurrent layout fetches...`);
    
    const endpoints = [
        '/api/auth/profile',
        '/api/conversations',
        '/api/conversations/counts'
    ];

    const requests = Array.from({ length: CONFIG.SCENARIO_B_CONCURRENCY }).flatMap(() => {
        return endpoints.map(async (path) => {
            const start = Date.now();
            try {
                const res = await fetch(`${CONFIG.BASE_URL}${path}`, {
                    headers: { 'Authorization': `Bearer ${CONFIG.JWT_TOKEN}` }
                });
                
                const duration = Date.now() - start;
                stats.scenario_b.latencies.push(duration);
                
                if (res.ok) {
                    stats.scenario_b.success++;
                } else {
                    stats.scenario_b.fail++;
                    const status = res.status;
                    stats.scenario_b.errors[status] = (stats.scenario_b.errors[status] || 0) + 1;
                }
            } catch (e) {
                stats.scenario_b.fail++;
                stats.scenario_b.errors['NETWORK_ERROR'] = (stats.scenario_b.errors['NETWORK_ERROR'] || 0) + 1;
            }
        });
    });

    await Promise.all(requests);
}

let csrfToken = null;
let cookieHeader = '';
 
async function fetchCsrfToken() {
    try {
        const res = await fetch(`${CONFIG.BASE_URL}/health`);
        const setCookie = res.headers.get('set-cookie');
        if (setCookie) {
            const match = setCookie.match(/XSRF-TOKEN=([^;]+)/);
            if (match) {
                csrfToken = match[1];
                cookieHeader = `XSRF-TOKEN=${csrfToken}`;
                console.log(`Fetched CSRF Token: ${csrfToken}`);
            }
        }
    } catch (e) {
        console.error('Failed to fetch CSRF token:', e.message);
    }
}
 
async function runScenarioC() {
    console.log(`\n🚀 [SCENARIO C] Bulk AI Ingestion: Uploading simulated product batch...`);
    
    const url = `${CONFIG.BASE_URL}/api/products/bulk-import`;
    
    // Create a simulated CSV in memory
    const csvContent = 'name,price,description\n' + 
        Array.from({ length: CONFIG.SCENARIO_C_BATCH_SIZE })
            .map((_, i) => `Product ${i},${(Math.random() * 1000).toFixed(2)},High quality item ${i}`)
            .join('\n');
    
    const boundary = '----SmartTijaraStressTest' + crypto.randomBytes(8).toString('hex');
    const body = 
        `--${boundary}\r\n` +
        `Content-Disposition: form-data; name="file"; filename="stress_test.csv"\r\n` +
        `Content-Type: text/csv\r\n\r\n` +
        `${csvContent}\r\n` +
        `--${boundary}--\r\n`;
 
    const start = Date.now();
    try {
        const res = await fetch(url, {
            method: 'POST',
            headers: {
                'Authorization': `Bearer ${CONFIG.JWT_TOKEN}`,
                'X-XSRF-TOKEN': csrfToken || '',
                'Cookie': cookieHeader || '',
                'Content-Type': `multipart/form-data; boundary=${boundary}`,
            },
            body: body
        });
        
        const duration = Date.now() - start;
        stats.scenario_c.latencies.push(duration);
        
        if (res.ok) {
            stats.scenario_c.success++;
            console.log(`✅ Bulk import triggered successfully in ${duration}ms`);
        } else {
            stats.scenario_c.fail++;
            const status = res.status;
            stats.scenario_c.errors[status] = (stats.scenario_c.errors[status] || 0) + 1;
            console.error(`❌ Bulk import failed with status ${status}`);
        }
    } catch (e) {
        stats.scenario_c.fail++;
        stats.scenario_c.errors['NETWORK_ERROR'] = (stats.scenario_c.errors['NETWORK_ERROR'] || 0) + 1;
        console.error(`❌ Bulk import network error: ${e.message}`);
    }
}
 
function calculateP95(latencies) {
    if (latencies.length === 0) return 0;
    const sorted = [...latencies].sort((a, b) => a - b);
    const index = Math.floor(sorted.length * 0.95);
    return sorted[index];
}
 
function printSummary() {
    console.log('\n' + '='.repeat(60));
    console.log('       SMARTTIJARA STRESS TEST SUMMARY REPORT');
    console.log('='.repeat(60));
 
    const report = (name, s) => {
        const total = s.success + s.fail;
        const successRate = total > 0 ? ((s.success / total) * 100).toFixed(1) : 0;
        const p95 = calculateP95(s.latencies);
        const avg = s.latencies.length > 0 ? (s.latencies.reduce((a, b) => a + b, 0) / s.latencies.length).toFixed(1) : 0;
 
        console.log(`\n[${name}]`);
        console.log(`  Requests:   ${total} (Success: ${s.success}, Fail: ${s.fail})`);
        console.log(`  Rate:       ${successRate}%`);
        console.log(`  Latency:    Avg: ${avg}ms, P(95): ${p95}ms`);
        if (Object.keys(s.errors).length > 0) {
            console.log(`  Errors:     ${JSON.stringify(s.errors)}`);
        }
    };
 
    report('Scenario A: Webhook Flood', stats.scenario_a);
    report('Scenario B: Dashboard Burst', stats.scenario_b);
    report('Scenario C: Bulk Ingestion', stats.scenario_c);
    
    console.log('\n' + '='.repeat(60));
    
    // Final Audit Logic
    const hasCriticalFailure = stats.scenario_a.fail > 0 || stats.scenario_b.errors['429'] > 0;
    if (hasCriticalFailure) {
        console.log('🚨 AUDIT RESULT: FAILED - Regressions detected in Rate Limiting or Concurrency Guards.');
        process.exit(1);
    } else {
        console.log('✅ AUDIT RESULT: PASSED - System handled load and concurrency gracefully.');
        process.exit(0);
    }
}
 
async function main() {
    console.log('Initializing SmartTijara Stress Test...');
    console.log(`Target: ${CONFIG.BASE_URL}`);
    console.log(`Seller: ${CONFIG.SELLER_ID}`);
    
    if (!CONFIG.JWT_TOKEN) {
        console.warn('⚠️ WARNING: JWT_TOKEN not provided. Scenario B and C will likely fail with 401.');
    }
 
    await fetchCsrfToken();
 
    // Run Scenarios A and B concurrently to simulate real-world overlapping load
    await Promise.all([
        runScenarioA(),
        runScenarioB(),
    ]);
 
    // Scenario C is often triggered after some initial load
    await runScenarioC();
 
    printSummary();
}

main().catch(err => {
    console.error('Fatal test runner error:', err);
    process.exit(1);
});
