# Contextual purchasing repair — 29 October 2026

Implemented and locally verified the contextual selection, Instagram intake and unsolicited-media corrections. No Gateway source, migration, monetary representation, transport retry policy or business service changed. No commit, push, deployment, live Gemini call, real order or external provider message occurred.

## A. Confirmed causes and evidence limits

| Incident / path | Confirmed defect | Responsible function | Correction | Evidence |
|---|---|---|---|---|
| WhatsApp Single and Batch | Initial generation receives the recommendation, but the existing mutation reviewer receives only current customer sources and a previous basket. An empty basket plus `bghite 2` therefore loses the evidence identifying the product at review. The intake instruction also told the model to ask for a product whenever no selected lines existed. | `review_mutation`, `_continue_chat_tools.verify_mutation`, `INTAKE_INSTRUCTION` | Give the existing reviewer the same preceding chronological model context; distinguish recommendation from the customer's later contextual selection. Preserve current-source consent and catalog resolution. | New Single/Batch replay: initial model input contains the exact recommendation; review without history vetoes and produces no quote. After correction, exact football ID × 2 reaches the source-bound quote and returns 360.00 MAD. |
| Both channels, large catalogs | A lexical product keyword discards a valid no-tool answer and forces `search_store`, even when that answer correctly continues an identified selection. | `_continue_chat_tools` no-call branch | Remove the forced-search override and its unused parameters. Native model-selected search and bounded continuation remain. | Three failing no-force replays became passing; native searches still execute and continue. |
| Instagram intake | A fresh basket advertises only `prepare_checkout`, whose schema and instructions required complete delivery. Its existing adapter already supports reviewed selection intake before delivery is complete. | `prepare_checkout_tool`, `get_system_prompt`, `instagram_order_instruction` | Permit omitted delivery fields in this existing tool. Preserve adapter validation before any canonical Gateway prepare. | Actual declared schema initially rejected selection-only arguments. Intake now persists football × 2, asks missing delivery, and makes no checkout/order HTTP call. |
| Instagram image | Catalog URL ownership was checked, but current customer image intent was not. A model-emitted valid cover URL could reach the worker. There is no implicit search-result or worker image fallback. | `_chat_with_agent` final media selection | Restore the existing narrow media-intent helper and apply it before media-validation failure handling. Scope image requests/refusals to their clauses; suppressing an unsolicited URL preserves useful intake text. | API and actual main→worker replay sends one text reply without a media tuple. Explicit Darija, Arabic, French and English requests, refusals, corrections, mismatched URLs and delivery failures remain covered. |

The historical IDs `4009dc5f-6150-4e7a-9397-a8f94a8230f9`, `c3cfad0b-d9b5-49bd-bacf-13883a8d3dc1` and `4bda03c7-0e1c-4b50-baa1-7a80e654d670` were absent from available local logs/artifacts. The supplied incident facts establish the messages and invocation counts, but not the exact model payloads, native proposals or reviewer decisions. These are confirmed code defects and deterministic reproductions, not claims that an unavailable historical model output was reconstructed.

WhatsApp reads tenant/customer Redis history in chronological order, using the latest 20 messages. Single removes an already-recorded duplicate current tail; Batch removes exact current fragments before trimming. Instagram uses the Gateway-supplied owned history. Small-store catalog context includes exact identity/name/price/stock; large-store search resolves missing identities. Historical orders remain separately labeled context. Neither a retrieved first result nor an old order supplies a selection. The new reviewer receives preceding conversation as reference evidence, while genuine current Gateway customer sources remain the consent evidence. No new recommendation state was added.

## B. Focused recent-function cleanup

| Function / branch | Decision | Reason |
|---|---|---|
| `get_system_prompt`, `INTAKE_INSTRUCTION` | FIX | Explicitly allow unambiguous contextual quantity selection without turning it into approval. |
| `review_mutation` | FIX | Restore missing reference context in the existing review. Add no reviewer or invocation. |
| `_continue_chat_tools` | SIMPLIFY | Share construction of chronological review history; retain native dispatch, tool eligibility, continuation limits and rejection paths. Record a privacy-safe mutation-veto reason. |
| Forced-search override and `intent_detected` plumbing | REMOVE | Reproduced replacement of valid answers and redundant calls. Native-search tests still pass. |
| WhatsApp search-first `last_product` write | REMOVE | A retrieved candidate is not a presentation. Normal WhatsApp purchase uses explicit resolved selections; a failing unused cache write previously aborted useful search. New red/green tests prove this failure. |
| WhatsApp bare-cache fallback inside `prepare_checkout_to_gateway` | REMOVE | The sole normal dispatcher rejects WhatsApp before this Instagram adapter; WhatsApp selection uses its own source-bound basket path. Unspecified-ID tests remain protected. |
| `prepare_checkout_tool`, `instagram_order_instruction` | FIX | Align the advertised intake contract with the already-supported adapter behavior. |
| Final media selection / `explicit_image_request` | FIX | Require current media intent as well as catalog ownership. No automatic media attachment or extra model review. |
| `presented_product_context`, `remember_presented_product` | KEEP | Existing Instagram hint remains seller/integration/conversation/time/hash-bound and recorded only after SENT. It is never consent. |
| `review_cart_completeness`, `review_informational_reply` | KEEP | Gateway identity/stock checks cannot detect an omitted selected line or certify arbitrary model prose. Existing vetoes remain bounded and cannot authorize orders. |
| `inspect_model_response`, reply validation, canonical checkout/quote validation | KEEP | Malformed/truncated output and unverified commercial claims must fail closed. |
| Pending Basket, recovery edits, worker image delivery and Gateway authorization | KEEP | Preserve CAS ownership, replay/source fencing, unaffected lines, UNKNOWN safety, delivery reservations, approval chronology and idempotency. |

## C. Actual local behavior

- **WhatsApp Single/Batch:** owned 20-message history includes `wax ttbi3o korate → Ballon Football Taille 5 at 180 MAD`; current `bghite 2` proposes `update_basket SELECT_ITEMS`; canonical catalog resolution and the existing review preserve exact ID/quantity; Gateway quote returns **360.00 MAD**, never the historical 235 MAD basket. No approval or submission occurs from selection.
- **Instagram:** the same recommendation and current quantity enter `prepare_checkout` as selection intake; exact football × 2 persists under source/CAS ownership. Missing recipient/phone/city/address are requested without Gateway preparation. A later eligible delivery turn prepares the retained selection, returns the exact canonical **360 MAD** summary and waits for explicit approval. READY remains required for submission.
- Ambiguous products, topic changes, missing/invalid/foreign IDs, duplicate sources, stale claims, incomplete carts and unaffected basket lines remain covered by new and adjacent tests. The tests inject semantic model outputs; they prove orchestration and evidence transmission, not live Darija classification quality.

## D. Model-call efficiency

| Path | Before | After |
|---|---:|---:|
| Supplied WhatsApp incident | 2, purposes unavailable | Contextual selection replay: 2 — generation + existing mutation review |
| Supplied Instagram incident | 3, search observed | Direct intake replay: 2 — generation + existing cart review |
| Large-catalog valid grounded text reply, WhatsApp Single/Batch | 3 in forced-search reproduction | 1 |
| Large-catalog valid grounded text reply, Instagram | 3 in forced-search reproduction | 2, including existing informational review |
| Native search → text, WhatsApp / Instagram | 2 / 3 | 2 / 3 |
| Media-intent correction | 3 in native-search replay | 3; no added model calls |

No live latency or provider-cost improvement is claimed.

## E. Verification

| Verification | Result |
|---|---|
| Final affected Python suites, including 74 new regression cases | **1,126 passed, 0 failed/errors, 84 skipped** |
| Additional updated native-search category cases | **2 passed** |
| Full Python discovery, run once before final media refinements | **2,136 passed, 67 failed, 89 skipped, 25 setup errors** |
| Task-start comparison of all 92 unsuccessful full-run cases | **65 identical inherited failures, 25 identical inherited setup errors**; the other 2 were obsolete forced-search assertions, updated and passing |
| Real disposable Redis | Full run started 40 instances; final affected run started 3. CAS, concurrency, replay, owner isolation and recovery cases passed. |
| Java contracts, 9 suites | **424 passed, 0 failed/errors/skipped**, offline Maven and disposable PostgreSQL |
| Final media tests, included in affected run | **116 passed**: 36 new intent cases + 80 existing delivery cases |
| Final diff/inventory | Whitespace check clean; HEAD unchanged; no unrelated inventoried file changed |

Java suite counts: CheckoutContext 264; WhatsAppPurchase 65; WhatsAppSourceHistory 8; InstagramProductImageDelivery 5; WhatsAppAiDispatch 40; AiReplyMetadata 18; MonetaryWireContract 8; OrderBusinessErrorContract 4; InstagramMessageMedia 12.

The 84 affected-suite skips require an unavailable original characterization snapshot. Full discovery also skips 5 Python catalog tests requiring a separate disposable PostgreSQL harness. The guarded runner excludes the normal database-seeding conftest: its 25 `client` fixture errors affect `test_ai` (6), `test_catalog_ingestion` (8) and `test_dashboard` (11). These are not passes.

The 65 inherited failures are in `test_ai_order_epoch` (6), `test_conversation_intent` (9), `test_order_reply_history` (24), `test_dlq_and_quota` (5), `test_order_amendment` (3), `test_instagram_ai` (4), `test_langfuse_tracing` (5), `test_product_grounding_resolution` (3), `test_url_validator` (5) and `test_conversation_debounce_redis` (1). Baseline comparison confirmed identical normalized failure signatures. They include obsolete direct-order fixtures, missing test instrumentation/imports, blocked DNS and an incompatible Redis fixture; their production responsibilities were not broadened into this repair. Every remaining unsuccessful case is named in the evidence JSON.

Evidence: [results and inventory](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/contextual-repair-evidence-2026-10-29/results.json), [remaining baseline case names](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/contextual-repair-evidence-2026-10-29/remaining-baseline-failures.json), [final affected log](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/contextual-repair-evidence-2026-10-29/python-final.log), [full-run log](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/contextual-repair-evidence-2026-10-29/python-full.log), [Java counts](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/contextual-repair-evidence-2026-10-29/java-summary.json), [task-only patch](/Users/ayoubkaddioui/IdeaProjects/SmartTijara/docs/contextual-repair-evidence-2026-10-29/task-only.patch). Original source snapshot: `/private/tmp/smarttijara-continuity-start`; baseline logs/XML: `/private/tmp/smarttijara-continuity-baseline-failures.*`.

## F. Changed files

Source: `ai-service/app/main.py` (prompt/tool contracts, shared context, forced-search/cache cleanup, media eligibility); `whatsapp_purchase.py` (contextual intake and reviewer history); `channel_capabilities.py` (Instagram intake instructions); `instagram_reply.py` (existing media-intent contract restored and scoped).

New tests: `test_contextual_product_continuity.py`, `test_contextual_instagram_intake.py`, `test_instagram_media_intent.py`, `test_no_forced_search.py`. Existing tests changed only to exercise native searches/real budget exhaustion or explicitly requested-image failure behavior: `test_bounded_tool_continuation.py`, `test_chat_orchestration_characterization.py`, `test_catalog_retrieval.py`, `test_instagram_source_policy.py`, `test_instagram_media_checkout_delivery.py`. Added this report and its focused evidence directory. All pre-existing dirty edits remain in place.

## G. Remaining status

- **FIXED AND TESTED:** demonstrated contextual-review evidence loss, contradictory Instagram intake contract, unsolicited-media acceptance, forced-search replacement and unused retrieval-cache failure.
- **INVESTIGATED BUT UNRESOLVED:** exact historical model decisions and reviewer outcomes; raw incident traces are unavailable. Inherited full-suite failures remain listed above.
- **BLOCKED:** original-reference differential tests and the separate Python PostgreSQL catalog harness were unavailable; skips/fixture errors are explicit. Gateway PostgreSQL contracts were independently exercised.
- **PROVIDER E2E NOT VERIFIED:** no live WhatsApp, Instagram or Gemini session was run. Mocked/local success is not provider-delivery success.
