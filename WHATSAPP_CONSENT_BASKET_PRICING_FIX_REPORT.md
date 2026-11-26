# WhatsApp consent, active basket and trusted pricing — engineering report

Date: 2026-10-23. Workspace: `/Users/ayoubkaddioui/IdeaProjects/SmartTijara`.
HEAD remains detached at `ef3633bc98171798a486accf9f05305a59730ce1`.

Worktree accounting: the supplied pre-task baseline was 48 modified tracked files / 38 untracked entries. The saved continuation snapshot contains 48 / 39 because the first new pricing helper had already been created in parallel. Final inspection is 60 / 52, including this report. The global tracked diff is +3,879/-591 and includes substantial earlier uncommitted work; it is not this task's isolated patch size. Existing work was not restored, replaced or attributed wholesale to this task.

## A. Verified root causes

1. WhatsApp's original `confirmation` object was a model proposal. Its structural validator did not establish customer-message provenance, a presented commercial quote, or single-use purchase authorization. Source-message-based idempotency did not identify a logical purchase across different confirmations.
2. Amendment detection matched `بدل` inside the negated `ما بغيت نبدل والو`. Keeping the current basket could therefore enter historical-order clarification.
3. Existing Pending Basket persistence primarily followed attempted checkout/submission. Initial selection, rejected recommendations and pre-checkout edits lacked a complete structured lifecycle. `last_product` was a search hint, not customer selection evidence.
4. Backend order arithmetic was already authoritative, but ordinary WhatsApp model prose could display a different basket total before submission.

The earlier forensic findings were checked against current source, not copied line numbers. No production database or customer order was changed during this implementation. CMD-000098 remains **not proven unauthorized**: the earlier explicit customer message `Okay je confirme cette commande.` can legitimately precede missing delivery details. The defect was absent independent binding, not the existence of that workflow. CMD-000097's pan plus two ropes correctly totals 410 MAD; the separate oil/honey/two-rope example totals 500 MAD.

## B. Authorization design

The authoritative WhatsApp record reuses the existing `conversations.checkout_context` JSONB column, exclusively for WhatsApp-owned conversations. No migration or new service is introduced. Instagram's existing JSONB/state-machine path remains separate by channel.

- Genuine inbound CUSTOMER receipts are recorded at the existing webhook/history boundary, not the AI history-log endpoint. They contain a bounded real source ID/text, sequence, provider occurrence time and server receipt time.
- Server receipt time is captured before asynchronous processing through the existing request attribute/filter, then carried as metadata to history and the ledger. Client payload timestamps cannot replace it. Legacy internal overloads retain a conservative timestamp captured before acquiring the conversation lock.
- Ownership is seller + conversation + WhatsApp channel + current participant-phone hash + AI epoch. PostgreSQL conversation locks serialize source recording, presentation, approval and final order commit.
- The server creates a purchase UUID. Initial client-selected UUIDs are rejected. A SHA-256 fingerprint covers canonical sorted product IDs, quantities, catalog/effective unit prices, currency, discount, total and additional charges. Product IDs represent the existing catalog identities; there is no separate variant contract to invent. Current additional charges are explicitly zero MAD.
- Technical Redis revision is not commercial approval version. The Pending Basket has a separate purchase identity/commercial revision and never stores approval authority.
- Additive internal POST endpoints are `/api/internal/conversations/whatsapp/purchase/context`, `/quote` and `/review`. Context provides genuine source evidence. Application-driven semantic review receives those sources and the current quote, not a model-selected approval source ID. Ordered decisions are applied without skipping ledger entries.
- Approval requires a provider-accepted exact canonical summary and a genuine eligible customer source whose **provider occurrence and server receipt are both strictly after presentation**. A current-head/source-sequence fence prevents stale workers, delayed messages and unreviewed later messages from authorizing a commit.
- `OrderService` independently requires the purchase ID/fingerprint and current source/epoch, revalidates authoritative pricing and consumes approval in the same transaction as order, stock and notification reservation. A missing verifier fails closed.
- A consumed purchase uses the stable idempotency key `wapp:<purchaseUUID>`. Receipt-only retries of an already committed purchase may still return that owned receipt after takeover/resolve; they cannot create an order or deduct stock again. This exception still checks participant, ledger epoch, actual owned source, purchase fingerprint and committed order ownership.

The semantic recognition remains probabilistic. Gemini may propose APPROVE, but neither its original `explicit_approval=true` nor a fabricated source identifier constitutes authorization.

## C. Workflow compatibility

Supported workflow:

```text
Explicit selection -> structured pending basket -> verified quote actually sent
-> genuine source-bound approval -> collect initially missing delivery fields
-> unchanged quote/prices -> one transactional order
```

`CONTINUE` never grants approval, but preserves a valid existing approval. Initial missing recipient name, phone, city and address may be completed without a second confirmation when the commercial basket remains unchanged. Complete approved baskets can finish directly, without asking Gemini to authorize them again. Questions asking for missing delivery details do not revoke APPROVED.

**Delivery policy:** changing any already-specified recipient name, phone, city or address invalidates approval conservatively, even though the current pricing contract has no delivery charge. Missing-field completion is different from replacement of an existing value. Product, quantity, effective price, catalog-price/discount or charge changes also require a newly presented quote and fresh approval.

Ambiguous POST acknowledgements preserve UNKNOWN. A later owned CONSUMED Gateway receipt settles the local basket without reposting the order. Failed Redis completion cannot recreate approval.

## D. Negation fix

The shared intent helper uses a small change-predicate mechanism with clause-local negation and contrast boundaries. It distinguishes `unchanged`, `current_basket` and affirmative `amendment`; none of those lexical labels grants purchase consent.

- `ما بغيت نبدل والو`, `ما تبدلش الزيت`, `La, matbdel walo`, `Je ne veux rien modifier`, and `Keep everything the same` do not amend anything.
- `ما تبدلش الزيت ولكن زيد العسل` retains the affirmative honey change without turning the negated oil clause into a change.
- `Bghit nbdel quantité` and `نقص الزيت لوحدة` remain changes.
- `نفس المنتجات والكميات فالملخص الأخير` resolves the current basket, not unrelated historical orders.
- `كنأكد نفس الطلبية بلا تغيير` is not an amendment; actual approval still goes through source-bound semantic review.
- Bare Arabic `غير` is not treated indiscriminately as a change verb: `بغيت غير الزيت` must not mean “modify oil”.

Forged `amend_order` calls on no-change/current-basket statements are blocked without enumerating old orders. Genuine ambiguity remains a clarification/semantic-review case rather than an expanding purchase-phrase dictionary.

## E. Basket lifecycle

The existing Redis key family, ownership, TTL and CAS implementation are retained. Strict schema-1 records upgrade to schema 2 on a valid claim; malformed state is not adopted.

- `update_basket` now supports explicit initial SELECT_ITEMS, rejection, delivery completion and SHOW in addition to existing precise edits/cancellation.
- Application-controlled catalog resolution and a source-specific mutation review precede selection/mutation. Complete selected lines are persisted before checkout, including when quote validation subsequently fails.
- Search/browsing/recommendations remain read-only. `last_product` does not fill a new selected line on the new WhatsApp route.
- Rejected recommendation IDs remain separate from selected lines; only a new explicit selection can reintroduce them.
- Quantity changes preserve unaffected structured lines. Last-fragment quantity correction, shortages, CAS ordering, isolation and UNKNOWN behavior remain protected.
- The current owned Gateway quote can rehydrate an empty local cache; old orders and truncated conversational history cannot do so.
- Completion/cancellation releases the next source into a fresh independent basket identity. Expired authoritative purchases require a fresh basket/quote, not recycled approval.

Model prose alone cannot mutate the structured basket. If identity, state, catalog or source evidence cannot be established, the application asks for clarification rather than manufacturing a cart from history.

## F. Pricing and display

Java reuses `OrderItemPreparationService`; order price calculation is not replaced. Python independently checks quote identity, quantities, MAD currency, allowed discount, every line, subtotal, discount and total using Decimal arithmetic. Unverified model totals are never submitted as authoritative prices.

Canonical unapproved summaries are returned **exactly as the Gateway generated them** so that provider acceptance can bind presentation to the correct quote. An active-basket final prose answer is replaced deterministically, including spelled-out French/Arabic amounts that evade numeric regexes. Catalog-search answers use deterministic non-binding catalog facts instead of selecting recommendations. An already-approved basket is displayed without another approval question and with only the missing delivery fields requested.

Verified examples: oil 2×95 + honey 1×140 + rope 2×85 = **500.00 MAD**; pan 1×240 + rope 2×85 = **410.00 MAD**; oil 1×95 + honey 1×140 = **235.00 MAD**. Decimal discount tests retain the existing maximum-15% policy. Effective commercial changes invalidate the old approval; the backend remains final authority.

## G. Files modified for this task

These lists describe this task's work, not all pre-existing dirty files. Existing unrelated frontend, Instagram media and other changes are preserved.

### Production Python

- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/main.py`: shared Single/Batch source review, early selection/editing, canonical quotes, secure submission, receipt recovery and deterministic display.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/whatsapp_purchase.py`: source/quote contracts and bounded source-specific semantic proposals, separate from order authority.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/conversation_intent.py`: local negation/current-basket intent protection.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/pending_basket.py`: schema-2 commercial identity, initial selection, rejected IDs and quote binding using existing CAS/TTL.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/basket_recovery.py`: selected-state context and rejection-aware candidate continuity.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/trusted_basket.py`: exact quote arithmetic and deterministic bounded rendering.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/checkout_context.py`: fixed purchase-domain error classifications; no Instagram authorization change.

### Production Java

- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/order/WhatsAppPurchaseService.java`: owned receipt ledger, canonical quote/fingerprint, presentation, approval, expiry and consumption.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/order/WhatsAppPurchaseController.java`: additive internal purchase APIs.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/order/OrderDTOs.java`: additive purchase ID/fingerprint fields with existing constructors retained.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/order/OrderService.java`: mandatory final verifier and atomic order/approval consumption; stable purchase idempotency.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/ConversationHistoryService.java`: genuine customer source capture, including trusted ingress time before lock waits.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java`: successful exact-summary presentation and current-source send fence under conversation lock.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/webhook/EvolutionWebhookController.java`: forwards trusted server ingress timestamp before async dispatch.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/webhook/RealtimeTimingFilter.java`: records receipt time even with optional diagnostic logging disabled.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/webhook/MessageProcessingService.java`: reads actual provider messageTimestamp and forwards source metadata; no provider transport change.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java`: forwards the existing source ID to the fenced WhatsApp dispatcher.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/exception/GlobalExceptionHandler.java`: fixed public business-error codes for rolled-back purchase rejections.

### Python tests and fixtures

- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_whatsapp_purchase.py`: real Python-gate Single/Batch lifecycle, Workflow B, fabricated evidence, prices, independent purchases, acknowledgements/cache loss, negation and shortages.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_negation_intent.py`: multilingual exact incident, local negation and mixed instructions.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_pending_basket_commercial.py`: initial selection, rejection, commercial version, migration and CAS lifecycle.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_trusted_basket.py`: named 500/410/235 baskets, Decimal discount and malformed-amount rejection.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_pending_basket.py`: strict schema field-set expectations updated for the additive state.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/whatsapp_test_support.py`: explicit synthetic owned Gateway ledger and real in-memory PendingBasketStore CAS for component tests.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_bounded_tool_continuation.py`: bounded authorized continuation with the new source contract.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_chat_orchestration_characterization.py`: source-bound component fixtures and compatible instrumentation signatures.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_checkout_context.py`: transport-only compatibility/signature expectations and explicit source-bound integration fixtures.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_instagram_order_capability.py`: additive facade signature expectation only; no weakened Instagram gate.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_order_gateway_characterization.py`: separate legacy transport wire tests from authorized application-gate scenarios.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_ai_provider_reliability.py`: retries tested with explicit owned authorization rather than model-only consent.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_shared_fallback.py`: bounded fallback contracts using explicit consent fixtures.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_invalid_response_recovery.py`: terminal typed receipts and invalid-response recovery with secure fixture state.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_stock_basket_recovery.py`: exact shortage continuity; commercial corrections now assert a fresh canonical quote and no premature order.

### Java tests

- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/order/WhatsAppPurchasePostgresTest.java`: 48 real PostgreSQL purchase, ownership, chronology, rollback and concurrency cases.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/conversation/WhatsAppSourceHistoryTest.java`: genuine source and pre-lock/queued ingress capture.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/webhook/WhatsAppSourceTimestampTest.java`: actual raw provider timestamp contracts.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/webhook/RealtimeTimingFilterTest.java`: trusted receipt time with diagnostics on/off and forged hints.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/conversation/WhatsAppAiDispatchServiceTest.java`: presentation and stale-source dispatch.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/order/OrderServiceTest.java`: fail-closed absent verifier; existing pricing unit tests explicitly isolate their verifier dependency.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/order/CheckoutContextPostgresTest.java`: WhatsApp historical fixtures now use actual quote/approval; existing receipt/takeover invariants retained.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/order/SellerOrderNotificationPostgresTest.java`: real approval fixtures preserve notification/stock assertions.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/webhook/EvolutionWebhookControllerTest.java`: trusted ingress metadata forwarding.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/webhook/InternalChatControllerTest.java`: additive source-fenced dispatcher invocation.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/webhook/MessageProcessingServiceTest.java`: ingress provenance before publication to the worker stream.

This report itself is the remaining new documentation file. No new migration is part of this task; previously uncommitted migrations V46–V49 were not authored here.

## H. Cross-channel and cross-service impact

| Surface | Change and evidence |
|---|---|
| WhatsApp Single / Batch | Same source-bound application path; deterministic model mocks cover both entries and Workflow B. |
| Instagram | Existing prepare/SENT/review/READY/submit authorization retained. Shared negation and basket changes have regression coverage, including UNCLEAR, phone reuse, media and sequential orders. |
| Redis | Existing CAS/key/TTL/ordering preserved. Schema 1 upgrades safely; outage, stale/replayed source and UNKNOWN tests pass. Approval is not Redis-authoritative. |
| PostgreSQL | Existing JSONB only. New purchase PG tests use disposable Testcontainers; no business database used. |
| OrderService | Final source/basket verifier, same stock arithmetic and transactional stock decrement. |
| Seller notifications | Existing transactional reservation/idempotency and formatting retained; notification integration tests pass. |
| Evolution / Meta / media / dashboard | No transport, Meta, Cloudinary or dashboard implementation change for this task; webhook/send additions are source metadata and business-boundary checks only. |

## I. Security and idempotency evidence

The tested authorization boundary rejects nonexistent/wrong customer sources, assistant/history-only proposals, stale epochs/heads, unpresented quotes, pre-presentation receipts with plausible future provider timestamps, skipped/truncated source sequences, wrong fingerprints/owners, altered delivery/commercial terms and consumed-identity reuse.

Different confirmation IDs share one purchase key. Real PostgreSQL tests check one order, one stock deduction and one notification reservation; stock failure rolls back order, notification and purchase consumption together. New source recording and final commit serialize on the same conversation row. Source-fenced sends prevent an older worker's summary from displacing a newer source's summary. Receipt recovery never retries an ambiguous order POST.

The low-level Python HTTP facade remains backward-compatible as a **transport adapter**, not an authorization API. The application path cannot submit without owned approval, and the Gateway rejects legacy proofless AI orders independently. Two isolated Java pricing unit tests deliberately mock the verifier dependency; the purchase-security tests use the real service and real PostgreSQL.

## J. Validation actually executed

### Python

Final isolated run: **1,286 passed, 84 skipped, 0 failed**, 35.50 seconds.
Log: `/private/tmp/smarttijara-wa-python-final-verified.log`.

It runs the 22 existing targeted orchestration/checkout/catalog/stock/fallback suites plus `test_whatsapp_purchase.py`, `test_negation_intent.py`, `test_pending_basket_commercial.py` and `test_trusted_basket.py` with:

```sh
docker run --rm --network none --read-only --tmpfs /tmp:exec ... smarttijara-fastapi:latest
python -B -c 'import smarttijara_orchestration_test_guard; import pytest; raise SystemExit(pytest.main([
  "--noconftest", "-p", "pytest_asyncio.plugin", "-p", "no:cacheprovider", "-q", "-rs",
  "--tb=short", "--show-capture=no", "--disable-warnings",
  "test_bounded_tool_continuation.py", "test_checkout_response_policy.py", "test_backup_tool_contract.py",
  "test_chat_orchestration_characterization.py", "test_checkout_context.py", "test_instagram_order_capability.py",
  "test_instagram_sequential_orders.py", "test_order_gateway_characterization.py",
  "test_product_grounding_resolution.py", "test_product_grounding_flow.py", "test_ai_provider_reliability.py",
  "test_instagram_media_checkout_delivery.py", "test_instagram_source_policy.py", "test_catalog_retrieval.py",
  "test_catalog_search.py", "test_shared_debounce.py", "test_shared_fallback.py",
  "test_model_response_validation.py", "test_invalid_response_recovery.py", "test_pending_basket.py",
  "test_basket_recovery.py", "test_stock_basket_recovery.py", "test_whatsapp_purchase.py",
  "test_negation_intent.py", "test_pending_basket_commercial.py", "test_trusted_basket.py"
]))'
```

The Docker invocation also mounts only the source, cached pytest wheels, socket guard and isolated Redis executable; synthetic PostgreSQL settings target an unusable port. `--noconftest` prevents the repository-wide database seeding fixture. The socket guard prevents production/network access while permitting Redis subprocesses created by the tests. The 84 skips are only missing immutable Phase-2 source snapshots, not failing live authorization cases.

An additional final host-only pure validation, after naming the pricing baskets explicitly, passed **233 tests**:

```sh
PYTHONDONTWRITEBYTECODE=1 PYTHONPATH=. /usr/bin/python3 -m pytest --noconftest -q \
  test_trusted_basket.py test_negation_intent.py test_pending_basket.py \
  test_pending_basket_commercial.py test_basket_recovery.py -p no:cacheprovider
```

### Java

Final run: **652 passed, 0 failures, 0 errors, 0 skipped**, Maven exit 0. Log: `/private/tmp/smarttijara-wa-java-broad-final.log`; XML per-class counts: `/private/tmp/smarttijara-wa-java-final-counts.txt`.

```sh
mvn -q -Dtest=CheckoutContextPostgresTest,OrderServiceTest,OrderItemPreparationServiceTest,SellerOrderNotificationPostgresTest,ConversationAiTurnServiceTest,ConversationAiTurnPostgresTest,AiReplyMetadataTest,InternalChatControllerTest,FlywayV49InvalidResponseMetadataMigrationTest,WhatsAppPurchasePostgresTest,WhatsAppSourceHistoryTest,WhatsAppSourceTimestampTest,WhatsAppAiDispatchServiceTest,EvolutionWebhookControllerTest,MessageProcessingServiceTest,RealtimeTimingFilterTest test
```

Counts respectively: 257 + 51 + 12 + 33 + 33 + 47 + 18 + 46 + 3 + 48 + 8 + 15 + 35 + 3 + 39 + 4 = 652. PostgreSQL integration tests use real disposable Testcontainers databases; messaging providers are mocked. A1–A10 are covered by the 48 purchase integration cases. Existing stock concurrency, transaction rollback and notification assertions remain intact.

Earlier runs exposed obsolete model-only fixtures and a presentation/Workflow-B regression. Those were investigated and corrected; their failures are not presented as final passing results. `git diff --check` passes. Tests do not establish real-provider staging behavior.

## K. Deployment considerations — not executed

1. No schema migration is required. Confirm that the environment already has the existing `checkout_context` column and unrelated previously required migrations.
2. Roll out Gateway and AI as a coordinated compatibility change. Gateway first is fail-closed: old proofless WhatsApp AI workers will temporarily be unable to create orders until the new AI path is deployed. Do not retain an authorization bypass to avoid that pause.
3. API/DTO/Java constructors are additive. The Gateway must never fall back to accepting old model-only consent. The new AI path also fails safely if the Gateway APIs are unavailable.
4. Old chat history is not migrated into an approval record. A legacy purchase without provable new source/quote evidence needs a fresh verified summary/approval. Valid new Workflow-B approvals do not require a second confirmation.
5. Validate actual Evolution single/list webhook timestamp shapes, queue delays, server clock synchronization, source-fenced sends, summary acceptance and seller notification behavior in staging before production rollout. Exercise both text and media conversations, takeover/reconnect, basket expiration and concurrent confirmations.
6. Schema-2 Redis baskets are forward-upgraded, not downgraded for older workers. Old strict readers may refuse them safely until worker rollout/TTL expiry. Keep order creation paused rather than rolling the Gateway back to model-only authorization to avoid this transition behavior.

No branch switch, reset, stash, commit, push, deployment, production restart or customer-data write was performed.

## L. Remaining risks and limits

- Natural-language intent remains an LLM interpretation; provenance/ownership/fingerprint/chronology/consumption checks are deterministic, semantic certainty is not.
- Provider acceptance is the presentation boundary, not proof that the recipient read the message. Real WhatsApp end-to-end delivery/read behavior was not exercised.
- Missing, delayed, same-second, inconsistent or overlong source evidence deliberately fails conservatively. Provider timestamps have second resolution; a very fast reply within the presentation second may need the quote displayed again rather than accepting uncertain chronology.
- Source text is bounded at 4,000 UTF-8 bytes and the ledger at 200 receipts; review is bounded at 50 sources. Overflow/gaps do not silently discard a refusal and authorize an order. Recovery may require clarification/fresh quote.
- UNKNOWN cannot be silently reactivated when no owned committed receipt can be established; manual resolution may be necessary rather than replaying a possibly committed side effect. Old terminal-purchase discussion is bounded separately and cannot prevent a new independent selection merely because history exceeds 50 messages.
- Pure-media approval without sufficient trusted textual interpretation is conservative; real audio/image approval UX needs explicit staging verification. Existing Instagram media functionality is covered separately.
- Active-basket free prose is deliberately replaced by structured commercial output; searched catalog results remain non-binding information and do not alter selections. Verify multilingual conversational polish in staging.
- A legacy send overload without source ID does not have the new send-head fence. It cannot bypass final order proof. The production worker already sends source IDs/epochs; do not mix unsupported legacy workers during rollout.
- The 84 historical snapshot comparison cases could not run because their immutable reference files are absent. No production load test, browser staging E2E or real-provider call is claimed.

## M. Final verdict

| Question | Verdict |
|---|---|
| Is WhatsApp consent independently verified? | Yes: real source, ownership, presented quote, matching commercial terms and single-use state; semantics remain probabilistic. |
| Can shipping complete an earlier approved unchanged purchase? | Yes; Single/Batch and real PostgreSQL cases pass without a second confirmation. |
| Does commercial change invalidate approval? | Yes; including current price/discount and changes to already-specified delivery fields. |
| Is the original no-change message correctly interpreted? | Yes; exact incident and multilingual/mixed-negation tests pass. |
| Is the current basket isolated from historical orders? | Yes in the structured path; no history-based automatic cart adoption. |
| Are recommendations excluded until explicit selection? | Yes; search is read-only, rejected IDs are separate, selection is source-reviewed. |
| Are structured customer totals independently validated? | Yes; Gateway pricing plus Decimal checks and deterministic rendering. |
| Do the relevant WhatsApp/Instagram regressions pass? | Yes: 1,286 Python passed / 84 historical skips; 652 Java passed / no skips. |
| Any known tested-path authorization bypass remaining? | None found in the implemented source-bound application/Gateway path. This is not a claim of semantic infallibility or a complete platform security audit. |
| Ready for staging E2E? | Yes, with coordinated rollout and the explicit staging checks above; not a declaration of production readiness. |
