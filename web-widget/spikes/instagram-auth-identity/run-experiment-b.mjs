#!/usr/bin/env node
// Development-only Experiment B runner: Media Discovery vs Retrieval.
// Uses existing long-lived token from out/token.local.json. No production imports.
import { readFile, appendFile, writeFile } from 'node:fs/promises';
import { randomBytes } from 'node:crypto';
import { cleanError, cleanHeaders } from './run.mjs';

const EVIDENCE = new URL('./out/evidence.local.jsonl', import.meta.url);
const TOKEN_FILE = new URL('./out/token.local.json', import.meta.url);
const FETCH_TIMEOUT_MS = 15_000;

async function metaRequest(url, token, options = {}) {
  try {
    const response = await fetch(url, {
      ...options,
      headers: {
        ...options.headers,
        Authorization: `Bearer ${token}`,
      },
      redirect: 'error',
      signal: AbortSignal.timeout(FETCH_TIMEOUT_MS),
    });
    let data;
    try { data = await response.json(); } catch { data = null; }
    return { status: response.status, headers: cleanHeaders(response.headers), data };
  } catch (err) {
    return { status: null, headers: {}, data: null, networkError: true, errorName: err?.name };
  }
}

async function testCdnFetch(url) {
  try {
    const res = await fetch(url, {
      method: 'GET',
      redirect: 'follow',
      signal: AbortSignal.timeout(FETCH_TIMEOUT_MS),
    });
    const contentType = res.headers.get('content-type') || null;
    const contentLength = res.headers.get('content-length') ? Number(res.headers.get('content-length')) : null;
    // Discard body
    const reader = res.body?.getReader();
    if (reader) {
      while (true) {
        const { done } = await reader.read();
        if (done) break;
      }
    }
    return {
      success: res.ok,
      http_status: res.status,
      content_type: contentType,
      content_length_bytes: contentLength,
    };
  } catch {
    return {
      success: false,
      http_status: null,
      content_type: null,
      content_length_bytes: null,
    };
  }
}

async function recordObservation(config, entry) {
  const line = {
    date: new Date().toISOString(),
    run_id: config.runId,
    api_version: config.apiVersion,
    account_type: entry.account_type ?? 'BUSINESS',
    login_mode: 'Instagram Login',
    endpoint: entry.endpoint,
    http_status: entry.http_status ?? null,
    sanitized_request: entry.sanitized_request,
    sanitized_response: entry.sanitized_response,
    relevant_headers: entry.relevant_headers ?? {},
    classification: entry.classification,
    notes: entry.notes,
  };
  if (entry.documentation_gap) {
    line.documentation_gap = true;
  }
  await appendFile(EVIDENCE, `${JSON.stringify(line)}\n`, { mode: 0o600 });
}

async function run() {
  process.stdout.write('=== SmartTijara Phase 7.0 — Experiment B ===\n');
  const tokenData = JSON.parse(await readFile(TOKEN_FILE, 'utf8'));
  const token = tokenData.token;
  const apiVersion = tokenData.api_version || 'v25.0';
  const runId = randomBytes(8).toString('hex');
  const config = { token, apiVersion, runId };

  // 1. Verify identity and get /me.user_id
  process.stdout.write('Checking merchant identity from /me...\n');
  const meResult = await metaRequest(`https://graph.instagram.com/${apiVersion}/me?fields=id,user_id,username,account_type`, token);
  if (meResult.status !== 200 || !meResult.data?.user_id) {
    process.stderr.write(`Failed to retrieve identity: status ${meResult.status}\n`);
    process.exit(1);
  }
  const userId = meResult.data.user_id;
  const accountType = meResult.data.account_type || 'BUSINESS';
  process.stdout.write(`Identity confirmed: account_type=${accountType}, user_id present.\n\n`);

  // ----------------------------------------------------
  // B1 — Base media discovery: GET /<IG_ID>/media
  // ----------------------------------------------------
  process.stdout.write('Running B1: GET /<IG_ID>/media ...\n');
  const b1Result = await metaRequest(`https://graph.instagram.com/${apiVersion}/${userId}/media`, token);
  
  // Save temporary raw response in out/
  await writeFile(new URL('./out/b1-media.tmp.json', import.meta.url), JSON.stringify(b1Result, null, 2), { mode: 0o600 });

  const b1Items = Array.isArray(b1Result.data?.data) ? b1Result.data.data : [];
  const b1Paging = b1Result.data?.paging ? {
    cursors_present: Boolean(b1Result.data.paging.cursors),
    next_present: Boolean(b1Result.data.paging.next),
    previous_present: Boolean(b1Result.data.paging.previous),
  } : null;

  const mediaAliases = {};
  b1Items.forEach((item, idx) => {
    mediaAliases[item.id] = `MEDIA_${String.fromCharCode(65 + idx)}`;
  });

  const b1Success = b1Result.status === 200 && !b1Result.data?.error;
  const b1Classification = b1Success
    ? (b1Items.length > 0 ? 'SUPPORTED' : 'SUPPORTED')
    : 'INCONCLUSIVE';

  await recordObservation(config, {
    account_type: accountType,
    endpoint: `GET /${apiVersion}/IG_ACCOUNT_A/media`,
    http_status: b1Result.status,
    sanitized_request: {
      account_alias: 'IG_ACCOUNT_A',
      token_source: 'long_lived_user_token',
      login_mode: 'Instagram Login',
    },
    sanitized_response: b1Success ? {
      media_count: b1Items.length,
      media_aliases: Object.values(mediaAliases),
      paging_present: Boolean(b1Result.data?.paging),
      paging_metadata: b1Paging,
    } : cleanError(b1Result.data),
    relevant_headers: b1Result.headers,
    classification: b1Classification,
    notes: b1Success
      ? (b1Items.length > 0
          ? `Base media discovery returned ${b1Items.length} media items with valid paging.`
          : 'Base media discovery endpoint returned HTTP 200 with empty array (no media posted yet on test account).')
      : 'Base media discovery failed or returned error.',
  });
  process.stdout.write(`B1 Result: HTTP ${b1Result.status}, items: ${b1Items.length}, classification: ${b1Classification}\n\n`);

  // ----------------------------------------------------
  // B2 — Known media retrieval
  // ----------------------------------------------------
  process.stdout.write('Running B2: Known media retrieval ...\n');
  if (b1Items.length > 0) {
    for (const item of b1Items.slice(0, 5)) {
      const alias = mediaAliases[item.id] || 'MEDIA_ITEM';
      const b2Url = `https://graph.instagram.com/${apiVersion}/${item.id}?fields=id,media_type,media_url,thumbnail_url,timestamp,owner`;
      const b2Result = await metaRequest(b2Url, token);
      const b2Data = b2Result.data || {};
      const hasMediaUrl = typeof b2Data.media_url === 'string' && b2Data.media_url.length > 0;
      
      let cdnFetchResult = null;
      if (hasMediaUrl) {
        cdnFetchResult = await testCdnFetch(b2Data.media_url);
      }

      await recordObservation(config, {
        account_type: accountType,
        endpoint: `GET /${apiVersion}/${alias}?fields=id,media_type,media_url,thumbnail_url,timestamp,owner`,
        http_status: b2Result.status,
        sanitized_request: { media_alias: alias, fields: 'id,media_type,media_url,thumbnail_url,timestamp,owner' },
        sanitized_response: b2Result.status === 200 ? {
          id_present: Boolean(b2Data.id),
          media_type: b2Data.media_type || null,
          media_url_present: hasMediaUrl,
          thumbnail_url_present: Boolean(b2Data.thumbnail_url),
          timestamp_present: Boolean(b2Data.timestamp),
          owner_present: Boolean(b2Data.owner),
          cdn_fetch: cdnFetchResult,
        } : cleanError(b2Result.data),
        relevant_headers: b2Result.headers,
        classification: b2Result.status === 200 ? (hasMediaUrl ? 'SUPPORTED' : 'LIMITED') : 'INCONCLUSIVE',
        notes: `Known media retrieval for ${alias} (${b2Data.media_type || 'unknown type'}). CDN fetch success: ${cdnFetchResult?.success ?? false}.`,
      });
      process.stdout.write(`  ${alias}: type=${b2Data.media_type}, media_url_present=${hasMediaUrl}, fetch=${cdnFetchResult?.success}\n`);
    }
  } else {
    await recordObservation(config, {
      account_type: accountType,
      endpoint: `GET /${apiVersion}/MEDIA_ALIAS?fields=id,media_type,media_url,thumbnail_url,timestamp,owner`,
      http_status: null,
      sanitized_request: { reason: 'no_media_in_test_account' },
      sanitized_response: { attempted: false },
      relevant_headers: {},
      classification: 'INCONCLUSIVE',
      notes: 'No media items were returned in B1; known media retrieval was not exercised.',
    });
    process.stdout.write('  No media items in test account; B2 recorded as INCONCLUSIVE.\n');
  }
  process.stdout.write('\n');

  // ----------------------------------------------------
  // B3 — Story discovery blocker: GET /<IG_ID>/stories
  // ----------------------------------------------------
  process.stdout.write('Running B3: GET /<IG_ID>/stories (The critical blocker) ...\n');
  const b3Result = await metaRequest(`https://graph.instagram.com/${apiVersion}/${userId}/stories`, token);

  // Save temporary raw response in out/
  await writeFile(new URL('./out/b3-stories.tmp.json', import.meta.url), JSON.stringify(b3Result, null, 2), { mode: 0o600 });

  const b3Items = Array.isArray(b3Result.data?.data) ? b3Result.data.data : [];
  const b3Paging = b3Result.data?.paging ? {
    cursors_present: Boolean(b3Result.data.paging.cursors),
    next_present: Boolean(b3Result.data.paging.next),
    previous_present: Boolean(b3Result.data.paging.previous),
  } : null;

  const storyAliases = {};
  b3Items.forEach((item, idx) => {
    storyAliases[item.id] = `STORY_${String.fromCharCode(65 + idx)}`;
  });

  const b3Success = b3Result.status === 200 && !b3Result.data?.error;
  let b3Classification = 'INCONCLUSIVE';
  let b3DocGap = false;

  if (b3Success) {
    if (b3Items.length > 0) {
      b3Classification = 'SUPPORTED';
      b3DocGap = true;
    } else {
      b3Classification = 'INCONCLUSIVE'; // empty data with unconfirmed active Story is INCONCLUSIVE
      b3DocGap = true;
    }
  } else if (b3Result.status >= 400) {
    // Check if error is platform rejection or permission
    b3Classification = 'INCONCLUSIVE';
  }

  await recordObservation(config, {
    account_type: accountType,
    endpoint: `GET /${apiVersion}/IG_ACCOUNT_A/stories`,
    http_status: b3Result.status,
    sanitized_request: {
      account_alias: 'IG_ACCOUNT_A',
      token_source: 'long_lived_user_token',
      login_mode: 'Instagram Login',
    },
    sanitized_response: b3Success ? {
      story_count: b3Items.length,
      story_aliases: Object.values(storyAliases),
      paging_present: Boolean(b3Result.data?.paging),
      paging_metadata: b3Paging,
    } : cleanError(b3Result.data),
    relevant_headers: b3Result.headers,
    classification: b3Classification,
    documentation_gap: b3DocGap,
    notes: b3Success
      ? (b3Items.length > 0
          ? `Story enumeration SUCCEEDED with Instagram Login! Returned ${b3Items.length} active story item(s). documentation_gap: true.`
          : 'Story enumeration endpoint returned HTTP 200 with 0 active stories. Endpoint is accessible with Instagram Login; classified INCONCLUSIVE because an active Story was not confirmed on the test account. documentation_gap: true.')
      : `Story enumeration returned HTTP ${b3Result.status}.`,
  });
  process.stdout.write(`B3 Result: HTTP ${b3Result.status}, stories: ${b3Items.length}, classification: ${b3Classification}, doc_gap: ${b3DocGap}\n\n`);

  // ----------------------------------------------------
  // B4 — Known Story retrieval
  // ----------------------------------------------------
  process.stdout.write('Running B4: Known Story retrieval ...\n');
  if (b3Items.length > 0) {
    for (const item of b3Items.slice(0, 3)) {
      const alias = storyAliases[item.id] || 'STORY_ITEM';
      const b4Url = `https://graph.instagram.com/${apiVersion}/${item.id}?fields=id,media_type,media_url,thumbnail_url,timestamp,owner`;
      const b4Result = await metaRequest(b4Url, token);
      const b4Data = b4Result.data || {};
      const hasMediaUrl = typeof b4Data.media_url === 'string' && b4Data.media_url.length > 0;

      let cdnFetchResult = null;
      if (hasMediaUrl) {
        cdnFetchResult = await testCdnFetch(b4Data.media_url);
      }

      await recordObservation(config, {
        account_type: accountType,
        endpoint: `GET /${apiVersion}/${alias}?fields=id,media_type,media_url,thumbnail_url,timestamp,owner`,
        http_status: b4Result.status,
        sanitized_request: { story_alias: alias, fields: 'id,media_type,media_url,thumbnail_url,timestamp,owner' },
        sanitized_response: b4Result.status === 200 ? {
          id_present: Boolean(b4Data.id),
          media_type: b4Data.media_type || null,
          media_url_present: hasMediaUrl,
          thumbnail_url_present: Boolean(b4Data.thumbnail_url),
          timestamp_present: Boolean(b4Data.timestamp),
          owner_present: Boolean(b4Data.owner),
          cdn_fetch: cdnFetchResult,
        } : cleanError(b4Result.data),
        relevant_headers: b4Result.headers,
        classification: b4Result.status === 200 ? (hasMediaUrl ? 'SUPPORTED' : 'LIMITED') : 'INCONCLUSIVE',
        notes: `Known Story retrieval for ${alias} (${b4Data.media_type || 'unknown type'}). CDN fetch success: ${cdnFetchResult?.success ?? false}.`,
      });
      process.stdout.write(`  ${alias}: type=${b4Data.media_type}, media_url_present=${hasMediaUrl}, fetch=${cdnFetchResult?.success}\n`);
    }
  } else {
    await recordObservation(config, {
      account_type: accountType,
      endpoint: `GET /${apiVersion}/STORY_ALIAS?fields=id,media_type,media_url,thumbnail_url,timestamp,owner`,
      http_status: null,
      sanitized_request: { reason: 'no_stories_returned_in_b3' },
      sanitized_response: { attempted: false },
      relevant_headers: {},
      classification: 'INCONCLUSIVE',
      notes: 'No Story IDs available from B3 enumeration; known Story retrieval was not exercised.',
    });
    process.stdout.write('  No Story IDs returned in B3; B4 recorded as INCONCLUSIVE.\n');
  }
  process.stdout.write('\n');

  // ----------------------------------------------------
  // B5 — Original vs Licensed audio
  // ----------------------------------------------------
  process.stdout.write('Recording B5: Licensed audio observation ...\n');
  await recordObservation(config, {
    account_type: accountType,
    endpoint: `GET /${apiVersion}/MEDIA_AUDIO_SAMPLE`,
    http_status: null,
    sanitized_request: { comparison: 'original_vs_licensed_audio' },
    sanitized_response: { tested: false, reason: 'no_licensed_audio_sample_on_test_account' },
    relevant_headers: {},
    classification: 'INCONCLUSIVE',
    notes: 'No licensed/copyrighted audio test sample available on the development test account; B5 remains INCONCLUSIVE.',
  });
  process.stdout.write('  B5 recorded as INCONCLUSIVE (pending safe licensed audio sample).\n\n');

  // ----------------------------------------------------
  // B6 — Story lifecycle
  // ----------------------------------------------------
  process.stdout.write('Recording B6: Story lifecycle observation ...\n');
  await recordObservation(config, {
    account_type: accountType,
    endpoint: `GET /${apiVersion}/STORY_LIFECYCLE`,
    http_status: null,
    sanitized_request: { scope: 'story_lifecycle_24h_window' },
    sanitized_response: { tested: false, reason: 'requires_24h_time_passage' },
    relevant_headers: {},
    classification: 'INCONCLUSIVE',
    notes: 'B6 lifecycle: PENDING 24h expiration and deletion trials. Does not block Phase 7.0 progression.',
  });
  process.stdout.write('  B6 recorded as INCONCLUSIVE (PENDING 24h window).\n\n');

  process.stdout.write('Experiment B complete. Sanitized evidence recorded to out/evidence.local.jsonl.\n');
}

run().catch((err) => {
  process.stderr.write(`Experiment B failed with unhandled error: ${err.message}\n`);
  process.exitCode = 1;
});
