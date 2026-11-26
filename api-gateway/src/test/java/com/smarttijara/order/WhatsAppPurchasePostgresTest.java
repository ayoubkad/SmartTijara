package com.smarttijara.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "smarttijara.orders.seller-notifications.automatic-dispatch=false",
        "spring.cache.type=none"
})
@Testcontainers
@ActiveProfiles("test")
class WhatsAppPurchasePostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = com.smarttijara.testsupport.PgVectorPostgresContainer.create();

    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired WhatsAppPurchaseService purchases;
    @Autowired OrderService orders;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockBean StringRedisTemplate redis;
    @MockBean EvolutionApiService transport;
    @MockBean Clock clock;
    private final AtomicReference<Instant> now = new AtomicReference<>();
    private UUID seller;
    private UUID conversation;
    private UUID product;
    private String source;
    private ValueOperations<String, String> values;

    @BeforeEach @SuppressWarnings("unchecked") void seed() {
        seller = UUID.randomUUID();
        conversation = UUID.randomUUID();
        product = UUID.randomUUID();
        now.set(Instant.parse("2026-10-23T10:00:00Z"));
        when(clock.instant()).thenAnswer(invocation -> now.get());
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenReturn("0");
        jdbc.update("""
                INSERT INTO sellers(id,name,email,password,personal_phone,whatsapp_status,whatsapp_instance_name,created_at,updated_at)
                VALUES (?,'Synthetic consent seller',?,'test-hash','212600000001','READY','synthetic-consent',NOW(),NOW())
                """, seller, seller + "@example.test");
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,customer_phone,status,priority_score,
                    last_activity,last_customer_message_at,created_at,updated_at)
                VALUES (?,?,'WHATSAPP','212612345678','AI_HANDLING',0,NOW(),NOW(),NOW(),NOW())
                """, conversation, seller);
        jdbc.update("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,created_at,updated_at)
                VALUES (?,?,'Synthetic oil','Synthetic consent catalog',95.00,'test',20,NOW(),NOW())
                """, product, seller);
        customer("Je sélectionne une huile");
    }

    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM orders WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM conversations WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM products WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM sellers WHERE id=?", seller);
    }

    @Test void modelOnlyOrderWithoutAnActualPurchaseProofCannotWriteBusinessData() {
        assertReason(() -> orders.createOrder(command(null)), "PURCHASE_PROOF_REQUIRED");
        assertNoOrder();
    }

    @Test void theClientCannotChooseAnInitialPurchaseIdentity() {
        assertReason(() -> quote(UUID.randomUUID(), 1, null, null, null, null, null),
                "PURCHASE_NEW_ID_SERVER_GENERATED");
        assertNoOrder();
    }

    @Test void quoteWithoutCustomerApprovalCannotCreateAnOrder() {
        var quote = quote(1);
        assertReason(() -> orders.createOrder(command(quote)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertThat(quote.status()).isEqualTo("QUOTED");
        assertNoOrder();
    }

    @Test void deliveryOnlyContinuationWithoutAnEarlierApprovalCannotCreateAnOrder() {
        var quote = quote(1);
        summarySent(quote);
        customer("Synthetic buyer, Rabat, Synthetic address, 0612345678");
        var continued = review(quote, "CONTINUE");
        assertThat(continued.status()).isEqualTo("QUOTED");
        assertThat(continued.approvalSourceMessageId()).isNull();
        assertReason(() -> orders.createOrder(command(continued)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void aSourceThatPredatesThePresentedSummaryCannotApproveIt() {
        var quote = quote(1);
        summarySent(quote);
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_SOURCE_GAP");
        assertNoOrder();
    }

    @Test void fabricatedAssistantSourceIsNotAnApprovalProof() {
        var quote = quote(1);
        summarySent(quote);
        String customerSource = source;
        source = "assistant-confirmation-" + UUID.randomUUID();
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_STALE_SOURCE");
        assertReason(() -> orders.createOrder(command(quote)), "PURCHASE_STALE_SOURCE");
        source = customerSource;
        assertThat(purchases.context(context()).status()).isEqualTo("QUOTED");
        assertNoOrder();
    }

    @Test void approvalRequiresTheExactSuccessfulSummaryText() {
        var quote = quote(1);
        purchases.summarySent(seller, conversation, "Model invented total: 1 MAD");
        customer("Je confirme ce panier");
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_APPROVAL_NOT_ELIGIBLE");
        assertNoOrder();
    }

    @Test void aLaterAcceptedDivergentReplyRevokesTheEarlierQuotePresentation() {
        var quote = quote(1);
        summarySent(quote);
        now.updateAndGet(current -> current.plusSeconds(1));
        purchases.summarySent(seller, conversation, "Total inventé : 1 MAD. Confirmez-vous ?");
        customer("Je confirme ce panier");
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_APPROVAL_NOT_ELIGIBLE");
        assertNoOrder();
    }

    @Test void aProviderTimestampAtTheSameSecondAsPresentationCannotApprove() {
        var quote = quote(1);
        summarySent(quote);
        source = "synthetic-same-second-" + UUID.randomUUID();
        purchases.recordCustomerSource(seller, conversation, 0, source, "Je confirme", now.get());
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_APPROVAL_NOT_ELIGIBLE");
        assertNoOrder();
    }

    @Test void aSourceReceivedBeforePresentationCannotApproveUsingAFutureProviderTimestamp() {
        var quote = quote(1);
        Instant receivedBeforePresentation = now.get();
        summarySent(quote);
        source = "synthetic-received-before-summary-" + UUID.randomUUID();
        purchases.recordCustomerSource(seller, conversation, 0, source, "Je confirme", now.get().plusSeconds(2),
                receivedBeforePresentation);
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_APPROVAL_NOT_ELIGIBLE");
        assertNoOrder();
    }

    @Test void missingProviderTimestampCannotBecomeApprovalEvidence() {
        var quote = quote(1);
        summarySent(quote);
        source = "synthetic-no-provider-time-" + UUID.randomUUID();
        purchases.recordCustomerSource(seller, conversation, 0, source, "Je confirme", null);
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_APPROVAL_NOT_ELIGIBLE");
        assertNoOrder();
    }

    @Test void aTruncatedSourceCannotBeApprovedAsIfItsMissingSuffixWereKnown() {
        var quote = quote(1);
        summarySent(quote);
        customer("Je confirme " + "texte ".repeat(700) + "mais annule finalement");
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_APPROVAL_NOT_ELIGIBLE");
        assertNoOrder();
    }

    @Test void approvalThenMissingDeliveryCompletionCreatesExactlyOnePurchase() {
        var approved = approved(1);
        String approvalSource = source;
        purchases.summarySent(seller, conversation, "Indiquez le nom, le téléphone et l'adresse de livraison.");
        assertThat(purchases.context(context()).status()).isEqualTo("APPROVED");
        customer("Synthetic buyer, Rabat, Synthetic address, 0612345678");
        assertThat(review(approved, "CONTINUE").approvalSourceMessageId()).isEqualTo(approvalSource);
        var completed = quote(approved.purchaseId(), 1, null, "Synthetic buyer", "0612345678", "Rabat", "Synthetic address");
        assertThat(completed.status()).isEqualTo("APPROVED");
        assertThat(completed.approvalSourceMessageId()).isEqualTo(approvalSource);
        var first = orders.createOrder(command(completed));
        var duplicate = orders.createOrder(command(completed));
        assertThat(first.totalAmount()).isEqualByComparingTo("95.00");
        assertThat(duplicate.id()).isEqualTo(first.id());
        assertThat(duplicate.duplicate()).isTrue();
        assertThat(jdbc.queryForObject("SELECT idempotency_key FROM orders WHERE id=?", String.class, first.id()))
                .isEqualTo("wapp:" + approved.purchaseId());
        assertOneOrder(19);
        assertThat(purchases.context(context()).status()).isEqualTo("CONSUMED");
    }

    @Test void footballApprovalBeforeDeliveryKeepsExact360QuoteAndRepeatedAheCreatesOneOrder() {
        jdbc.update("UPDATE products SET name=?,price=? WHERE id=?", "Ballon Football Taille 5", new BigDecimal("180"), product);
        customer("bghite 2");
        var quote = quote(2);
        assertThat(quote.total()).isEqualTo("360.00");
        assertThat(quote.summary()).contains("Ballon Football Taille 5");
        assertReason(() -> orders.createOrder(command(quote)), "PURCHASE_CONFIRMATION_REQUIRED");
        summarySent(quote); customer("ahe");
        var approved = review(quote, "APPROVE");
        String approvalSource = source;
        customer("Synthetic buyer, Rabat, Synthetic address, 0612345678");
        review(approved, "CONTINUE");
        var complete = quote(approved.purchaseId(), 2, null, "Synthetic buyer", "0612345678", "Rabat", "Synthetic address");
        assertThat(complete.status()).isEqualTo("APPROVED");
        assertThat(complete.approvalSourceMessageId()).isEqualTo(approvalSource);
        assertThat(complete.fingerprint()).isEqualTo(quote.fingerprint());
        var first = orders.createOrder(command(complete));
        customer("ahe");
        assertThat(orders.createOrder(command(complete)).id()).isEqualTo(first.id());
        assertThat(first.totalAmount()).isEqualByComparingTo("360");
        assertOneOrder(18);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"0612345678", "+212 6 12 34 56 78", "00212612345678"})
    void completingDeliveryDoesNotRevokeApprovalWhenPythonNormalizesTheSamePhone(String originalPhone) {
        var initial = quote(null, 2, null, null, originalPhone, null, null);
        var approved = approve(initial);
        String approvalSource = source;
        customer("Synthetic buyer, Rabat, Synthetic address");
        review(approved, "CONTINUE");
        // _invoke_wa_order_proposal normalizes the retained phone before re-quoting.
        var completed = quote(approved.purchaseId(), 2, null, "Synthetic buyer", "212612345678", "Rabat", "Synthetic address");
        assertThat(completed.status()).isEqualTo("APPROVED");
        assertThat(completed.approvalSourceMessageId()).isEqualTo(approvalSource);
        assertThat(completed.fingerprint()).isEqualTo(initial.fingerprint());
        orders.createOrder(command(completed));
        assertOneOrder(18);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"0612345679", "+212612345679", "x0612345678"})
    void aDifferentOrInvalidPhoneStillRevokesApprovalEvenIfModelProposesContinue(String changedPhone) {
        var approved = approve(quote(null, 1, null, null, "0612345678", null, null));
        customer("Synthetic delivery update");
        review(approved, "CONTINUE");
        var changed = quote(approved.purchaseId(), 1, null, "Synthetic buyer", changedPhone, "Rabat", "Synthetic address");
        assertThat(changed.status()).isEqualTo("QUOTED");
        assertThat(changed.approvalSourceMessageId()).isNull();
        assertReason(() -> orders.createOrder(command(changed)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void aLaterDistinctConfirmationReturnsTheSameConsumedPurchaseReceipt() {
        var approved = approved(1);
        var first = orders.createOrder(command(approved));
        customer("Oui je confirme encore le même achat");
        var second = orders.createOrder(command(approved));
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.duplicate()).isTrue();
        assertOneOrder(19);
    }

    @Test void concurrentDifferentRequestKeysForOneApprovedPurchaseCommitOnce() throws Exception {
        var approved = approved(2);
        var firstCommand = command(approved);
        var secondCommand = command(approved);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); return orders.createOrder(firstCommand); });
            var second = executor.submit(() -> { start.await(); return orders.createOrder(secondCommand); });
            start.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS).id()).isEqualTo(second.get(15, TimeUnit.SECONDS).id());
        }
        assertOneOrder(18);
    }

    @Test void anEarlierConcurrentSourceIsRejectedOrReturnsTheCurrentPurchaseReceipt() throws Exception {
        var approved = approved(1);
        var earlier = command(approved);
        customer("Oui, je confirme encore ce panier");
        approved = review(approved, "APPROVE");
        var current = command(approved);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var stale = executor.submit(() -> {
                start.await();
                try {
                    return orders.createOrder(earlier);
                } catch (ResponseStatusException failure) {
                    assertThat(failure.getReason()).isEqualTo("PURCHASE_STALE_SOURCE");
                    return null;
                }
            });
            var accepted = executor.submit(() -> { start.await(); return orders.createOrder(current); });
            start.countDown();
            var earlierResult = stale.get(15, TimeUnit.SECONDS);
            var acceptedResult = accepted.get(15, TimeUnit.SECONDS);
            assertThat(acceptedResult.totalAmount()).isEqualByComparingTo("95.00");
            if (earlierResult != null) {
                assertThat(earlierResult.duplicate()).isTrue();
                assertThat(earlierResult.id()).isEqualTo(acceptedResult.id());
            }
        }
        assertOneOrder(19);
    }

    @Test void anInboundCancellationHoldingTheConversationLockWinsAgainstAnOlderSubmit() throws Exception {
        var approved = approved(1);
        var staleCommand = command(approved);
        CountDownLatch inboundWritten = new CountDownLatch(1);
        CountDownLatch releaseInbound = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var inbound = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
                customer("Annule avant de créer la commande");
                inboundWritten.countDown();
                try {
                    if (!releaseInbound.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Synthetic lock release timeout");
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            }));
            assertThat(inboundWritten.await(10, TimeUnit.SECONDS)).isTrue();
            var submit = executor.submit(() -> {
                assertReason(() -> orders.createOrder(staleCommand), "PURCHASE_STALE_SOURCE");
                return true;
            });
            releaseInbound.countDown();
            inbound.get(15, TimeUnit.SECONDS);
            assertThat(submit.get(15, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseInbound.countDown();
        }
        assertNoOrder();
    }

    @Test void changedQuantityInvalidatesApprovalAndRequiresANewSummary() {
        var approved = approved(2);
        customer("Réduis l'huile à une unité");
        assertReason(() -> quote(approved.purchaseId(), 1, null, null, null, null, null), "PURCHASE_SOURCE_GAP");
        review(approved, "INVALIDATE");
        var changed = quote(approved.purchaseId(), 1, null, null, null, null, null);
        assertThat(changed.purchaseId()).isEqualTo(approved.purchaseId());
        assertThat(changed.fingerprint()).isNotEqualTo(approved.fingerprint());
        assertThat(changed.status()).isEqualTo("QUOTED");
        assertThat(changed.approvalSourceMessageId()).isNull();
        assertReason(() -> orders.createOrder(command(changed)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_PROOF_REQUIRED");
        customer("Je confirme");
        assertReason(() -> review(changed, "APPROVE"), "PURCHASE_APPROVAL_NOT_ELIGIBLE");
        assertNoOrder();
    }

    @Test void changedCatalogPriceRejectsSubmissionEvenIfTheOldUnitPriceWasSupplied() {
        var approved = approved(1);
        jdbc.update("UPDATE products SET price=100.00 WHERE id=?", product);
        assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_PRICE_OR_BASKET_CHANGED");
        assertNoOrder();
    }

    @Test void changedDiscountChangesTheCommercialFingerprintAndInvalidatesApproval() {
        var approved = approved(1);
        customer("Applique le prix négocié de 90 MAD");
        review(approved, "INVALIDATE");
        var changed = quote(approved.purchaseId(), 1, new BigDecimal("90.00"), null, null, null, null);
        assertThat(changed.fingerprint()).isNotEqualTo(approved.fingerprint());
        assertThat(changed.total()).isEqualTo("90.00");
        assertThat(changed.discount()).isEqualTo("5.00");
        assertThat(changed.status()).isEqualTo("QUOTED");
        assertReason(() -> orders.createOrder(command(changed)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void anApprovedNegotiatedPricePersistsItsExactDiscountAndTotals() {
        var approved = approve(quote(null, 2, new BigDecimal("90.00"), null, null, null, null));
        var order = orders.createOrder(command(approved));
        assertThat(order.subtotalAmount()).isEqualByComparingTo("190.00");
        assertThat(order.discountAmount()).isEqualByComparingTo("10.00");
        assertThat(order.totalAmount()).isEqualByComparingTo("180.00");
        assertThat(jdbc.queryForObject("SELECT total_amount FROM orders WHERE id=?", BigDecimal.class, order.id()))
                .isEqualByComparingTo("180.00");
        assertOneOrder(18);
    }

    @Test void changingAnExistingAddressInvalidatesThePriorApproval() {
        var quote = quote(null, 1, null, "Synthetic buyer", "0612345678", "Rabat", "First address");
        var approved = approve(quote);
        customer("Change mon adresse vers Second address");
        review(approved, "INVALIDATE");
        var changed = quote(approved.purchaseId(), 1, null, null, null, null, "Second address");
        assertThat(changed.status()).isEqualTo("QUOTED");
        assertThat(changed.approvalSourceMessageId()).isNull();
        assertReason(() -> orders.createOrder(command(changed, "Second address")), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void bypassingTheDeliveryQuoteCannotChangeAnAlreadyApprovedAddress() {
        var approved = approve(quote(null, 1, null, "Synthetic buyer", "0612345678", "Rabat", "First address"));
        assertReason(() -> orders.createOrder(command(approved, "Second address")), "PURCHASE_DELIVERY_CHANGED");
        assertNoOrder();
    }

    @Test void cancellationInvalidatesApprovalWithoutBusinessWrites() {
        var approved = approved(1);
        customer("Annule cet achat");
        var cancelled = review(approved, "CANCEL");
        assertThat(cancelled.status()).isEqualTo("CANCELLED");
        assertThat(cancelled.approvalSourceMessageId()).isNull();
        assertReason(() -> orders.createOrder(command(cancelled)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void anUnreviewedLaterCustomerMessageBlocksThePriorApproval() {
        var approved = approved(1);
        customer("Non, modifie la quantité");
        assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void pendingSourcesMustBeReviewedChronologicallyWithoutSkippingACancellation() {
        var approved = approved(1);
        customer("Annule");
        customer("Livraison à Rabat");
        assertReason(() -> review(approved, "CONTINUE"), "PURCHASE_SOURCE_GAP");
        assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void aGapEvictedFromTheBoundedSourceLedgerCannotBeSilentlySkipped() {
        var approved = approved(1);
        for (int index = 0; index < 201; index++) customer("Message client numéro " + index);
        assertReason(() -> review(approved, "CONTINUE"), "PURCHASE_SOURCE_GAP");
        assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void aCompletedPurchaseCannotAuthorizeANewBasket() {
        var approved = approved(1);
        orders.createOrder(command(approved));
        customer("Je veux un nouvel achat de deux huiles");
        var next = quote(2);
        assertThat(next.purchaseId()).isNotEqualTo(approved.purchaseId());
        assertThat(next.status()).isEqualTo("QUOTED");
        assertThat(next.approvalSourceMessageId()).isNull();
        assertReason(() -> orders.createOrder(command(next)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_PROOF_REQUIRED");
        assertOneOrder(19);
    }

    @Test void aDuplicatedWebhookDoesNotMoveTheSourceSequenceOrBecomeNewApproval() {
        var quote = quote(1);
        summarySent(quote);
        String originalSource = source;
        customer("Je confirme");
        var approved = review(quote, "APPROVE");
        long sequence = purchases.context(context()).source().sequence();
        purchases.recordCustomerSource(seller, conversation, 0, source, "Fabricated different contents", now.get().plusSeconds(1));
        assertThat(purchases.context(context()).source().sequence()).isEqualTo(sequence);
        purchases.recordCustomerSource(seller, conversation, 0, originalSource, "Je confirme", now.get().plusSeconds(2));
        assertThat(purchases.context(context()).source().messageId()).isEqualTo(source);
        assertThat(purchases.context(context()).approvalSourceMessageId()).isEqualTo(approved.approvalSourceMessageId());
        assertNoOrder();
    }

    @ParameterizedTest @ValueSource(longs = {-1801, -1, 6})
    void staleOutOfOrderAndFutureWebhookCannotApprove(long offsetSeconds) {
        var quote = quote(1);
        summarySent(quote);
        source = "synthetic-ineligible-" + UUID.randomUUID();
        purchases.recordCustomerSource(seller, conversation, 0, source, "Je confirme", now.get().plusSeconds(offsetSeconds));
        assertReason(() -> review(quote, "APPROVE"), "PURCHASE_APPROVAL_NOT_ELIGIBLE");
        assertReason(() -> orders.createOrder(command(quote)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void anExpiredPurchaseCannotBeApprovedOrSubmitted() {
        var approved = approved(1);
        now.updateAndGet(current -> current.plusSeconds(1801));
        assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_EXPIRED");
        customer("Je confirme encore");
        assertReason(() -> review(approved, "APPROVE"), "PURCHASE_EXPIRED");
        assertNoOrder();
    }

    @Test void aFreshSourceAfterExpiryCanStartOnlyANewUnapprovedPurchase() {
        var approved = approved(1);
        now.updateAndGet(current -> current.plusSeconds(1801));
        customer("Je recommence cet achat");
        var context = purchases.context(context());
        assertThat(context.status()).isEqualTo("NONE");
        assertThat(context.purchaseId()).isNull();
        var next = quote(1);
        assertThat(next.purchaseId()).isNotEqualTo(approved.purchaseId());
        assertThat(next.status()).isEqualTo("QUOTED");
        assertThat(next.approvalSourceMessageId()).isNull();
        assertReason(() -> orders.createOrder(command(next)), "PURCHASE_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }

    @Test void epochChangeRejectsAnOldPurchaseAndSource() {
        var approved = approved(1);
        when(values.get(anyString())).thenReturn("1");
        assertReason(() -> orders.createOrder(command(approved)), "CHECKOUT_STATE_CHANGED");
        assertNoOrder();
    }

    @Test void participantIdentityChangeCannotReuseTheOldApproval() {
        var approved = approved(1);
        jdbc.update("UPDATE conversations SET customer_phone='212699999999' WHERE id=?", conversation);
        assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_STALE_SOURCE");
        customer("Je commence mon propre achat");
        var next = quote(1);
        assertThat(next.purchaseId()).isNotEqualTo(approved.purchaseId());
        assertThat(next.status()).isEqualTo("QUOTED");
        assertThat(next.approvalSourceMessageId()).isNull();
        assertNoOrder();
    }

    @Test void futureWebhookCannotPoisonChronologyOfTheNextValidCustomerSource() {
        source = "synthetic-future-" + UUID.randomUUID();
        purchases.recordCustomerSource(seller, conversation, 0, source, "Je confirme", now.get().plusSeconds(86400));
        assertThat(purchases.context(context()).source().eligible()).isFalse();
        customer("Je sélectionne une huile");
        assertThat(purchases.context(context()).source().eligible()).isTrue();
        assertThat(quote(1).status()).isEqualTo("QUOTED");
        assertNoOrder();
    }

    @Test void consumedPurchaseIdentityCannotBeRevivedAfterAnotherPurchaseHasStarted() {
        var approved = approved(1);
        orders.createOrder(command(approved));
        customer("Je commence un autre achat");
        var next = quote(2);
        assertReason(() -> quote(approved.purchaseId(), 1, null, null, null, null, null), "PURCHASE_CONSUMED");
        assertThat(purchases.context(context()).purchaseId()).isEqualTo(next.purchaseId());
        assertOneOrder(19);
    }

    @ParameterizedTest @ValueSource(strings = {"HUMAN_TAKEN", "RESOLVED", "REQUIRES_ATTENTION"})
    void takeoverOrResolvePreventsANewAutonomousOrder(String status) {
        var approved = approved(1);
        jdbc.update("UPDATE conversations SET status=? WHERE id=?", status, conversation);
        assertReason(() -> orders.createOrder(command(approved)), "CHECKOUT_STATE_CHANGED");
        assertNoOrder();
    }

    @Test void anotherSellerCannotUseTheConversationOrPurchaseProof() {
        var approved = approved(1);
        assertReason(() -> purchases.context(new WhatsAppPurchaseService.ContextRequest(
                UUID.randomUUID(), conversation, source, 0L)), "PURCHASE_OWNER_MISMATCH");
        assertReason(() -> purchases.context(new WhatsAppPurchaseService.ContextRequest(
                seller, UUID.randomUUID(), source, 0L)), "PURCHASE_OWNER_MISMATCH");
        assertReason(() -> purchases.review(new WhatsAppPurchaseService.ReviewRequest(seller, conversation,
                source, 0L, UUID.randomUUID(), approved.fingerprint(), "APPROVE", source)), "PURCHASE_PROOF_REQUIRED");
        assertNoOrder();
    }

    @Test void aDifferentConversationCannotUseThePurchaseNonceOrCustomerSource() {
        var approved = approved(1);
        UUID anotherConversation = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,customer_phone,status,priority_score,
                    last_activity,created_at,updated_at)
                VALUES (?,?,'WHATSAPP','212699999998','AI_HANDLING',0,NOW(),NOW(),NOW())
                """, anotherConversation, seller);
        String otherSource = "synthetic-other-conversation-" + UUID.randomUUID();
        now.updateAndGet(current -> current.plusSeconds(2));
        purchases.recordCustomerSource(seller, anotherConversation, 0, otherSource, "Je confirme", now.get());
        assertReason(() -> purchases.context(new WhatsAppPurchaseService.ContextRequest(
                seller, anotherConversation, source, 0L)), "PURCHASE_STALE_SOURCE");
        assertReason(() -> purchases.review(new WhatsAppPurchaseService.ReviewRequest(seller, anotherConversation,
                otherSource, 0L, approved.purchaseId(), approved.fingerprint(), "APPROVE", otherSource)), "PURCHASE_PROOF_REQUIRED");
        assertThat(purchases.context(context()).status()).isEqualTo("APPROVED");
        assertNoOrder();
    }

    @ParameterizedTest @ValueSource(strings = {"SELLER", "CONVERSATION"})
    void consumingAForeignReceiptCannotConsumeThisPurchase(String wrongOwner) {
        var approved = approved(1);
        var receipt = mock(OrderDTOs.OrderResponse.class);
        when(receipt.sellerId()).thenReturn("SELLER".equals(wrongOwner) ? UUID.randomUUID() : seller);
        when(receipt.conversationId()).thenReturn(UUID.randomUUID());
        assertReason(() -> purchases.consume(command(approved), receipt), "PURCHASE_OWNER_MISMATCH");
        assertThat(purchases.context(context()).status()).isEqualTo("APPROVED");
        assertNoOrder();
    }

    @Test void aConsumedReceiptIsNotExposedAfterItsOrderNoLongerBelongsToThisConversation() {
        var approved = approved(1);
        var receipt = orders.createOrder(command(approved));
        jdbc.update("UPDATE orders SET conversation_id=NULL WHERE id=?", receipt.id());
        var context = purchases.context(context());
        assertThat(context.status()).isEqualTo("CONSUMED");
        assertThat(context.receipt()).isNull();
        assertOneOrder(19);
    }

    @Test void rejectedStockRollsBackTheOrderNotificationAndPurchaseConsumptionTogether() {
        var approved = approved(2);
        jdbc.update("UPDATE products SET stock_quantity=1 WHERE id=?", product);
        assertThatThrownBy(() -> orders.createOrder(command(approved))).isInstanceOf(InsufficientStockException.class);
        assertThat(purchases.context(context()).status()).isEqualTo("APPROVED");
        assertThat(stock()).isEqualTo(1);
        assertThat(count("orders")).isZero();
        assertThat(count("seller_order_notifications")).isZero();
        verifyNoInteractions(transport);
    }

    @Test void purchaseStateWriteFailureRollsBackOrderStockAndNotification() {
        var approved = approved(2);
        String constraint = "synthetic_purchase_write_" + conversation.toString().replace("-", "");
        jdbc.execute("ALTER TABLE conversations ADD CONSTRAINT " + constraint
                + " CHECK (id <> '" + conversation + "'::uuid OR "
                + "checkout_context->'purchase'->>'status' IS DISTINCT FROM 'CONSUMED')");
        try {
            assertReason(() -> orders.createOrder(command(approved)), "PURCHASE_STATE_UNAVAILABLE");
            assertNoOrder();
            assertThat(purchases.context(context()).status()).isEqualTo("APPROVED");
        } finally {
            jdbc.execute("ALTER TABLE conversations DROP CONSTRAINT " + constraint);
        }
    }

    @Test void trustedDecimalSummaryDistinguishesThe500And410MadBaskets() {
        UUID honey = UUID.randomUUID();
        UUID rope = UUID.randomUUID();
        UUID pan = UUID.randomUUID();
        seedProduct(honey, "Synthetic honey", "140.00");
        seedProduct(rope, "Synthetic rope", "85.00");
        seedProduct(pan, "Synthetic pan", "240.00");
        var mixed = purchases.quote(new WhatsAppPurchaseService.QuoteRequest(seller, conversation, source, 0L, null,
                List.of(new OrderDTOs.OrderItemRequest(product, "Untrusted label", 2),
                        new OrderDTOs.OrderItemRequest(honey, "Untrusted label", 1),
                        new OrderDTOs.OrderItemRequest(rope, "Untrusted label", 2)), null, null, null, null));
        assertThat(mixed.total()).isEqualTo("500.00");
        assertThat(mixed.summary()).contains("• Synthetic oil\n  الكمية: 2 — الثمن للوحدة: 95 درهم", "المجموع: 500 درهم")
                .doesNotContain("Untrusted label");
        customer("Finalement une poêle et deux cordes");
        review(mixed, "INVALIDATE");
        var other = purchases.quote(new WhatsAppPurchaseService.QuoteRequest(seller, conversation, source, 0L, mixed.purchaseId(),
                List.of(new OrderDTOs.OrderItemRequest(pan, "Untrusted label", 1),
                        new OrderDTOs.OrderItemRequest(rope, "Untrusted label", 2)), null, null, null, null));
        assertThat(other.total()).isEqualTo("410.00");
        assertThat(other.summary()).contains("المجموع: 410 درهم");
        assertThat(other.fingerprint()).isNotEqualTo(mixed.fingerprint());
        assertNoOrder();
    }

    @Test void canonicalSummaryUsesDarijaAndExactDashboardNamesAt235Mad() {
        String oilName = "Huile d'Olive Extra Vierge 1L";
        String honeyName = "Miel Pur de Thym 500g";
        jdbc.update("UPDATE products SET name=? WHERE id=?", oilName, product);
        UUID honey = UUID.randomUUID();
        seedProduct(honey, honeyName, "140.00");
        var quote = purchases.quote(new WhatsAppPurchaseService.QuoteRequest(seller, conversation, source, 0L, null,
                List.of(new OrderDTOs.OrderItemRequest(product, "زيت الزيتون", 1),
                        new OrderDTOs.OrderItemRequest(honey, "Miel abrégé", 1)), null, null, null, null));

        assertThat(quote.items()).extracting(WhatsAppPurchaseService.QuoteItem::productName).containsExactly(oilName, honeyName);
        assertThat(quote.total()).isEqualTo("235.00");
        assertThat(quote.summary()).isEqualTo("هادي الطلبية ديالك:\n\n• " + oilName
                + "\n  الكمية: 1 — الثمن للوحدة: 95 درهم\n\n• " + honeyName
                + "\n  الكمية: 1 — الثمن للوحدة: 140 درهم\n\nالمجموع: 235 درهم\n\nواش كتأكد هاد الطلبية؟");
        assertReason(() -> orders.createOrder(command(quote)), "PURCHASE_CONFIRMATION_REQUIRED");
        var approved = approve(quote);
        assertThat(orders.createOrder(command(approved)).totalAmount()).isEqualByComparingTo("235.00");
        assertOneOrder(19);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Crème Éclat d'été — édition spéciale 250ml / العناية", "Huile  Olive\tPremium 1L", "  Cre\u0300me — 500g  "})
    void canonicalSummaryPreservesMerchantSpellingPunctuationAndWhitespace(String productName) {
        jdbc.update("UPDATE products SET name=? WHERE id=?", productName, product);
        var quote = quote(1);
        assertThat(quote.items().getFirst().productName()).isEqualTo(productName);
        assertThat(quote.summary()).contains("• " + productName + "\n  الكمية:");
        assertNoOrder();
    }

    @Test void aNameMatchingAReservedOrderReferenceRejectsInsteadOfChangingThePresentedName() {
        jdbc.update("UPDATE products SET name=? WHERE id=?", "Série CMD-000123 — 2026", product);
        assertReason(() -> quote(1), "PURCHASE_SUMMARY_LIMIT");
        assertThat(purchases.context(context()).status()).isEqualTo("NONE");
        assertNoOrder();
    }

    @Test void canonicalSummaryDoesNotAbbreviateALongStoredProductName() {
        String productName = "Édition spéciale العناية — " + "Original ".repeat(18) + "500g";
        jdbc.update("UPDATE products SET name=? WHERE id=?", productName, product);
        assertThat(quote(1).summary()).contains("• " + productName + "\n  الكمية:");
        assertNoOrder();
    }

    @ParameterizedTest
    @ValueSource(strings = {"QUOTED", "APPROVED"})
    void refreshingAnUnchangedPresentedQuotePreservesItsOriginalTextAndApproval(String status) {
        var quote = quote(1);
        String legacySummary = "Panier / السلة\nSynthetic oil × 1 — 95.00 MAD = 95.00 MAD\nTotal: 95.00 MAD\nConfirmez ce panier / واش كتأكد هاد الطلبية؟";
        jdbc.update("UPDATE conversations SET checkout_context=jsonb_set(checkout_context,'{purchase,summary}',to_jsonb(?::text)) WHERE id=?",
                legacySummary, conversation);
        var legacy = purchases.context(context());
        summarySent(legacy);
        customer("APPROVED".equals(status) ? "Je confirme ce panier" : "Je complète la livraison");
        var reviewed = review(legacy, "APPROVED".equals(status) ? "APPROVE" : "CONTINUE");
        String presentedAt = jdbc.queryForObject("SELECT checkout_context->'purchase'->>'presentedAt' FROM conversations WHERE id=?",
                String.class, conversation);
        var refreshed = quote(quote.purchaseId(), 1, null, "Synthetic buyer", "0612345678", "Rabat", "Synthetic address");

        assertThat(refreshed.summary()).isEqualTo(legacySummary);
        assertThat(refreshed.status()).isEqualTo(status);
        assertThat(refreshed.fingerprint()).isEqualTo(quote.fingerprint());
        assertThat(refreshed.approvalSourceMessageId()).isEqualTo(reviewed.approvalSourceMessageId());
        assertThat(jdbc.queryForObject("SELECT checkout_context->'purchase'->>'presentedAt' FROM conversations WHERE id=?",
                String.class, conversation)).isEqualTo(presentedAt);
        if ("QUOTED".equals(status)) {
            customer("Je confirme le panier présenté");
            refreshed = review(refreshed, "APPROVE");
        }
        assertThat(orders.createOrder(command(refreshed)).totalAmount()).isEqualByComparingTo("95.00");
        assertOneOrder(19);
    }

    @Test void oversizedExactProductNamesRejectTheQuoteInsteadOfTruncatingIt() {
        String productName = "عسل ".repeat(55);
        jdbc.update("UPDATE products SET name=? WHERE id=?", productName, product);
        var items = java.util.stream.IntStream.range(0, 20)
                .mapToObj(index -> new OrderDTOs.OrderItemRequest(product, "Untrusted label", 1)).toList();
        assertReason(() -> purchases.quote(new WhatsAppPurchaseService.QuoteRequest(seller, conversation, source, 0L,
                null, items, null, null, null, null)), "PURCHASE_SUMMARY_LIMIT");
        assertThat(purchases.context(context()).status()).isEqualTo("NONE");
        assertNoOrder();
    }

    private void seedProduct(UUID identifier, String name, String price) {
        jdbc.update("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,created_at,updated_at)
                VALUES (?,?,?,'Synthetic consent catalog',?,'test',20,NOW(),NOW())
                """, identifier, seller, name, new BigDecimal(price));
    }

    private void customer(String text) {
        now.updateAndGet(current -> current.plusSeconds(2));
        source = "synthetic-customer-" + UUID.randomUUID();
        purchases.recordCustomerSource(seller, conversation, 0, source, text, now.get());
    }

    private WhatsAppPurchaseService.ContextRequest context() {
        return new WhatsAppPurchaseService.ContextRequest(seller, conversation, source, 0L);
    }

    private WhatsAppPurchaseService.Response quote(int quantity) {
        return quote(null, quantity, null, null, null, null, null);
    }

    private WhatsAppPurchaseService.Response quote(UUID purchaseId, int quantity, BigDecimal agreed,
            String name, String phone, String city, String address) {
        return purchases.quote(new WhatsAppPurchaseService.QuoteRequest(seller, conversation, source, 0L, purchaseId,
                List.of(new OrderDTOs.OrderItemRequest(product, "Synthetic oil", quantity, agreed)), name, phone, city, address));
    }

    private void summarySent(WhatsAppPurchaseService.Response quote) {
        now.updateAndGet(current -> current.plusSeconds(1));
        purchases.summarySent(seller, conversation, quote.summary());
    }

    private WhatsAppPurchaseService.Response approve(WhatsAppPurchaseService.Response quote) {
        summarySent(quote);
        customer("Okay je confirme cette commande");
        return review(quote, "APPROVE");
    }

    private WhatsAppPurchaseService.Response approved(int quantity) {
        return approve(quote(quantity));
    }

    private WhatsAppPurchaseService.Response review(WhatsAppPurchaseService.Response quote, String decision) {
        return purchases.review(new WhatsAppPurchaseService.ReviewRequest(seller, conversation, source, 0L,
                quote.purchaseId(), quote.fingerprint(), decision, source));
    }

    private OrderDTOs.CreateOrderRequest command(WhatsAppPurchaseService.Response quote) {
        return command(quote, "Synthetic address");
    }

    private OrderDTOs.CreateOrderRequest command(WhatsAppPurchaseService.Response quote, String address) {
        List<OrderDTOs.OrderItemRequest> items = quote == null
                ? List.of(new OrderDTOs.OrderItemRequest(product, "Synthetic oil", 1))
                : quote.items().stream().map(item -> new OrderDTOs.OrderItemRequest(item.productId(), item.productName(),
                        item.quantity(), new BigDecimal(item.unitPrice()))).toList();
        return new OrderDTOs.CreateOrderRequest(seller, conversation, "model-" + UUID.randomUUID(),
                "Synthetic buyer", "0612345678", null, "Rabat", address, null, null, null, null, items,
                "AI", null, source, UUID.randomUUID(), 0L, quote == null ? null : quote.purchaseId(),
                quote == null ? null : quote.fingerprint());
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE seller_id=?", Integer.class, seller);
    }

    private int stock() {
        return jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id=?", Integer.class, product);
    }

    private void assertNoOrder() {
        assertThat(count("orders")).isZero();
        assertThat(count("seller_order_notifications")).isZero();
        assertThat(stock()).isEqualTo(20);
        verifyNoInteractions(transport);
    }

    private void assertOneOrder(int remainingStock) {
        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(remainingStock);
        verifyNoInteractions(transport);
    }

    private static void assertReason(ThrowingCallable action, String reason) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
                failure -> assertThat(failure.getReason()).isEqualTo(reason));
    }
}
