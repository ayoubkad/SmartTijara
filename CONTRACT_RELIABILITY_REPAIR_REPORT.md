# SmartTijara — Contract reliability repair

Validation completed on 2026-10-29. Scope: the four corrections requested in the root-cause contract repair specification. Changes remain in the working tree; no commit, push, deployment, business-service restart, live provider call, or production-data operation was performed.

## A. Executive Summary

| Correction | Outcome | Delivered behavior |
|---|---|---|
| A — Infrastructure errors | **FIXED AND TESTED** | Recognized technical Gateway codes remain technical failures; opaque failures remain uncertain; no automatic order resubmission. |
| B — Monetary precision | **FIXED AND TESTED** | Monetary JSON is decoded before binary floating-point loss; canonical prices remain exact decimal strings through baskets and Java `BigDecimal`. |
| C — Instagram media | **FIXED AND TESTED** | Gateway proves and finalizes a source-bound pre-send rejection; Python accepts only matching proof. Ambiguous sends remain non-replayable. |
| D — WhatsApp outbound | **FIXED AND TESTED** | A committed, source-unique PostgreSQL reservation precedes dispatch. Automatic text retries, post-attempt media fallback, worker error fallback and delayed resends are removed. |

The selected regression set ends with **1,590 Python passed, 0 failed, 84 skipped**, combining the broad run with focused reruns by unique test identity. Java: **858 passed, 4 failed, 0 skipped** out of 862. The four Java failures are pre-existing HTTP-harness deficiencies, detailed below; this is not an all-green repository claim.

## B. Root Causes

| Incident | Exact root cause and principal files | Correction | Verification |
|---|---|---|---|
| Technical failure blamed on checkout data | `checkout_context.py` classified `PURCHASE_STATE_UNAVAILABLE` / `PURCHASE_AUTH_UNAVAILABLE` as business reasons; preparation/context callers in `main.py` could lose the technical reason. | Separate recognized infrastructure codes, preserve their reason, and return neutral transient responses without discarding the basket or claiming that no earlier order exists. | `test_gateway_failure_reliability.py`; Java exception serialization and PostgreSQL order/stock/notification rollback assertions. |
| Price drift | Default response JSON decoding and explicit `float` conversions in quote/basket/order preparation lost authoritative decimal digits. | Shared exact Gateway JSON decoder; canonical string prices in `trusted_basket.py`, `whatsapp_purchase.py`, `pending_basket.py`, `basket_recovery.py`, `order_gateway.py`, `main.py` and claim ingestion in `chat_worker.py`. | Real numeric receipt JSON, persisted basket round trips, invalid-precision rejection and eight Java→Python→Java probes. |
| Instagram pre-send ambiguity | Python's dispatch-started flag could not distinguish failed catalog/media preparation from an attempted provider send. Gateway did not return a bound proof after terminalizing the owned claim. | `ConversationAiTurnService` finalizes a verified pre-send rejection; `InternalChatController` emits additive proof; `instagram_reply.py` verifies it before the worker consumes it. Reconnect invalidates pending claims under conversation locks. | Service/controller tests, 58 PostgreSQL turn tests, stale/reconnect races, forged-proof tests and actual Java response→Python verification. |
| WhatsApp duplicate risk | Spring text retry, media fallback after attempted send, worker error fallback and source-less delayed retry could resend after a lost acknowledgment. Redis dedup did not prove durable provider non-acceptance. | `ConversationService` reserves the existing source-unique message row before sending; `EvolutionApiService`, `FailedAgentReplyService` and the worker perform no ambiguous resend. | 18 durable PostgreSQL cases, transport/worker failures, 40 dispatch unit cases, 33 seller-notification PostgreSQL cases and V49→V50 migration verification. |

## C. Contract Changes

| Boundary | Original → corrected contract | Validation and compatibility |
|---|---|---|
| Gateway errors → Python | Fixed technical codes could become business rejection → `TRANSIENT_FAILURE` with the recognized reason. Unknown 400/409/422/5xx bodies remain `AMBIGUOUS`; 429 is transient. | Allowlisted machine codes only; arbitrary error text is not propagated. Existing receipt validation, owner checks and no-retry behavior remain. Gateway error JSON itself is unchanged. |
| Python → Java money | `agreedUnitPrice: 19.99` from a float → `agreedUnitPrice: "19.99"`. | Existing Java `BigDecimal` DTO accepts both forms. Gateway numeric responses remain compatible with existing clients; new Python uses `response.json(parse_float=str)` at ingress. |
| Instagram image result | Header/status or thrown error without sufficient proof → HTTP 200, `X-SmartTijara-Reply-Outcome: NOT_ATTEMPTED`, plus the bound `dispatch` object below. | Requires the owned conversation, claimed request and canonical source; no prior outbound reservation may be contradicted. Missing, malformed or mismatched proof remains uncertain in Python. |
| WhatsApp AI reply | Legacy source-less requests could reach dispatch → conversation ID, nonnegative AI epoch and source message ID are mandatory. | Seller/channel/phone, current source, epoch and eligible status are checked under the conversation lock before reservation and before send. Legacy unbound clients receive 400. `QUEUED` still means scheduling acknowledgment, not delivery. |

Instagram proof example, with identifiers and image fields copied from the validated request:

```json
{"dispatch":{"outcome":"NOT_ATTEMPTED","channel":"INSTAGRAM",
"sellerId":"<seller UUID>","conversationId":"<conversation UUID>",
"sourceMessageId":"<source>","requestId":"<request UUID>",
"intent":"PRODUCT_IMAGE","productId":"<product UUID>",
"mediaUrl":"https://catalog.example/image.jpg","mediaType":"image",
"reason":"MEDIA_PRE_SEND_REJECTED"}}
```

The proof relies on the authenticated internal Gateway boundary, not on a client-supplied claim. Python checks every binding field, outcome, channel, intent and reason. Extra response fields are tolerated; a header alone is insufficient. Existing `SENT` delivery responses are unchanged.

## D. Monetary Precision

Authoritative values are validated as exact decimals before arithmetic or formatting. Two-decimal strings are carried through quote selection, basket storage/merge and order submission. Already-lossy authoritative floats are rejected; converting their shortened decimal spelling cannot recover the original amount. Untrusted candidate numeric inputs retain their explicit normalization path and still undergo Gateway commercial validation.

Actual Java serialization → Python quote/order adapter → Java `OrderItemRequest` tests passed for `180.00`, `235.00`, `360.00`, `0.01`, `0.10`, `19.99`, `0.00` and **`90071992547409.93`**. They also preserve quantity, product ID and exact merchant name, including whitespace and accents. Numeric receipt and Instagram claim JSON are separately tested before parsing. Existing tests cover multiple quantities, exact totals, the 15% discount ceiling, zero price and invalid/excess precision. No rounding or changed discount policy was introduced.

New Python reads old numeric pending-basket entries and normalizes their candidate prices. **Old Python cannot safely read newly written string-price baskets.** Shared Redis ownership/CAS rules and the 30-minute TTL are unchanged; Python revisions must not overlap on those keys during cutover or rollback.

## E. Instagram Reliability

Catalog lookup, configuration, image preparation/download and final local validation failures can yield `NOT_ATTEMPTED` only after the Gateway finalizes the owned claim transaction. A competing prior reservation or handled source cannot be overwritten by a later preparation failure. A failed finalization commit cannot produce proof.

Immediately before provider invocation, the Gateway rechecks the source and connected integration. Reconnect locks the affected conversations and invalidates pending claims before advancing connection generation. Concurrent workers, stale requests and cross-seller requests remain fenced. Tests cover rejection before reservation, a failure after reservation but before invocation, a preparation failure racing an accepted send, and reconnect during preparation.

Once the provider boundary is entered, rejection/timeout/lost acknowledgment remains conservatively `UNKNOWN`; Python neither sends replacement text nor replays business work. Valid proof is terminal: it does not cause a second failure POST, resend or presented-product memory update. Existing successful media acknowledgment behavior remains.

New Python with an old Gateway remains conservative because old responses lack complete proof. An old consumer does not benefit from the new classification; the new Gateway nevertheless owns finalization and reservation protection. Neither `SENT` nor `NOT_ATTEMPTED` proves recipient delivery or purchase approval.

## F. WhatsApp Reliability

The stable logical identity is the seller-owned conversation and genuine customer source, enforced by the existing partial unique index on `(conversation_id, source_message_id)` for AI rows. The reserved row stores its local request ID and epoch. A new epoch does not permit replay of the same source; identical text on a different legitimate source remains deliverable.

Reservation commits as `SENDING` in an independent transaction before provider invocation. A second transaction locks and revalidates the conversation, then records:

| Durable result | Meaning |
|---|---|
| `FAILED / NOT_ATTEMPTED` | A local pre-send fence failed after reservation. |
| `FAILED / OUTCOME_UNKNOWN` | The adapter did not establish acceptance. This conservatively includes some adapter-local failures before network transmission. |
| `SENT` | A validated provider acknowledgment was received; recipient delivery is not established. |
| `SENT / ACCEPTED_HISTORY_FAILED` | Acceptance was known, but subsequent history work failed and this result could commit. |
| Remaining `SENDING` | Crash or failed result commit; acceptance may be unknown. The reservation is never reclaimed automatically. |

`V50__whatsapp_durable_outbound_intents.sql` is necessary: the old message schema required an Instagram integration, so it could not store a WhatsApp reservation. V50 reuses that table, preserves Instagram defaults and its integration foreign key, adds an unconditional seller/conversation/channel foreign key, and constrains WhatsApp epoch/source/status fields. The forward migration test verifies old Instagram data and prior Flyway history are preserved.

Text dispatch uses the one-attempt adapter. Media can fall back to text only when its URL is rejected before any image request; attempted media failures cannot trigger fallback. The delayed-reply service retains failure evidence and retires historical source-less records without sending them. `resolved` on those records means terminal/non-replayable, not delivered. Worker HTTP/transport failures no longer cause another managed-error message.

The cached installed Evolution image was inspected without starting it: `evoapicloud/evolution-api:v2.3.7`, image ID `sha256:1bd8afc4a6cf48822e6cf02469aeae7bd35a12a6b616eacd1291926307f4d339`. Its inspected text path exposes no usable client idempotency key and passes no application message ID into the underlying send. The application has no authoritative lost-ack status recovery contract here. Evidence is retained in `evolution-version-evidence.txt` and `evolution-send-source.txt`.

**Actual guarantee:** at most one application dispatch per durable WhatsApp AI source identity, while its reservation is retained. This is not provider exactly-once or recipient delivery. A crash after reservation may suppress a message that was never sent. Without authoritative non-attempt evidence, manual or automated replay would weaken the guarantee.

Seller notifications keep their separate order-bound reservation and one-attempt transport. Notification failure cannot recreate the order or repeat its stock effects; order idempotency and notification identity remain independent.

## G. Testing

Tests used installed dependencies, disposable PostgreSQL/Redis and mocked provider/model transports. The Python harness excludes the project conftest that seeds a default database, disables external networking and only permits Redis ports it starts. Java uses the isolated validation POM and explicitly selected Python interpreter. No dependency installation or image pull was required.

| Evidence | Passed | Failed/errors | Skipped |
|---|---:|---:|---:|
| Broad Python run, before correcting HTTP test doubles | 1,523 | 67 | 84 |
| Four affected Python suites after fixture correction | 203 | 0 | 0 |
| Three suites importing the corrected fixture | 106 | 0 | 0 |
| **Python unique latest result, not a sum of reruns** | **1,590** | **0** | **84** |
| **Java broad selection, 26 classes** | **858** | **4** | **0** |

All 67 Python failures were caused by test doubles whose `.json()` signature rejected the decoder's `parse_float` argument. Only those doubles were adapted; assertions were retained. The 84 skips are existing differential comparisons requiring an unavailable `SMARTTIJARA_CHAT_REFERENCE_MAIN` Phase 2 snapshot. They are not executed coverage. A dependency deprecation warning remains.

PostgreSQL results include WhatsApp purchase **65**, checkout context **264**, Instagram turn **58**, WhatsApp outbound **18**, channel locking **14**, seller notification **33**, and V50 forward migration **1**, all passing. They exercise competing claims, committed reservation visibility, owner/source/epoch rejection, provider acknowledgment loss, process failure, result-commit failure, reservation failure and no duplicate order/stock/notification effects. Real Redis CAS/debounce/fallback coverage passed; the broad Python harness started 36 disposable Redis instances and blocked eight non-test connection attempts. Focused reruns started two more and blocked none.

Cross-service proof includes eight real Java→Python→Java money cases, actual Java Instagram response consumption by Python, Java exception JSON assertions and one passing existing real-HTTP Instagram order/duplicate case. These tests used actual serialization, not only hand-built dictionaries.

The four current Java failures are all in `OrderAdapterHttpPostgresCompatibilityTest`:

- Three legacy WhatsApp fixtures omit required purchase-source proof, so the Gateway correctly returns `PURCHASE_SOURCE_REQUIRED` before their older expected order/stock/state result.
- The Arabic preparation AST probe omits the existing `_basket_current` helper and raises `NameError`.

These match the task-start findings; authorization checks and unrelated fixtures were not weakened. Older amendment/idempotency/eligibility failures from the initial audit were outside this final selection and are not presented as newly rerun results. No new regression remains in the executed selection.

Evidence directory: [docs/reliability-evidence-2026-10-28](docs/reliability-evidence-2026-10-28). Key artifacts are `final-validation-summary.json`, `final-python*.log/xml`, `final-java.log`, `final-java-xml/`, focused C/D red/green logs, `group-d.patch`, `c-java-completion.patch`, and `money-test-fixture-compatibility.patch`.

**Evidence limitation:** original task-start and A/B snapshots/logs under `/tmp` were purged between sessions. Historical red/green counts are therefore not substituted for retained evidence. Current broad validation covers the repairs; retained resume/after-C/after-D snapshots distinguish subsequent changes. The C patch covers only completion after resume, not all original C edits. `final-scope-check.json` confirms no resumed-baseline file was deleted and Dashboard files are unchanged; `.hippo/hippo.db` changed externally and was excluded. A complete task-only patch must not be reconstructed from Git HEAD because substantial user changes predate this work.

## H. Performance and Complexity

No additional model call or provider send is introduced. Unsafe retries and fallback sends are reduced. WhatsApp gains a committed reservation transaction and result transaction with database/Redis fencing; its conversation lock remains held across the bounded provider call, which can delay competing work on that conversation. V50 adds columns, constraints and an owner/channel index to an existing table. Instagram reconnect now serializes against affected conversation sends.

No general messaging framework, extra reviewer or comprehensive new state machine was added. No performance benchmark was run; latency, storage and lock-cost improvements are not claimed. The focused independent D review found no actionable correctness defect and confirmed the guarantee limitations above.

## I. Outstanding Risks

- Provider acceptance after lost acknowledgment cannot be reconciled automatically with the available adapter contract. Durable uncertain rows remain non-replayable; real recipient delivery was not verified.
- Retaining durable source identities is part of the guarantee. Purging or manually resetting uncertain reservations can allow duplicates.
- V50 must exist before new WhatsApp dispatch code runs. Real production migration lock duration and existing-data health were not measured; only disposable forward migration was verified.
- Old Gateway instances still contain unsafe retry behavior. A mixed Gateway fleet cannot provide the new guarantee until old dispatchers, queued work and retry schedulers are drained.
- Python basket representation requires coordinated replacement or a full existing-basket TTL drain. Rollback has the same compatibility boundary.
- Four pre-existing Java harness failures and 84 unavailable-snapshot Python comparisons remain. The original temporary baseline artifacts are unavailable.

## J. Deployment Compatibility — Documentation Only

1. Plan the Gateway replacement and apply V50 through the normal migration process before enabling new dispatch code. Drain old outbound work and old retry schedulers; do not concurrently rely on old Gateway senders for the new safety guarantee. V50 remains compatible with existing Instagram inserts through its default channel and preserved constraints.
2. Complete Gateway rollout first. This establishes the durable WhatsApp reservation and the authoritative Instagram pre-send response before a new Python consumer uses either contract. Very old source-less WhatsApp clients will be rejected and must be upgraded.
3. Replace Python workers as a coordinated set. New code can read legacy numeric baskets, but old workers must not read newly written string-price baskets. If overlap cannot be prevented, allow the existing 30-minute pending-basket TTL to drain before cutover; do not delete business state as a shortcut.
4. For rollback, retain V50 and durable reservations. Returning to old senders loses the retry-safety guarantee; returning to old Python requires the same basket-format drain. Do not replay `SENDING`/uncertain rows to compensate for deployment interruptions.

No rollout, restart or live-message validation was performed.
