# Experiment B — Media discovery versus retrieval

## Question and boundary

Using **Instagram API with Instagram Login**, can one Instagram Business test account discover its own posts, Reels, and carousels, retrieve known media, enumerate Stories, and retrieve a known Story? Which response fields and content remain available when licensed audio, deletion, or Story expiration is involved?

This is a development-only, manual feasibility experiment. It creates no production ingestion, scheduler, media store, schema, or catalogue behavior. Request no permission beyond `instagram_business_basic` and `instagram_business_manage_messages`; the media requests in this experiment rely on `instagram_business_basic`. Use only media owned by the single Business test account. Do not record private/customer content or full CDN URLs.

## Preconditions

1. **Document the A1 Auth & Identity gate first.** It must establish a valid Instagram Login token for the Business test account, the current API version configured in the Meta test app, and which observed identity is the Professional account ID (`IG_ID`). Keep `code_exchange.user_id`, `me.id`, `me.user_id`, and any future webhook `entry.id` distinct. If the `IG_ID` needed by `/<IG_ID>/media` and `/<IG_ID>/stories` is not established, do not guess: record those calls as `INCONCLUSIVE` and resolve A1. A2 token refresh may remain pending until the long-lived token is at least 24 hours old; its timing alone need not hold up B.
2. Use the **same valid Instagram User token** and Instagram Login mode throughout B1–B6. Call `https://graph.instagram.com/<version>/...`, substituting the actual test app version recorded in A1. Never silently change to Facebook Login, a Page token, another host, or additional permissions to make a call succeed.
3. Prepare, when practical, one owned image post, one owned Reel/video, one owned carousel with a child, one image Story, and one video Story. Add an owned original-audio video and an owned video/Reel/Story with Instagram licensed audio only when the test account can safely create them. Use separate Story examples for deletion and natural expiration if needed. A missing example is an untested case, not an API rejection.
4. Generate an unrelated `run_id` and stable aliases such as `IG_ACCOUNT_A`, `MEDIA_IMAGE_A`, and `STORY_IMAGE_A`. Keep the alias mapping and any token in ignored local storage; commit only reviewed, allowlisted evidence. Use a development-safe HTTP client that does not print token-bearing URLs, Authorization headers, response bodies, or CDN URLs to terminal history/logs.

The **documented baseline** supplied for Phase 7.0 is that Instagram Login supports `/<IG_ID>/media` and known `/<IG_MEDIA_ID>` retrieval with `instagram_business_basic`; `/media` excludes Stories; Stories last 24 hours; CDN content becomes unavailable after source deletion or expiration; and `media_url` may be omitted for copyrighted or flagged material, including Reel audio. The collected `/stories` reference describes Facebook Login permissions, so Instagram Login Story enumeration remains a **documentation gap**. The later live result below resolves the tested Business-account `v25.0` path; it does not turn the ambiguous reference into documented support.

## Evidence rules for every observation

Record **one entry per HTTP call or explicitly unrun case** in [the evidence log](../evidence-log.md). Each entry must contain:

```yaml
date: <UTC timestamp>
run_id: <random correlation ID; no account or token value>
api_version: <actual version configured for the test app>
account_type: BUSINESS
login_mode: Instagram Login
endpoint: <method plus graph.instagram.com/version/path using aliases, or CDN host category/REDACTED; no URL secret>
http_status: <actual number, or null if not called>
sanitized_request: <allowlisted field names, aliases, and test conditions only>
sanitized_response: <allowlisted field presence/type, counts, aliases, safe error metadata>
relevant_headers: <selected and reviewed headers only>
classification: SUPPORTED | LIMITED | UNSUPPORTED | INCONCLUSIVE
notes: <what this exact call proves, constraints, and remaining questions>
```

`SUPPORTED` applies only to the precise observed capability, account, media example, and API version. `LIMITED` covers an observed partial result such as media metadata without `media_url`. `UNSUPPORTED` requires a repeatable platform-level rejection after token, permission, endpoint, app role, and account configuration have been checked. `INCONCLUSIVE` covers an unrun case, absent test media, ambiguous configuration/access error, expired token, or network failure. An unrun time-dependent step stays `INCONCLUSIVE` with `PENDING` in `notes`; `PENDING` is **not** a fifth classification.

For errors retain only numeric `code`/`error_subcode`, safe `type`, `is_transient`, and a safe trace identifier if present. Omit raw Meta error `message`/`description`. Review each header before copying it; `Date`, safe trace IDs, and redacted usage/limit metadata are candidates, while `Set-Cookie`, authorization material, and headers containing identifiers are excluded. Record media IDs and owner IDs only as aliases. For `media_url` and `thumbnail_url`, record **present/absent**, a safe host category if useful, response `Content-Type`, size and duration when safely measurable, and download success/failure. Never commit full URLs, URL query strings, source bytes, access tokens, app secrets, authorization codes, raw callback URLs, or private media content.

## B1 — Base media discovery

Call `GET https://graph.instagram.com/<version>/<IG_ID>/media` with the established Instagram User token. Record HTTP status, returned media **aliases and count**, paging shape (`paging` and `cursors`/`next` presence, without the full next URL), and reviewed relevant headers. If multiple pages are needed, make a separate record for each request and strip cursor values if they may contain sensitive data.

For each available example, classify discovery of an image post, Reel/video, and carousel **separately** using the returned IDs and observed media types or follow-up B2 results. A successful list with no Reel or carousel proves only that the listed examples were discoverable; those missing categories remain `INCONCLUSIVE`. Confirm separately that Story IDs are absent from `/media` when an active owned Story is available, without claiming that a finite sample proves a universal exclusion. The exclusion is a documented expectation, not a live result until tested.

## B2 — Known media retrieval

For each ID obtained legitimately from B1, call `GET https://graph.instagram.com/<version>/<IG_MEDIA_ID>?fields=id,media_type,media_url,thumbnail_url,timestamp,owner`. Exercise an image post, Reel/video, carousel root, and carousel child **when available**. Record each HTTP status and whether each field was present, null, or absent; alias `id` and `owner`. Record `media_type` and a coarse timestamp only if safe for committed evidence. A field error should be a separate sanitized observation; if necessary, retry with a smaller field set and record both calls.

If a URL is returned, test whether its content can be fetched with the development-only client and discard bytes after observing success/failure, `Content-Type`, and safe size metadata. Give the CDN fetch its own sanitized call record, using a host category and `REDACTED` path in `endpoint`. Do not store media permanently. An absent `media_url` is a valid documented outcome; classify that **specific URL availability** as `LIMITED` while retaining any independently successful metadata retrieval as `SUPPORTED`. Do not infer that all media of the same type share the observed behavior.

## B3 — Story discovery

Using the **same Instagram Login token**, call exactly `GET https://graph.instagram.com/<version>/<IG_ID>/stories`. Do not switch to Facebook Login, add Facebook permissions, or change host. Record HTTP status, Story ID aliases/count if returned, paging shape, selected headers, and, on error, only safe code/subcode/type/transience/trace metadata. Note the test account role, token age/validity, exact API version, and whether an active owned Story existed.

If this succeeds, classify this exact Story enumeration call `SUPPORTED` and set `documentation_gap: true`: the currently collected `/stories` reference does not establish Instagram Login support. If it fails and app setup, access level, token, or account conditions could explain the result, classify `INCONCLUSIVE`. Use `UNSUPPORTED` only after repeatable platform-level rejection with those conditions checked and documented. A successful empty response without an active Story does **not** prove active Story discovery. This was a Phase 7.0 blocking decision; the later live result below resolves it for the tested account and API version.

## B4 — Known Story retrieval

Proceed only when a Story ID becomes available legitimately, for example from successful B3 or a later Story-reply event in Experiment C. Call `GET https://graph.instagram.com/<version>/<STORY_MEDIA_ID>?fields=id,media_type,media_url,thumbnail_url,timestamp,owner` for one owned image Story and one owned video Story, when available. Record each separately: HTTP status, `media_type`, URL presence, timestamp presence, owner alias, safe error metadata, and reviewed headers. If a URL exists, fetch it development-only and discard bytes after recording download success/failure, `Content-Type`, safe size, and duration if safely measurable. Avoid full CDN URLs and media bytes in committed evidence.

If B3 fails but C supplies a valid Story ID, B4 may still test known-ID retrieval; it does **not** convert Story enumeration into supported. If no ID is available, B4 is `INCONCLUSIVE` with `http_status: null` and an explicit dependency note.

## B5 — Original versus licensed audio

If practical, compare an owned video with original audio against an owned video, Reel, or Story using Instagram licensed/copyrighted audio. Use known IDs and the B2/B4 retrieval shape, recording the media category, audio case (`original` or `licensed`), HTTP status, metadata presence, and `media_url` presence **without copying any URL**. If a URL exists, record only safe host category, content type, and fetch success/failure. Do not infer copyright status from URL presence alone, and do not treat an omitted `media_url` as an implementation bug. If either safe sample cannot be created, leave the comparison `INCONCLUSIVE`; one successful sample cannot establish a general guarantee.

## B6 — Story lifecycle

If practical, use an owned test Story and record its creation time as a coarse UTC time. Retrieve it while active, retry later, manually delete **one owned test Story**, then retry that known ID. Use a separate owned Story for a check after its 24-hour window expires. Record each attempt individually with elapsed time, HTTP status, safe URL presence/fetch result, and safe error metadata. Preserve any source/content URL only in ignored local test state if needed; never commit it. Source deletion or expiration is expected to remove CDN availability, but the exact outcome needs live observation.

Do not hold unrelated Phase 7.0 work for the 24-hour observation. Mark unrun later/deleted/expired checks `INCONCLUSIVE` with `PENDING` in the notes. No fixed `media_url` lifetime of 24 or 72 hours has been established; do not derive a polling interval, retention right, scheduler, or permanent storage plan from these observations.

## Gate and decision record

Before B starts, record the A1 decision and actual version in the evidence log. After B, the final [Phase 7 API contract](../PHASE_7_API_CONTRACT.md) must keep **media discovery, known media retrieval, Story enumeration, known image Story retrieval, known video Story retrieval, licensed-audio URL availability, and lifecycle** as separate rows. Link each classification to the corresponding run record; distinguish the documented baseline from live proof. Preserve the `/stories` documentation gap alongside the B3 success. Experiment C's Story-reply path remains a separate event-driven question; B3 enumeration does not prove the webhook contains Story context.

## Live Experiment B results

The earlier **2026-09-23** pass used the established long-lived Instagram Login token under `v25.0`, with `/me.user_id` aliased as `IG_ACCOUNT_A`. Both `/media` and `/stories` returned HTTP 200 with empty `data` arrays. That pass proved endpoint access but did not prove active media or Story enumeration. Its original records remain in [the evidence log](../evidence-log.md).

The **latest live results, supplied on 2026-09-24**, used the **same long-lived Instagram Login token** on `graph.instagram.com/v25.0`. The token had both granted scopes, `instagram_business_basic` and `instagram_business_manage_messages`; `instagram_business_basic` is the relevant media permission. No additional media, Story, Facebook Login, Page, or Facebook permissions were added. Exact request times, run ID, some Graph/fetch statuses, and headers were not supplied in the summary and remain unfilled in the [new evidence records](../evidence-log.md).

| Test | Latest live observation | Classification | Boundary |
| --- | --- | --- | --- |
| B1 `/media` discovery | HTTP 200; two media items returned | SUPPORTED | The observed IMAGE and VIDEO examples are supported; Reel and carousel discovery remain untested. |
| B2 known VIDEO `MEDIA_VIDEO_A` | `media_type: VIDEO`; `media_url` present; media fetch succeeded | SUPPORTED | One known VIDEO sample; no Reel-specific claim. |
| B2 known IMAGE `MEDIA_IMAGE_A` | `media_type: IMAGE`; `media_url` present; media fetch succeeded | SUPPORTED | One known IMAGE sample. |
| B3 active Story enumeration | HTTP 200; two active Stories returned using Instagram Login | SUPPORTED | `documentation_gap: true`; tested Business account and `v25.0` only. |
| B4 known VIDEO Story `STORY_VIDEO_A` | `media_type: VIDEO`; `media_url` present; media fetch succeeded | SUPPORTED | One active VIDEO Story sample. |
| B4 known IMAGE Story `STORY_IMAGE_A` | `media_type: IMAGE`; `media_url` present; media fetch succeeded | SUPPORTED | One active IMAGE Story sample. |
| B5 licensed/copyrighted audio | No safe sample tested | INCONCLUSIVE | No claim about URL presence for licensed audio. |
| B6 Story lifecycle/expiry | 24-hour follow-up not completed | INCONCLUSIVE | PENDING; no fixed `media_url` lifetime established. |

**Story catalogue import is FEASIBLE for the live-proven active IMAGE/VIDEO Story path using Instagram Login.** Active Story discovery, known IMAGE/VIDEO Story retrieval, `media_url` presence, and successful media fetch were observed for this Business account at `v25.0`. This is a feasibility conclusion, not a production implementation or a guarantee for all Stories. Experiment C may proceed; its Story-reply webhook context remains untested.
