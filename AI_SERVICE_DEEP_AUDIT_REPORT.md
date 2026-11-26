# SmartTijara AI Service Deep Audit — 25 October 2026

## Result and scope

The audit repaired two demonstrated customer-facing defects: terminal WhatsApp purchase state intercepting a fresh conversation, and recovery messages rewriting catalog names. It also removed an unused permissive model-call extractor and an unreachable WhatsApp epoch-validation branch, and simplified the canonical basket renderer's signature. Five production Python files changed; production code is 25 lines smaller than the task-start snapshot. No reviewer, dependency, service, database migration, prompt layer, or state machine was added.

This is not a claim that every possible conversation is correct. Unresolved order outcomes still deliberately block processing, and the expanded test selection exposed 42 pre-existing failures. Their exact names and failure behavior were reproduced against the task-start source. No production code was weakened to satisfy those tests.

No Java, Dashboard, configuration, deployment, live PostgreSQL/Redis, or running-service changes were made. No live provider requests, commits, pushes, stashes, resets, or branch switches occurred.

## Attribution and method

- The workspace already contained 64 modified tracked entries and 55 untracked entries. HEAD is not a chronological baseline for the latest work.
- Task-start source/test copies and 1,276 file hashes: `/tmp/smarttijara-deep-audit-baseline`. This audit's final patch is `/tmp/smarttijara-deep-audit-only.patch`.
- Prior recovery baseline: `/tmp/smarttijara-root-recovery-baseline`; prior task-only patch: `/tmp/smarttijara-root-recovery-only.patch`.
- Before this audit, `_load_wa_purchase`, `_resume_wa_purchase`, `_wa_safe_summary`, `_run_chat_generation`, and Java's expiry context function matched the earlier recovery baseline. The expiry bug predates the canonical-summary lifecycle correction.
- Two independent read-only reviews covered Instagram checkout/review policy and worker/response/catalog contracts. The additional final reviewer could not start because its usage allowance was exhausted; the final diff was reviewed directly instead.
- Classification preceded implementation. New behavioral tests were run red before the corresponding fixes. Inspections used focused source ranges, call-site searches, AST comparisons, existing reports and tests.

## Confirmed problems and corrections

### P1 — Expiry/cancellation intercepted current conversation

`main.py::_run_chat_generation` claims Redis state, loads Gateway context, reviews active purchase sources, and tries deterministic resumption before ordinary Single/Batch generation. Gateway `WhatsAppPurchaseService.context` clears a non-CONSUMED purchase aged at least 30 minutes and returns `NONE/PURCHASE_EXPIRED`.

Previously `_load_wa_purchase` wrote a CANCELLED tombstone even for an empty or UNKNOWN local basket, and `_resume_wa_purchase` returned the fixed expiry message without inspecting the current message. Merely deleting the reply would expose `_basket_current` rejecting that tombstone. The loader could also erase an unrelated ACTIVE selection when Gateway returned CANCELLED.

**FIXED AND TESTED:** Reconcile only an ACTIVE basket containing a bound quote. Cancellation must match its purchase ID; explicit Gateway expiry invalidates its bound quote. Reconciliation enters the existing EMPTY state, clears old items/delivery/quote/rejections, creates a fresh local purchase ID and resets commercial revision through the existing CAS write. Source digests and chronology remain intact. EMPTY, independent unquoted or differently bound ACTIVE work, and UNKNOWN are not indiscriminately reset. Current-turn cancellation still writes CANCELLED.

The unconditional expiry reply was removed from resumption. `_wa_safe_summary` now explains expiry when existing basket-status/checkout tools request it and no ACTIVE selection supersedes it. Greetings reach normal Gemini generation; fresh selections require existing mutation verification and a new unapproved canonical quote. An affirmative with old model-supplied items cannot reselect them when source review is UNCLEAR.

Receipt recovery for matching CONSUMED + unresolved ACTIVE/UNKNOWN remains deterministic and never reposts an order. Approved complete purchases retain their existing authorization path.

### P2 — Recovery formatting changed catalog identity

`basket_recovery._display_name` removed control characters, collapsed whitespace and truncated names to 96 UTF-8 bytes. `basket_clarification` and non-WhatsApp `shortage_reply` also truncated the whole reply. This could display an abbreviated or normalized product name, contradicting the exact merchant-catalog contract.

**FIXED AND TESTED:** Safe names are preserved byte-for-byte, including leading/repeated spaces, accents and combining characters. Names requiring sanitization are omitted, not rewritten. Shortage messages admit whole lines within their existing budget and always retain the correction options. An oversized clarification uses its generic question. WhatsApp uses the existing Darija wording and a bounded complete-name reply. The truncating `_bounded` helper was removed.

### P3 — Obsolete extraction and unreachable validation

`model_response.function_calls_from_parts` had no runtime caller: only an unused main import and its compatibility test. Current orchestration uses `inspect_model_response`, which validates the whole native response before exposing any calls. The legacy extractor and unused import were removed; mixed SDK/dictionary argument preservation is tested through the real strict parser.

`invoke_order_tools_to_gateway` returned unconditionally for WHATSAPP before a second WHATSAPP epoch-validation block. Only this dead block was deleted. Real source validation remains in request models, `source_identity`, Redis ownership and Gateway proof checks. The other-channel legacy adapter was retained.

`trusted_basket.render_basket_summary` accepted four unused context/language parameters despite intentionally rendering WhatsApp Darija. Its signature and all repository callers were simplified; arithmetic, byte bounds, exact names and approval wording are unchanged.

## Recent-function inventory and decisions

Each named function in a grouped row receives the single stated decision. Pure helpers are grouped where they share the same contract; nested callbacks are included under their owning function. KEEP means necessary with inspected contracts and relevant test coverage, not formal proof of all provider behavior. Locations refer to the final source; removed functions refer to the task-start snapshot.

| Function(s) / file | Original purpose | Callers / dependencies | State, effects and risk | Decision |
|---|---|---|---|---|
| `get_system_prompt`, `ChatRequest` — `main.py` | Channel instructions and typed source/context input | Single/Batch, worker; Pydantic | No authorization; prevents malformed source identity. High boundary risk | KEEP |
| `call_backup_llm`, `call_gemini_with_retry` — `main.py` | Bounded provider recovery and normalized tool protocol | Generation and semantic reviews; provider adapters | Network only in production; bounded retry/deadline/call budget. High | KEEP |
| `submit_order_to_gateway` — `main.py:3362` | Stable HTTP order contract and typed business outcome | WA adapter, Instagram READY; order gateway | Order POST; success requires validated receipt. High | KEEP |
| `_validated_purchase_intent`, `_validated_purchase_evidence` — `main.py` | Keep semantic proposals separate from application source evidence | Instagram preparation | Pure shape validation; cannot grant approval. High | KEEP |
| `_basket_state`, `_wa_purchase_context` — `main.py` | Read request-local structured state | Purchase/recovery helpers; ContextVar session | No I/O or independent authority. Low | KEEP |
| `_wa_purchase_api` — `main.py:3488` | Owned Gateway context/quote/review transport | Loader, quote, review and update helpers | Gateway POST; source identity and response verification. High | KEEP |
| `_load_wa_purchase` — `main.py:3518` | Synchronize authoritative lifecycle with candidate state | Generation wrapper; Gateway API, Redis store | Erroneous terminal tombstones and broad clearing repaired. High | FIX |
| `_review_wa_purchase` — `main.py` | Interpret genuine sources against an active quote | Generation wrapper; `review_sources`, Gateway review | One semantic proposal invocation plus source reviews; Gateway authorizes. High | KEEP |
| `_quote_wa_purchase` — `main.py` | Obtain and bind canonical pricing for selected items | Basket updates, order proposal | Gateway quote + Redis binding; only active quote IDs reusable. High | KEEP |
| `_wa_safe_summary` — `main.py:3606` | Render canonical quote or missing details | Existing status/update/order tools | Pure reply; relevant expiry moved here; terminal summaries remain invalid. High | FIX |
| `_basket_uncertain`, `_basket_current` — `main.py` | Prevent effects after ambiguity, stale source or loss of ownership | Generation and business-tool boundaries | Redis read; unresolved UNKNOWN still blocks conversation, documented below. High | KEEP |
| `_remember_basket`, `_close_basket` — `main.py` | Route structured candidate transitions through request-owned store | Recovery, checkout, order outcome paths | Redis CAS writes; wrappers centralize session replacement. High | KEEP |
| `_submit_basket_order` — `main.py:3674` | Preserve ambiguous outcome on cancelled in-flight submission | Both channels' order paths | Bounded shielded UNKNOWN write; never blindly retries POST. High | KEEP |
| `_basket_stock_rejection` — `main.py` | Preserve selected cart while refreshing shortage evidence | Quote/preparation/submission paths | Catalog lookup, candidate update, deterministic explanation. High | KEEP |
| `_checked_model_response` — `main.py` | Enforce strict native/terminal contracts before dispatch | Shared tool loop, final replies | No side effects; typed provider failure instead of malformed business execution. High | KEEP |
| `_update_wa_basket` — `main.py` | Persist explicit selection/edits and exact canonical recap | Shared `update_basket` dispatch | Catalog resolution, semantic mutation check, quote/store writes. High | KEEP |
| `_invoke_wa_order_proposal` — `main.py:3833` | Validate candidate continuity and consume approved purchase | Shared order adapter, deterministic approved resumption | Quote/order POST; delivery, current-source, stock and receipt boundaries. High | KEEP |
| `_resume_wa_purchase` — `main.py:3930` | Recover confirmed receipt or finish approved complete purchase | Generation wrapper | Expiry interception removed; receipt/approval paths retained. High | FIX |
| `_edit_pending_basket` — `main.py` | Structured Instagram candidate edit/clarification | Shared tool loop | Seller-owned replacement lookup, fenced state update. High | KEEP |
| `prepare_checkout_to_gateway` — `main.py:3983` | Resolve complete selection and prepare canonical Instagram quote | Shared prepare dispatch; cart review, Gateway | Never creates order; preserves initial/successor ingress proof. High | KEEP |
| `review_checkout_turn` — `main.py:4175` | Propose confirmation/change against sent canonical recap | Eligible Instagram awaiting-confirmation entry | Model proposal + Gateway review, never standalone approval. High | KEEP |
| `invoke_order_tools_to_gateway` — `main.py:4248` | Shared Single/Batch order normalization/dispatch | Shared tool loop | Unreachable second WA block removed; actual source checks retained. High | SIMPLIFY |
| `_run_chat_generation` — `main.py:4361` | Per-turn budget, state session, lifecycle and failure accounting | Single and Batch entry points | Redis claim; bounded generation, metrics/fallback. High | KEEP |
| `_continue_chat_tools` and nested review/model callbacks — `main.py:4639` | Bounded read continuations and one terminal business operation | Single/Batch generation | Validates all proposed tools before dispatch, deduplicates searches, enforces shared budget. High | KEEP |
| `_chat_with_agent`, `chat_with_agent_batch`, `_chat_with_agent_batch` — `main.py` | Channel orchestration and chronological request construction | Worker/API, generation wrapper | Context/catalog/history, model and tool calls; same WA lifecycle wrapper. High | KEEP |
| `_field`, `_uuid`, `_number`, `_text`, `_items`, `_delivery`, `_shortages`, `_reason`, `_rejected` — `pending_basket.py` | Strict serializable candidate/source data | Store decode/save paths | Pure validation; exact identity, numeric/length bounds. High | KEEP |
| `_commercial_items`, `_commercial_quote`, `_extend_legacy`, `_encode`, `_unique_object`; `PendingBasketTurn` properties — `pending_basket.py` | Stable comparison, migration and bounded state serialization | Store operations | Schema-1 compatibility; no purchase approval stored. Medium | KEEP |
| `PendingBasketStore.__init__`, `_identity`, `_sources`, `_decode` | TTL and seller/customer/channel/epoch ownership | Claim/write operations | Reject malformed, stale, duplicate and cross-owner data. High | KEEP |
| `PendingBasketStore._write`, `claim_turn`, `current` | Compare-and-set, chronology, terminal reset, ownership checks | Every candidate state operation | Real Lua CAS/TTL; source replay remains blocked. High | KEEP |
| `PendingBasketStore.save`, `set_selection`, `bind_quote` | Preserve candidate lines and bind valid commercial snapshot | Selection, recovery, quote helpers | Current owner only; terminal/UNKNOWN cannot become editable through save. High | KEEP |
| `PendingBasketStore.close` — `pending_basket.py:413` | Clear known terminal data or retain uncertain outcome | `_close_basket` | Adds existing EMPTY target for verified historical reconciliation; rejects UNKNOWN/PREPARED reset. High | FIX |
| `source_identity`, `verified_context` — `whatsapp_purchase.py` | Match genuine current source and valid Gateway response | WA transport and submit path | Pure contract validation; mixed epochs/forged sources rejected. High | KEEP |
| `canonical_summary`, `quote_items` — `whatsapp_purchase.py` | Expose only active canonical summaries/items | WA quote/render/synchronization | QUOTED/APPROVED summary restriction preserved. High | KEEP |
| `_unique_object`, `parse_decisions`, `_review_json_default`, `review_sources`, `review_mutation` — `whatsapp_purchase.py` | Strict semantic proposals using genuine sources | WA active review and explicit mutation | Bounded model invocations; no historical approval inference. High | KEEP |
| `_identifier`, `_amount`, `_money`, `_name`, `_selected`, `validate_gateway_quote` — `trusted_basket.py` | Validate commercial shape, arithmetic, identities, exact names | Quote/cache/render boundaries | Pure; strips authorization metadata. Prevents corrupt display/cache, not duplicate authorization. High | KEEP |
| `render_basket_summary` — `trusted_basket.py:122` | Deterministic approved basket recap | `_wa_safe_summary`; test fixture | Removed unused arguments; exact Darija/name/amount behavior retained. Medium | SIMPLIFY |
| `_identifier`, `_text`, `_delivery`, `_alias`, `_candidate`, `_state_items`, `_shortage_rows` — `basket_recovery.py` | Validate owned candidate and shortage evidence | Merge/edit/context/replies | Pure bounded parsing; ACTIVE only, no historical cart reconstruction. High | KEEP |
| `basket_context`, `merge_basket_candidate`, `edited_basket`, `current_shortages` — `basket_recovery.py` | Preserve unaffected lines and identify current shortage/target | Prompt, prepare/order/edit paths | Candidate-only context; refreshed stock, no silent quantity reduction. High | KEEP |
| `_display_name`, `basket_clarification`, `shortage_reply` — `basket_recovery.py` | Safe customer-visible recovery explanation | Edit/stock recovery | Exact-name preservation and whole-line bounds repaired. Medium | FIX |
| `_bounded` — prior `basket_recovery.py:280` | Truncate recovery text to byte budget | Formerly name/clarification/shortage rendering | Could split catalog names; callers now select complete text/lines. Medium | REMOVE |
| `ModelFunctionCall`, `ModelResponse`, `_value`, `_json_value`, `inspect_model_response`, `_unique_object`, `validate_reply_envelope` — `model_response.py` | Entire-response validation and safe diagnostics | Provider, tools and semantic reviews | Pure; rejects malformed/mixed/truncated output before effects. High | KEEP |
| `function_calls_from_parts` — prior `model_response.py:12` | Legacy permissive extraction | No runtime caller; unused import and compatibility test | Superseded by whole-response inspection; no side effects. Medium | REMOVE |
| `_change_polarities`, `intent`, `guard_tool` — `conversation_intent.py` | Conservative negation/current-basket/target veto | Shared tool loop and basket proposals | Never grants consent; guard may replace/remove proposed order number. High | KEEP |
| `normalize`, `order_numbers`, `explicit_target`, `authoritative_order_choices`, `product_target`, `clarification` — `conversation_intent.py` | Resolve explicit historical-order targets | Tool guard | Authoritative choices; model cannot invent latest order target. High | KEEP |
| `final_fragment_quantity`, `apply_fragment_quantity`, `fragment_header`, `message_order_key` — `conversation_intent.py` | Preserve chronological quantity correction and source metadata | Worker, Single/Batch adapters | One-line target only; ambiguity remains clarification. High | KEEP |
| `CartReview`, `_value`, `_unique_object`, `_response_classification`, `_history_data`, `_product_id` — `checkout_response_policy.py` | Typed, bounded semantic review contracts | Cart/informational review | Pure; technical failure differs from incomplete cart. High | KEEP |
| `review_cart_completeness` — `checkout_response_policy.py:165` | Detect requested items Gemini omitted | Preparation callback | One remaining-budget invocation; Gateway cannot infer omissions. High | KEEP |
| `review_informational_reply` — `checkout_response_policy.py:138` | Veto unsupported checkout claims in Instagram prose | Ordinary final reply path | One remaining-budget invocation; not reached for terminal preparation/READY results. High | KEEP |
| `checkout_response_clarification`, `catalog_information_reply` — `checkout_response_policy.py` | Safe response when semantic review cannot permit prose | Instagram final-reply policy | Deterministic, bounded exact catalog facts; no order authorization. Medium | KEEP |
| `gateway_failure_outcome`, `canonical_uuid`, `validated_order_receipt`, `validated_receipt_amount`, `canonical_checkout_context` — `checkout_context.py` | Validate HTTP, lifecycle, ownership and receipt contracts | Prepare/review/order/worker paths | Pure; technical ambiguity never becomes business success. High | KEEP |
| `instagram_receipt_reply`, `existing_order_reply`, `order_outcome` — `checkout_context.py` | Render backend-backed success or specific rejection | Both channels' business boundaries | No model call; no success without valid receipt. High | KEEP |
| `image_unavailable_reply`, `instagram_product_image`, `instagram_order_receipt`, `instagram_image_delivery_content` — `instagram_reply.py` | Validate media/receipt/ack descriptors | Worker dispatch and remembrance | Pure; real delivery remains Gateway-owned. High | KEEP |
| `ChatWorker._execute_batch`, source/fallback metadata changes — `chat_worker.py` | Debounce, source epoch/timestamp forwarding, safe outcomes | WhatsApp queue | Single/Batch identity and sent-history discipline. High | KEEP |
| `ChatWorker._execute_instagram_batch` dispatch-error branch — `chat_worker.py:1385` | Bound claimed source to outbound media/receipt | Instagram queue; Gateway send | Pre-send refusal and ambiguous delivery are conflated; coordinated follow-up below. High | FIX |

## Integration verification

| Boundary | What was established | Evidence level |
|---|---|---|
| Gateway purchase/order DTOs | Canonical IDs/fingerprints, status/reason contracts, source identity, initial/successor proposals, delivery and result shapes remain compatible. Java remains sole authorization/stock/transaction/idempotency authority | Python mocked HTTP contract tests plus Java source/test inspection; Java suites not rerun |
| Redis | Existing schema/TTL preserved; EMPTY reset retains digests and chronology; stale CAS cannot clear newer selection; UNKNOWN cannot be reset; seller/customer/channel/epoch ownership preserved | In-memory regression tests and actual disposable Redis Lua/TTL/concurrency tests |
| WhatsApp/Evolution | Single and Batch share terminal reconciliation, current source and mutation checks. Greeting/product behavior reaches normal generation; receipt recovery stays deterministic | Mocked orchestration/worker tests; no live delivery |
| Instagram/Meta | Initial source-bound intent, successor evidence, cart omission review, READY fast path, receipt/media metadata and duplicate-source behavior retained | Mocked channel/worker/checkout tests; no live Meta or model validation |
| Catalog/Dashboard | Catalog resolution and quote validation retained; deterministic recovery/summary rendering preserves exact safe names and official amounts | Pure renderer, grounding and mocked catalog tests; Dashboard unchanged |
| Seller notifications | Transactional order notification reservation, ownership and idempotency paths inspected; no code touched | Java source and existing test inspection only |

The review layers are not duplicates: mutation review asks whether the customer selected these precise changes; cart review asks whether the selected lines omit a request; confirmation review interprets approval of a sent quote; informational review vetoes unsupported commercial claims in prose. Gateway separately verifies source chronology and transactional authority. Python quote validation protects displayed/cached data, not a second commercial authorization system.

## Validation and performance

- Task-start focused baseline: **148 passed**.
- New terminal-conversation tests before correction: **21 failed, 5 passed**. These exposed the expiry reply, blocked same-turn selection, unrelated ACTIVE clearing and UNKNOWN erasure.
- Focused lifecycle/response/quote suites after changes: **244 passed** (includes the added affirmative-old-items and real-Redis cases).
- Exact-name tests before correction: **8 failed**.
- Recovery/name/lifecycle adjacent suites after correction: **250 passed**.
- Final broad result: **1,769 passed, 42 failed, 89 skipped, 2 warnings** across 43 selected files, in 51.63 seconds. All 37 new test cases (29 lifecycle/CAS and eight exact-name cases) passed. The preceding expanded run was **1,759 passed, 42 failed, 89 skipped** before the last ten cases were added.
- All 42 final failures were reproduced with identical case names against the exact task-start production snapshot: **39 failed/80 passed** in the first comparison and **3 failed/16 passed** in amendment comparison. The broad suite is therefore not green; this audit introduced no additional failing case in that selection.
- The 89 skips are 84 optional historical differential cases without the Phase-2 snapshot and five catalog PostgreSQL cases requiring a disposable DB harness. They are not passes.
- No fresh Java test count is claimed. Earlier reports' 581 Java passes are historical evidence only. Live Gemini/Evolution/Meta and production end-to-end behavior remain unverified.

Tests use the previously inspected `/tmp/smarttijara-root-recovery-tests.sh`: a read-only source mount, network-disabled disposable container, synthetic credentials, offline cached test wheels, blocked sockets, and explicitly admitted disposable Redis subprocesses. Repository-wide DB-seeding conftest is disabled. No full application build or live database fixture was run.

The greeting/expiry-status tests measure one normal semantic model invocation; fresh selection uses existing interpretation and mutation verification. Expiry rendering adds no reviewer or model continuation. Receipt recovery still requires zero model calls. **No model-call, token or wall-clock latency saving is claimed** from deleting code that was already unreachable. Correct greetings necessarily replace the former erroneous zero-call reply. Production source shrank by 25 lines; tests grew to cover the repaired behavior.

### Existing failing contracts — unchanged by this audit

| File | Failures | Evidence / reason |
|---|---:|---|
| `test_order_amendment.py` | 3 | Old Arabic success/duplicate wording assertions differ from current Darija replies; source behavior identical in baseline |
| `test_conversation_intent.py` | 9 | Legacy order-creation fixtures omit the now-required owned purchase approval path; no submission occurs |
| `test_order_reply_history.py` | 24 | Legacy proofless checkout fixture expects French/English WA success/rejection; current owned purchase path rejects before its fake receipt |
| `test_ai_order_epoch.py` | 6 | One incomplete Instagram receipt fixture; three legacy rejection-code assertions; two worker fixtures return an order receipt for the newly required purchase-context request and assert the obsolete absence of `sourceMessageId` |

These need a deliberate fixture/contract migration retaining their original history/source assertions. They were left unchanged rather than relabeled as passes. The exact 42 case names are stored in `/tmp/smarttijara-deep-audit-existing-failures.txt`.

## Remaining risks and follow-ups

1. **RECOMMENDED BUT NOT IMPLEMENTED — UNKNOWN conversational blocking.** `_basket_current` still blocks an unresolved outcome before ordinary generation. This is not a historical completed basket, and there is no proof that a submission failed. Safe conversational-only access would require proving every mutating path remains fenced; this audit retains the existing protection. Matching validated CONSUMED receipt recovery remains available. New sources renew the local TTL, so continuing messages can prolong this state.
2. **BLOCKED BY MISSING EVIDENCE — legacy/unbound basket provenance.** A local ACTIVE candidate without a quote can be genuine intake, a migrated schema-1 candidate, or a candidate whose authoritative expiry response was lost. Gateway expiry removes its purchase and the next context may be plain NONE; the expired ID is not returned. This patch preserves unbound candidates and grants no approval. Stronger automatic clearing needs source-bound Gateway terminal identity evidence; broader intent regex or transcript replay cannot establish it.
3. **RECOMMENDED BUT NOT IMPLEMENTED — Instagram pre-send media rejection.** `ConversationAiTurnService.sendProductImage` can reject media/catalog/download preparation before the durable outbound reservation, while `ChatWorker` treats any failure after setting `dispatch_started=True` as potentially sent. A definitely unsent image request can therefore leave the claim generating until expiry. Do not retry an ambiguous send. Required additive contract: Gateway returns a machine-readable, request/source-bound `NOT_ATTEMPTED` outcome for proven pre-reservation failures; Python may then finalize/fallback using the same claim. Deploy Gateway support first, then the Python consumer; older Gateway responses keep conservative no-resend behavior. No coordinated service rewrite was made.
4. **BLOCKED BY MISSING EVIDENCE — historical `ahe` loop.** The repaired phone-normalization defect remains protected, but the old incident cannot be attributed without sanitized transition/source evidence. No speculative approval change was made.
5. **RECOMMENDED BUT NOT IMPLEMENTED — 42 stale regression contracts.** Update their fake transport/proof fixtures and intentional channel wording separately, preserving source/history assertions; do not weaken source-bound approval to make them pass.
6. **NOT VERIFIED WITH LIVE PROVIDERS.** Mocked model decisions prove routing and commercial boundaries, not real Darija interpretation, actual provider output distribution, media delivery or production latency.

## Final architecture assessment

1. **Simpler?** Yes, narrowly: two helpers and one dead block removed, four unused renderer arguments removed, no new orchestration layer; net 25 fewer production lines.
2. **Unnecessary recent functions?** The permissive extractor was obsolete after strict inspection took over. The byte-slicing helper violated exact-name requirements. The second WA epoch block was unreachable. No evidence justified removing the Instagram reviewers or quote/store validators.
3. **State responsibility consistent?** Improved for proven historical terminal quotes. Gateway remains authoritative, Redis remains a fenced candidate cache. Unbound legacy provenance and UNKNOWN outcomes remain explicit limitations.
4. **Can history still hijack conversation?** The tested expiry/cancellation greeting and fresh-selection paths no longer do. Unresolved UNKNOWN and matching receipt-recovery paths can still preempt conversation; a blanket guarantee would be false.
5. **Duplicate validation/review?** Representation/ownership checks exist at trust boundaries for different reasons. No duplicate model review was established on the same terminal path. No speculative reviewer removal was performed.
6. **Cross-channel consistency?** Shared parser, candidate/CAS boundaries, catalog identity and stock recovery are covered. Channel-specific consent, delivery phone provenance, canonical READY and media behavior remain intentional.
7. **Before real-world verification?** Migrate the 42 stale test contracts; run the five catalog DB cases and relevant Java transaction suites in disposable infrastructure; review coordinated media-error contract work. Then use explicitly authorized synthetic accounts/seller/catalog to verify actual Darija, sent-summary approval, delivery, receipts and duplicates. No such live run was performed here.

## Evidence files

- Plan: [2026-10-25-ai-service-deep-audit.md](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/superpowers/plans/2026-10-25-ai-service-deep-audit.md)
- Lifecycle regression tests: [test_terminal_purchase_conversation.py](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_terminal_purchase_conversation.py)
- Logs: `/tmp/smarttijara-deep-audit-baseline-tests.log`, `-red.log`, `-focus-green.log`, `-final-focused.log`, `-names-red.log`, `-names-green.log`, `-final-regression.log`, `-extra-baseline.log`, `-amendment-baseline.log` (all share the `/tmp/smarttijara-deep-audit` prefix).
- Patch and integrity comparison: `/tmp/smarttijara-deep-audit-only.patch`, `/tmp/smarttijara-deep-audit-integrity.json`.

Final integrity verification compared all 1,276 original file hashes: ten intended Python/source-test files changed, no original file was removed, and no unrelated original file changed. New authored files are this report, the lifecycle regression file and the implementation plan (the plan directory is Git-ignored). The patch includes all three new files.
