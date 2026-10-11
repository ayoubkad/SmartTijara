package com.smarttijara.order;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.smarttijara.conversation.ConversationAiTurnService;
import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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

/** Synthetic checkout/source receipts in disposable PostgreSQL; never calls a live provider. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "smarttijara.orders.seller-notifications.automatic-dispatch=false",
        "spring.cache.type=none"
})
@Testcontainers
@ActiveProfiles("test")
class CheckoutContextPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = com.smarttijara.testsupport.PgVectorPostgresContainer.create();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
    @Autowired CheckoutContextService checkout;
    @Autowired OrderService orders;
    @Autowired SellerOrderNotificationService notifications;
    @Autowired ConversationAiTurnService turns;
    @Autowired com.smarttijara.conversation.ConversationService conversationService;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper mapper;
    @MockBean StringRedisTemplate redis;
    @MockBean EvolutionApiService transport;
    UUID seller, conversation, integration, product, request;
    String source;
    static final String PHONE = "0612345678";
    static final String PERSONAL = "212600000001";
    static final String ACCOUNT = "17841400000123456";
    static final String PARTICIPANT = "17841400000234567";

    @BeforeEach @SuppressWarnings("unchecked") void seed() {
        seller=UUID.randomUUID(); conversation=UUID.randomUUID(); integration=UUID.randomUUID(); product=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO sellers(id,name,email,password,personal_phone,whatsapp_status,whatsapp_instance_name,created_at,updated_at)
                VALUES (?,'Synthetic seller',?,'test-hash',?,'READY','synthetic-instance',NOW(),NOW())
                """, seller, seller+"@example.test", PERSONAL);
        jdbc.update("""
                INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status,token_expires_at)
                VALUES (?,?,'INSTAGRAM',?,'CONNECTED',NOW()+INTERVAL '1 day')
                """, integration,seller,ACCOUNT);
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,priority_score,
                    last_activity,last_customer_message_at,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,?,'AI_HANDLING',0,NOW(),NOW(),NOW(),NOW())
                """, conversation,seller,integration,PARTICIPANT);
        jdbc.update("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,created_at,updated_at)
                VALUES (?,?,'Synthetic item','Synthetic catalog',100.00,'test',20,NOW(),NOW())
                """,product,seller);
        ValueOperations<String,String> values=mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(),anyString(),any(Duration.class))).thenReturn(true);
        when(transport.getConnectedSenderNumber(any(),anyString())).thenReturn(Optional.of("212600000002"));
        when(transport.sendTextMessageOnce(any(),anyString(),anyString(),anyString())).thenReturn(true);
        claim("Je veux acheter Synthetic item; téléphone "+PHONE);
    }
    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM orders WHERE seller_id=?",seller);
        jdbc.update("DELETE FROM conversations WHERE seller_id=?",seller);
        jdbc.update("DELETE FROM seller_integrations WHERE seller_id=?",seller);
        jdbc.update("DELETE FROM products WHERE seller_id=?",seller);
        jdbc.update("DELETE FROM sellers WHERE id=?",seller);
    }

    @Test void purchaseWithoutPhoneCannotPrepareOrCreate() {
        assertReason(() -> checkout.prepare(prepare(null,"Rabat","Synthetic address")),"INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        assertReason(() -> orders.createOrder(command(null)),"CHECKOUT_NOT_READY");
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"\n", "\r\n"})
    void phoneBeforeNewlineNumericAddressRemainsCustomerProvided(String separator) {
        claim("Je veux acheter Synthetic item; téléphone "+PHONE+separator+"2 rue Exemple");
        var context=checkout.prepare(prepare(PHONE,"Rabat","2 rue Exemple"));
        assertThat(context.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"0612345678", "06 12-34-56-78", "06.12.34.56.78", "06\t12\t34\t56\t78"})
    void sameLineCustomerPhoneFormattingRemainsProvable(String customerPhone) {
        claim("Je veux acheter Synthetic item; téléphone "+customerPhone);
        assertThat(checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")).status())
                .isEqualTo("AWAITING_CONFIRMATION");
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"06123456789", "user0612345678", "0612345678suffix"})
    void customerPhoneProofCannotTakePartOfLongerIdentifier(String identifier) {
        claim("Je veux acheter Synthetic item; identifiant "+identifier);
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")),"CHECKOUT_PHONE_NOT_PROVIDED");
        assertNoOrder();
    }
    @Test void candidatePhoneIsNormalizedInDraftButConversationIdentityRemainsNull() {
        var context=checkout.prepare(prepare("06 12-34-56-78","Rabat","Synthetic address"));
        assertThat(context.orderCommand().deliveryPhone()).isEqualTo("212612345678");
        assertThat(context.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(jdbc.queryForObject("SELECT customer_phone FROM conversations WHERE id=?",String.class,conversation)).isNull();
        assertThat(context.summary()).contains("••••5678").doesNotContain(PHONE).doesNotContain(PARTICIPANT);
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={PARTICIPANT,ACCOUNT,"user0612345678","0000000000","12","@buyer"})
    void fakeIdentityAndMalformedPhoneRejected(String phone) {
        assertReason(() -> checkout.prepare(prepare(phone,"Rabat","Synthetic address")),"INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        assertNoOrder();
    }
    @Test void modelInventedPhoneCannotUseAnotherHistoricalCustomerValue() {
        assertReason(() -> checkout.prepare(prepare("0698765432","Rabat","Synthetic address")),"CHECKOUT_PHONE_NOT_PROVIDED");
        assertNoOrder();
    }
    @Test void phoneBeforeCurrentPurchaseIntakeIsNotReused() {
        claim("Nouvelle commande de Synthetic item");
        checkout.context(contextRequest());
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")),"CHECKOUT_PHONE_NOT_PROVIDED");
        claim("Téléphone "+PHONE);
        assertThat(checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")).status()).isEqualTo("AWAITING_CONFIRMATION");
    }
    @Test void oldPurchaseAndPhoneCannotBeReusedWithoutCurrentDurableIntake() {
        claim("Quelle est la couleur ?");
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")),"CHECKOUT_PURCHASE_INTENT_REQUIRED");
        assertNoOrder();
    }
    @Test void fragmentedCurrentIntakeRetainsOnlyItsCustomerPhoneEvidence() {
        jdbc.update("UPDATE conversation_messages SET content='Je veux acheter Synthetic item' WHERE ai_request_id=?",request);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("NONE");
        claim("Rabat");checkout.context(contextRequest());
        claim("Téléphone "+PHONE);checkout.context(contextRequest());
        assertThat(prepared().status()).isEqualTo("AWAITING_CONFIRMATION");assertNoOrder();
    }
    @Test void delayedOldProviderPhoneInsertedAfterNewIntakeCannotBecomeCurrentDeliveryData() {
        jdbc.update("UPDATE conversation_messages SET content='Je veux acheter Synthetic item' WHERE ai_request_id=?",request);
        checkout.context(contextRequest());claim("Téléphone "+PHONE);
        jdbc.update("UPDATE conversation_messages SET occurred_at=NOW()-INTERVAL '10 minutes' WHERE ai_request_id=?",request);
        assertReason(() -> prepared(),"CHECKOUT_PHONE_NOT_PROVIDED");assertNoOrder();
    }
    @Test void nameCityAndAddressFollowExistingRequiredContract() {
        assertReason(() -> checkout.prepare(prepare(PHONE,null,"Synthetic address")),"CHECKOUT_CITY_REQUIRED");
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat",null)),"CHECKOUT_ADDRESS_REQUIRED");
        var base=prepare(PHONE,"Rabat","Synthetic address");
        assertReason(() -> checkout.prepare(new CheckoutContextService.PrepareRequest(seller,conversation,source,request,
                null,base.deliveryPhone(),base.shippingCity(),base.shippingAddress(),base.items(),"fr")),"CHECKOUT_NAME_REQUIRED");
        assertNoOrder();
    }
    @Test void completeQuoteWithoutConfirmationNeverCreatesOrder() {
        var context=prepared();
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("AWAITING_CONFIRMATION");
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"CONFIRM_ORDER", "MODIFY_ORDER", "REJECT_ORDER", "UNCLEAR"})
    void inconsistentSemanticDecisionNeverAuthorizes(String intent) {
        var quote=prepared();summarySent(quote);claim("Synthetic semantic statement");
        assertReason(() -> review(quote,new CheckoutContextService.Decision(intent,true,true,true)),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }
    @Test void reviewBindsVersionAndSummaryRequestOutsideModel() {
        var quote=prepared();summarySent(quote);claim("Synthetic clear approval");
        var decision=new CheckoutContextService.Decision("CONFIRM_ORDER",true,false,false);
        assertReason(() -> checkout.review(new CheckoutContextService.ReviewRequest(seller,conversation,source,request,
                UUID.randomUUID(),quote.summaryRequestId(),decision)),"CHECKOUT_NOT_READY");
        assertReason(() -> checkout.review(new CheckoutContextService.ReviewRequest(seller,conversation,source,request,
                quote.checkoutId(),UUID.randomUUID(),decision)),"CHECKOUT_NOT_READY");
        assertNoOrder();
    }
    @Test void semanticModificationRetiresQuoteAndPreservesDeliveryIntake() {
        var quote=prepared();summarySent(quote);claim("Synthetic changed quantity");
        assertThat(review(quote,new CheckoutContextService.Decision("MODIFY_ORDER",false,true,false)).status()).isEqualTo("NONE");
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_NOT_READY");
        var revised=prepared();assertThat(revised.checkoutId()).isNotEqualTo(quote.checkoutId());
        assertThat(revised.orderCommand().deliveryPhone()).isEqualTo("212612345678");assertNoOrder();
    }
    @Test void semanticRejectionCancelsOnlyDraftWithoutOrder() {
        var quote=prepared();summarySent(quote);claim("Synthetic rejection");
        assertThat(review(quote,new CheckoutContextService.Decision("REJECT_ORDER",false,false,false)).reason()).isEqualTo("CHECKOUT_CANCELLED");
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CANCELLED");assertNoOrder();
    }
    @Test void unclearChangeCannotLeaveOldQuoteAuthorizable() {
        var quote=prepared();summarySent(quote);claim("Synthetic conditional change");
        review(quote,new CheckoutContextService.Decision("UNCLEAR",false,true,true));
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_NOT_READY");assertNoOrder();
    }
    @Test void unclearTurnRequiresFreshRecapBeforeLaterApproval() {
        var quote=prepared();summarySent(quote);claim("Synthetic commercial question");
        review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
        claim("Synthetic clear approval");
        assertReason(() -> approve(quote),"CHECKOUT_REVIEW_CHANGED");assertNoOrder();
    }
    @Test void extraSourceAfterReviewCannotReuseApprovalOfSmallerBatch() {
        var quote=prepared();summarySent(quote);claim("Synthetic clear approval");approve(quote);
        addSource("Synthetic later modification",request);
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");assertNoOrder();
    }
    @Test void prepareAfterReviewCreatesNewVersionWithoutApproval() {
        var quote=prepared();summarySent(quote);claim("Synthetic clear approval");approve(quote);
        var revised=prepared();summarySent(revised);
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_NOT_READY");
        assertReason(() -> orders.createOrder(command(revised.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"UNKNOWN_EVENT", "UNSUPPORTED_MEDIA"})
    void mixedBatchCannotReceiveApprovalEvenWhenModelProposesConfirmation(String kind) {
        var quote=prepared();summarySent(quote);claim("Synthetic clear approval");
        String media=addSource("Synthetic event",request);
        jdbc.update("UPDATE conversation_messages SET source_kind=? WHERE provider_message_id=?",kind,media);
        assertReason(() -> approve(quote),"CHECKOUT_CONFIRMATION_REQUIRED");assertNoOrder();
    }
    @Test void positiveTextAloneCannotAuthorizeWithoutBoundSemanticReview() {
        var context=prepared();summarySent(context);claim("oui");
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"oui","je confirme","Yes, confirm the order!","واخا أكد","نعم أكد الطلبية","نعم أؤكد","اه","آه","آه!",
            "صافي صيفط ليا داكشي اللي تفاهمنا عليه"})
    void explicitConfirmationAfterExactSentSummaryCreatesConfirmedOrderAndOneSharedNotification(String confirmation) {
        var context=prepared(); summarySent(context); claim(confirmation);approve(context);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("READY");
        var order=orders.createOrder(command(context.checkoutId()));
        assertThat(order.status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(order.totalAmount()).isEqualByComparingTo("100.00");
        assertThat(order.deliveryPhone()).isEqualTo("212612345678");
        assertThat(order.conversationId()).isEqualTo(conversation);
        assertThat(jdbc.queryForObject("SELECT customer_phone FROM conversations WHERE id=?",String.class,conversation)).isNull();
        assertThat(count("orders")).isEqualTo(1); assertThat(count("seller_order_notifications")).isEqualTo(1);
        verifyNoInteractions(transport);
        notifications.dispatch(seller,order.id()); notifications.dispatch(seller,order.id());
        verify(transport,times(1)).sendTextMessageOnce(eq(seller),eq("synthetic-instance"),eq(PERSONAL),anyString());
        assertThat(jdbc.queryForObject("SELECT status FROM seller_order_notifications WHERE order_id=?",String.class,order.id())).isEqualTo("SENT");
    }
    @ParameterizedTest @ValueSource(strings={"oui mais change la quantité","non","pas encore","I do not confirm","oui? prix?","oui, autre adresse",
            "اه ولكن بدل الكمية","لا ماشي اه","اه؟ الثمن؟"})
    void ambiguousRefusalOrCorrectionCannotConfirm(String confirmation) {
        var context=prepared();summarySent(context);claim(confirmation);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("AWAITING_CONFIRMATION");
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"oui","اه"})
    void yesFragmentAlongsideCorrectionIsNotReady(String confirmation) {
        var context=prepared();summarySent(context);claim(confirmation);
        addSource("change la quantité",request);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("AWAITING_CONFIRMATION");assertNoOrder();
    }
    @Test void separateEarlierCorrectionRequiresNewSummaryBeforeLaterYes() {
        var context=prepared();summarySent(context);claim("change la quantité");
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("AWAITING_CONFIRMATION");
        claim("oui");assertThat(checkout.context(contextRequest()).reason()).isEqualTo("CHECKOUT_REVIEW_CHANGED");
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_REVIEW_CHANGED");assertNoOrder();
        var revised=prepared();summarySent(revised);claim("je confirme");approve(revised);
        assertThat(orders.createOrder(command(revised.checkoutId())).status()).isEqualTo(OrderStatus.CONFIRMED);
    }
    @ParameterizedTest @ValueSource(strings={"oui","اه"})
    void failedUnsentOrChangedSummaryCannotProveConsent(String confirmation) {
        var context=prepared();summarySent(context);
        jdbc.update("UPDATE conversation_messages SET delivery_status='FAILED' WHERE role='AI' AND conversation_id=?",conversation);
        claim(confirmation);assertThat(checkout.context(contextRequest()).status()).isEqualTo("AWAITING_CONFIRMATION");
        jdbc.update("UPDATE conversation_messages SET delivery_status='SENT',content='different summary' WHERE role='AI' AND conversation_id=?",conversation);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("AWAITING_CONFIRMATION");assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"oui","اه"})
    void repeatedDistinctConfirmationAndDuplicateInternalRequestReturnSamePersistedOrder(String confirmation) {
        var context=prepared();summarySent(context);claim(confirmation);approve(context);
        var first=orders.createOrder(command(context.checkoutId()));
        var duplicate=orders.createOrder(command(context.checkoutId()));
        assertThat(duplicate.id()).isEqualTo(first.id());assertThat(duplicate.duplicate()).isTrue();
        claim("واخا أكد");approve(context);
        var consumed=checkout.context(contextRequest());assertThat(consumed.status()).isEqualTo("CONSUMED");
        assertThat(consumed.receipt().id()).isEqualTo(first.id());
        assertThat(orders.createOrder(command(context.checkoutId())).id()).isEqualTo(first.id());
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"UNKNOWN_EVENT","UNSUPPORTED_MEDIA"})
    void shortDarijaConfirmationCannotIgnoreNonTextSourceInSameBatch(String sourceKind) {
        var context=prepared();summarySent(context);claim("اه");
        String additional=addSource("Synthetic unrecognized content",request);
        jdbc.update("UPDATE conversation_messages SET source_kind=?,source_subtype=?,attachment_count=1 WHERE provider_message_id=?",
                sourceKind,"UNKNOWN_EVENT".equals(sourceKind) ? "UNKNOWN" : "IMAGE",additional);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("AWAITING_CONFIRMATION");
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();assertThat(stock()).isEqualTo(20);
    }
    @Test void laterCatalogQuestionDoesNotReceiveUnsolicitedOrderConfirmationAndNeedsNewPurchaseForNextDraft() {
        var context=prepared();summarySent(context);claim("oui");approve(context);orders.createOrder(command(context.checkoutId()));
        claim("Quelle est la couleur ?");
        assertThat(checkout.context(contextRequest()).receipt()).isNull();
        assertThat(review(context, new CheckoutContextService.Decision("UNCLEAR",false,false,true)).status()).isEqualTo("NONE");
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")),"CHECKOUT_NEW_PURCHASE_REQUIRED");
        claim("Nouvelle commande; téléphone "+PHONE);
        assertThat(checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")).checkoutId()).isNotEqualTo(context.checkoutId());
        assertThat(count("orders")).isEqualTo(1);
    }
    @Test void consumedCheckoutExposesFreshPurchaseEvidenceWithoutReviewingThePreviousOrder() {
        var previous=prepared();summarySent(previous);claim("اه");approve(previous);
        var first=orders.createOrder(command(previous.checkoutId()));
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("CONSUMED");

        claim("سلام بغيت ميزان 5kg");
        var current=checkout.context(contextRequest());
        assertThat(current.status()).isEqualTo("NONE");
        assertThat(current.reason()).isEqualTo("CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertThat(current.confirmationEligible()).isFalse();
        assertThat(current.orderCommand()).isNull();
        assertThat(current.summary()).isNull();
        assertThat(current.receipt()).isNull();
        var evidence=mapper.valueToTree(current).path("purchaseEvidence");
        assertThat(evidence.path("previousCheckoutId").asText()).isEqualTo(previous.checkoutId().toString());
        assertThat(evidence.path("sourceMessageIds").size()).isEqualTo(1);
        assertThat(evidence.path("sourceMessageIds").get(0).asText()).isEqualTo(source);
        assertThat(jdbc.queryForObject("SELECT checkout_context->>'orderId' FROM conversations WHERE id=?",String.class,conversation))
                .isEqualTo(first.id().toString());
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
        verifyNoInteractions(transport);
    }
    @Test void darijaTwoTurnNewPurchaseAfterConsumedOrderRequiresItsOwnRecapAndConfirmation() throws Exception {
        var previous=prepared();summarySent(previous);claim("اه");approve(previous);
        var first=orders.createOrder(command(previous.checkoutId()));
        jdbc.update("UPDATE products SET name='Balance Cuisine Digitale 5kg',price=130.00 WHERE id=?",product);

        claim("سلام بغيت ميزان 5kg");
        String purchaseSource=source;
        checkout.context(contextRequest());
        jdbc.update("UPDATE conversation_messages SET ai_processing_status='COMPLETED' WHERE provider_message_id=?",purchaseSource);
        // The second turn includes synthetic delivery facts so this test cannot inherit A's phone.
        claim("اه عجبني هذا صيفطو ليا\nرقم الهاتف "+PHONE+"، الرباط، Synthetic address");
        var second=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(purchaseSource,source),"NEW_PURCHASE_INTENT",false));
        assertThat(second.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(second.checkoutId()).isNotEqualTo(previous.checkoutId());
        assertThat(second.orderCommand().idempotencyKey()).isNotEqualTo(previous.orderCommand().idempotencyKey());
        assertThat(second.summary()).contains("Balance Cuisine Digitale 5kg","130.00 MAD");
        assertThat(second.confirmationEligible()).isFalse();
        assertReason(() -> orders.createOrder(command(second.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);

        summarySent(second);claim("اه");approve(second);
        var secondOrder=orders.createOrder(command(second.checkoutId()));
        assertThat(secondOrder.id()).isNotEqualTo(first.id());
        assertThat(secondOrder.totalAmount()).isEqualByComparingTo("130.00");
        assertThat(orders.createOrder(command(second.checkoutId())).id()).isEqualTo(secondOrder.id());
        assertThat(count("orders")).isEqualTo(2);assertThat(count("seller_order_notifications")).isEqualTo(2);
        assertThat(stock()).isEqualTo(18);verifyNoInteractions(transport);
    }
    @Test void semanticSingleMessagePurchaseNeedsNoExplicitNewOrderPhrase() throws Exception {
        var previous=consumePrevious();
        claim("عجبني هاد المنتوج ناخدو؛ رقم الهاتف "+PHONE);
        var current=checkout.context(contextRequest());
        assertThat(current.confirmationEligible()).isFalse();
        var second=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        assertThat(second.checkoutId()).isNotEqualTo(previous.checkoutId());
        assertReason(() -> approve(second),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @ParameterizedTest @ValueSource(strings={"FOLLOW_UP","UNCLEAR"})
    void semanticFollowUpAndUnclearNeverResetConsumedOrderEvenWithLegacyNewOrderWords(String intent) throws Exception {
        var previous=consumePrevious();
        claim("Nouvelle commande ? رقم الهاتف "+PHONE);
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),intent,"UNCLEAR".equals(intent))),
                "CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void ambiguousNewPurchaseCannotUseTheLegacyKeywordFallback() throws Exception {
        var previous=consumePrevious();claim("Nouvelle commande; téléphone "+PHONE);
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",true)),
                "CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={
            "{\"intent\":\"NEW_PURCHASE_INTENT\",\"ambiguous\":\"false\"}",
            "{\"intent\":\"NEW_PURCHASE_INTENT\",\"ambiguous\":0}",
            "{\"intent\":\"CONFIRM_ORDER\",\"ambiguous\":false}",
            "{\"intent\":\"NEW_PURCHASE_INTENT\"}",
            "{\"intent\":\"NEW_PURCHASE_INTENT\",\"ambiguous\":false,\"sourceMessageIds\":[\"forged\"]}",
            "{\"intent\":\"NEW_PURCHASE_INTENT\",\"ambiguous\":false,\"ambiguous\":true}",
            "{\"intent\":\"NEW_PURCHASE_INTENT\",\"intent\":\"FOLLOW_UP\",\"ambiguous\":false}",
            "null", "[]"})
    void purchaseIntentWireRejectsCoercionMissingFieldsExtraIdsAndDuplicateKeys(String intentJson) {
        assertThatThrownBy(() -> {
            var body=semanticPrepareBody(UUID.randomUUID(),List.of(source),"NEW_PURCHASE_INTENT",false);
            body.put("purchaseIntent","synthetic-intent-placeholder");
            String json=mapper.writeValueAsString(body).replace("\"synthetic-intent-placeholder\"",intentJson);
            var parsed=mapper.readValue(json,CheckoutContextService.PrepareRequest.class);
            // Explicit null is not a proposal; it cannot fall back with supplied evidence.
            checkout.prepare(parsed);
        }).isInstanceOfAny(com.fasterxml.jackson.core.JsonProcessingException.class,ResponseStatusException.class);
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"NUMERIC_ID","NULL_ID","EMPTY","DUPLICATE","EXTRA_FIELD","INVALID_UUID","DUPLICATE_KEY"})
    void purchaseEvidenceWireRequiresOnlyBoundedDistinctStringReferences(String corruption) throws Exception {
        UUID prior=UUID.randomUUID();
        var body=semanticPrepareBody(prior,List.of(source),"NEW_PURCHASE_INTENT",false);
        var evidence=(com.fasterxml.jackson.databind.node.ObjectNode)body.get("purchaseEvidence");
        switch(corruption) {
            case "NUMERIC_ID" -> evidence.putArray("sourceMessageIds").add(42);
            case "NULL_ID" -> evidence.putArray("sourceMessageIds").addNull();
            case "EMPTY" -> evidence.putArray("sourceMessageIds");
            case "DUPLICATE" -> evidence.putArray("sourceMessageIds").add(source).add(source);
            case "EXTRA_FIELD" -> evidence.put("sellerId",seller.toString());
            case "INVALID_UUID" -> evidence.put("previousCheckoutId","1-1-1-1-1");
        }
        String wire=mapper.writeValueAsString(body);
        if ("DUPLICATE_KEY".equals(corruption)) wire=wire.replace("\"previousCheckoutId\":\""+prior+"\"",
                "\"previousCheckoutId\":\""+prior+"\",\"previousCheckoutId\":\""+prior+"\"");
        String json=wire;
        assertThatThrownBy(() -> mapper.readValue(json,CheckoutContextService.PrepareRequest.class))
                .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"INTENT_NULL","EVIDENCE_NULL","BOTH_NULL"})
    void explicitlyNullPurchaseWireFieldsCannotDowngradeToLegacyKeywordAuthorization(String corruption) throws Exception {
        var previous=consumePrevious();claim("Nouvelle commande; téléphone "+PHONE);
        var body=semanticPrepareBody(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        if (!"EVIDENCE_NULL".equals(corruption)) body.putNull("purchaseIntent");
        if (!"INTENT_NULL".equals(corruption)) body.putNull("purchaseEvidence");
        assertThatThrownBy(() -> mapper.treeToValue(body,CheckoutContextService.PrepareRequest.class))
                .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void omittedLegacyPurchaseFieldsRemainCompatibleAndSerializeWithoutNullMarkers() throws Exception {
        var body=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(prepare(PHONE,"Rabat","Synthetic address"));
        assertThat(body.has("purchaseIntent")).isFalse();
        assertThat(body.has("purchaseEvidence")).isFalse();
        var parsed=mapper.treeToValue(body,CheckoutContextService.PrepareRequest.class);
        assertThat(checkout.prepare(parsed).status()).isEqualTo("AWAITING_CONFIRMATION");assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"FORGED","PREVIOUS_APPROVAL","MISSING_CURRENT","REVERSED","DUPLICATE","OVERSIZED","WRONG_CHECKOUT"})
    void semanticPurchaseEvidenceCannotBeForgedReplayedReorderedOrPartiallySelected(String corruption) throws Exception {
        var previous=consumePrevious();String approvalSource=source;
        claim("سلام بغيت ميزان 5kg");String firstSource=source;
        claim("اه عجبني هذا صيفطو ليا؛ رقم الهاتف "+PHONE);
        var ids=switch(corruption) {
            case "FORGED" -> List.of(firstSource,"mid.forged");
            case "PREVIOUS_APPROVAL" -> List.of(approvalSource,firstSource,source);
            case "MISSING_CURRENT" -> List.of(firstSource);
            case "REVERSED" -> List.of(source,firstSource);
            case "DUPLICATE" -> List.of(firstSource,source,source);
            case "OVERSIZED" -> java.util.stream.IntStream.range(0,201).mapToObj(index -> "mid.forged."+index).toList();
            default -> List.of(firstSource,source);
        };
        UUID priorId="WRONG_CHECKOUT".equals(corruption) ? UUID.randomUUID() : previous.checkoutId();
        if ("DUPLICATE".equals(corruption) || "OVERSIZED".equals(corruption))
            assertThatThrownBy(() -> semanticPrepare(priorId,ids,"NEW_PURCHASE_INTENT",false))
                    .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        else assertReason(() -> checkout.prepare(semanticPrepare(priorId,ids,"NEW_PURCHASE_INTENT",false)),"CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void newPurchaseCannotResurrectDeliveryPhoneFromConsumedOrder() throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg");String firstSource=source;
        claim("اه عجبني هذا صيفطو ليا");
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(firstSource,source),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_PHONE_NOT_PROVIDED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void delayedOldCustomerActCannotBecomeANewPurchaseAfterConsumption() throws Exception {
        var previous=consumePrevious();claim("Nouvelle commande; téléphone "+PHONE);
        jdbc.update("UPDATE conversation_messages SET occurred_at=NOW()-INTERVAL '10 minutes' WHERE provider_message_id=?",source);
        assertThat(checkout.context(contextRequest()).purchaseEvidence()).isNull();
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);
    }
    @Test void legacyNewOrderWordsCannotAuthorizeADelayedPreConsumptionCustomerAct() {
        var previous=consumePrevious();claim("Nouvelle commande; téléphone "+PHONE);
        jdbc.update("UPDATE conversation_messages SET occurred_at=NOW()-INTERVAL '10 minutes' WHERE provider_message_id=?",source);
        var current=checkout.context(contextRequest());
        assertThat(current.status()).isEqualTo("NONE");assertThat(current.purchaseEvidence()).isNull();
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")),"CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void newerPersistedCorrectionInvalidatesPreviouslyReadPurchaseEvidence() throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var proposal=semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        addSource("لا صبر بغيت نبدل المنتوج",UUID.randomUUID());
        assertReason(() -> checkout.prepare(proposal),"CHECKOUT_SOURCE_SUPERSEDED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void sameSourceSemanticPrepareRetriesReturnOneCheckoutAndNoAdditionalOrder() throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var proposal=semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        var first=checkout.prepare(proposal);
        for(int attempt=0;attempt<3;attempt++) {
            var duplicate=checkout.prepare(proposal);
            assertThat(duplicate.checkoutId()).isEqualTo(first.checkoutId());
            assertThat(duplicate.summaryRequestId()).isEqualTo(first.summaryRequestId());
            assertThat(duplicate.summary()).isEqualTo(first.summary());
            assertThat(duplicate.orderCommand().idempotencyKey()).isEqualTo(first.orderCommand().idempotencyKey());
        }
        assertStoredCheckout(first);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void concurrentSameSourcePrepareSerializesToOnePendingCheckout() throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var proposal=semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        CountDownLatch start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(() -> { start.await();return checkout.prepare(proposal); });
            var second=executor.submit(() -> { start.await();return checkout.prepare(proposal); });
            start.countDown();
            var quote=first.get(10,TimeUnit.SECONDS);
            assertThat(second.get(10,TimeUnit.SECONDS).checkoutId()).isEqualTo(quote.checkoutId());
            assertStoredCheckout(quote);
        }
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void legacyPostConsumptionPrepareRetriesKeepOnePendingSuccessorCheckout() {
        consumePrevious();claim("Nouvelle commande; téléphone "+PHONE);
        var proposal=prepare(PHONE,"Rabat","Synthetic address");
        var first=checkout.prepare(proposal);
        for(int attempt=0;attempt<3;attempt++) {
            var duplicate=checkout.prepare(proposal);
            assertThat(duplicate.checkoutId()).isEqualTo(first.checkoutId());
            assertThat(duplicate.summaryRequestId()).isEqualTo(first.summaryRequestId());
            assertThat(duplicate.summary()).isEqualTo(first.summary());
            assertThat(duplicate.orderCommand().idempotencyKey()).isEqualTo(first.orderCommand().idempotencyKey());
        }
        assertStoredCheckout(first);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @Test void concurrentLegacyPostConsumptionPrepareSerializesToOneSuccessorCheckout() throws Exception {
        consumePrevious();claim("Nouvelle commande; téléphone "+PHONE);
        var proposal=prepare(PHONE,"Rabat","Synthetic address");
        CountDownLatch start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(() -> { start.await();return checkout.prepare(proposal); });
            var second=executor.submit(() -> { start.await();return checkout.prepare(proposal); });
            start.countDown();
            var quote=first.get(10,TimeUnit.SECONDS);
            assertThat(second.get(10,TimeUnit.SECONDS).checkoutId()).isEqualTo(quote.checkoutId());
            assertStoredCheckout(quote);
        }
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void changedLegacySameSourcePayloadCannotReplaceTheSuccessorQuote() {
        consumePrevious();claim("Nouvelle commande; téléphone "+PHONE);
        var second=checkout.prepare(prepare(PHONE,"Rabat","Synthetic address"));
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat","Different synthetic address")),"CHECKOUT_REVIEW_CHANGED");
        assertStoredCheckout(second);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @ParameterizedTest @ValueSource(strings={"LEGACY","SEMANTIC"})
    void originatingSuccessorContextCannotDiscardQuoteBeforeSameSourceRetry(String path) throws Exception {
        var previous=consumePrevious();claim("Nouvelle commande; téléphone "+PHONE);
        var proposal="LEGACY".equals(path) ? prepare(PHONE,"Rabat","Synthetic address")
                : semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        var second=checkout.prepare(proposal);
        for(int attempt=0;attempt<3;attempt++) {
            var current=checkout.context(contextRequest());
            assertThat(current.checkoutId()).isEqualTo(second.checkoutId());
            assertThat(current.status()).isEqualTo("AWAITING_CONFIRMATION");
            assertThat(current.confirmationEligible()).isFalse();
            assertThat(checkout.prepare(proposal).checkoutId()).isEqualTo(second.checkoutId());
        }
        assertStoredCheckout(second);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @Test void stalePriorCheckoutEvidenceCannotReplacePendingNewPurchase() throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);String purchaseSource=source;
        var second=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(purchaseSource),"NEW_PURCHASE_INTENT",false));
        claim("زيد ليا وحدة أخرى؛ رقم الهاتف "+PHONE);
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(purchaseSource,source),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertStoredCheckout(second);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void differentPayloadCannotTurnASameSourceRetryIntoAReplacementQuote() throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var proposal=semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        var second=checkout.prepare(proposal);
        var body=semanticPrepareBody(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        body.put("shippingAddress","Different synthetic address");
        var changed=mapper.treeToValue(body,CheckoutContextService.PrepareRequest.class);
        assertReason(() -> checkout.prepare(changed),"CHECKOUT_REVIEW_CHANGED");
        assertStoredCheckout(second);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void stockFailureCannotRetireConsumedOrderOrPartiallyPrepareItsSuccessor() throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        jdbc.update("UPDATE products SET stock_quantity=0 WHERE id=?",product);
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),"OUT_OF_STOCK");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isZero();verifyNoInteractions(transport);
    }
    @ParameterizedTest @ValueSource(strings={"STALE_CLAIM","RECONNECTED","HUMAN_TAKEN","FOREIGN_SELLER","FOREIGN_CONVERSATION"})
    void purchaseProposalRetainsClaimConnectionTenantAndConversationFences(String invalidation) throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var body=semanticPrepareBody(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        String reason="CHECKOUT_SOURCE_UNAVAILABLE";
        switch(invalidation) {
            case "STALE_CLAIM" -> jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW()-INTERVAL '6 minutes' WHERE provider_message_id=?",source);
            case "RECONNECTED" -> { jdbc.update("UPDATE seller_integrations SET connection_generation=connection_generation+1 WHERE id=?",integration);reason="CHECKOUT_CONNECTION_CHANGED"; }
            case "HUMAN_TAKEN" -> jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?",conversation);
            case "FOREIGN_SELLER" -> body.put("sellerId",UUID.randomUUID().toString());
            case "FOREIGN_CONVERSATION" -> body.put("conversationId",UUID.randomUUID().toString());
        }
        var proposal=mapper.treeToValue(body,CheckoutContextService.PrepareRequest.class);
        String rejection=reason;
        assertReason(() -> checkout.prepare(proposal),rejection);
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void legacyConsumedDraftUsesItsBoundSentReceiptAsBoundary() throws Exception {
        var previous=consumePrevious();sentOrderReply();
        jdbc.update("UPDATE conversations SET checkout_context=checkout_context-'consumedAt' WHERE id=?",conversation);
        claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        assertThat(checkout.context(contextRequest()).purchaseEvidence().sourceMessageIds()).containsExactly(source);
        var second=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        assertThat(second.checkoutId()).isNotEqualTo(previous.checkoutId());assertThat(count("orders")).isEqualTo(1);
    }
    @Test void legacyConsumedDraftWithoutBoundSentReceiptCannotUseQuoteTimeAsBoundary() throws Exception {
        var previous=consumePrevious();
        jdbc.update("UPDATE conversations SET checkout_context=checkout_context-'consumedAt' WHERE id=?",conversation);
        claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var current=checkout.context(contextRequest());
        assertThat(current.status()).isEqualTo("NONE");assertThat(current.purchaseEvidence()).isNull();
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void unavailableStockNeverCreatesOrderAndDuplicateCartLinesAreCheckedTogether() {
        jdbc.update("UPDATE products SET stock_quantity=0 WHERE id=?",product);
        assertReason(() -> prepared(),"OUT_OF_STOCK");
        jdbc.update("UPDATE products SET stock_quantity=1 WHERE id=?",product);
        var base=prepare(PHONE,"Rabat","Synthetic address");
        assertReason(() -> checkout.prepare(new CheckoutContextService.PrepareRequest(seller,conversation,source,request,
                base.deliveryName(),PHONE,"Rabat","Synthetic address",List.of(base.items().get(0),base.items().get(0)),"fr")),"OUT_OF_STOCK");
        assertNoOrder();
    }
    @Test void productAndQuantityAreBackendOwnedAndPriceChangeRequiresRequote() {
        var base=prepare(PHONE,"Rabat","Synthetic address");
        assertReason(() -> checkout.prepare(new CheckoutContextService.PrepareRequest(seller,conversation,source,request,
                "Synthetic buyer",PHONE,"Rabat","Synthetic address",List.of(new OrderDTOs.OrderItemRequest(UUID.randomUUID(),"invented",1)),"fr")),"INVALID_PRODUCT");
        assertReason(() -> checkout.prepare(new CheckoutContextService.PrepareRequest(seller,conversation,source,request,
                "Synthetic buyer",PHONE,"Rabat","Synthetic address",List.of(new OrderDTOs.OrderItemRequest(product,"invented",100)),"fr")),"INVALID_QUANTITY");
        var context=prepared();assertThat(context.orderCommand().items().get(0).productName()).isEqualTo("Synthetic item");
        assertThat(context.orderCommand().items().get(0).agreedUnitPrice()).isEqualByComparingTo("100.00");
        summarySent(context);claim("oui");approve(context);jdbc.update("UPDATE products SET price=125 WHERE id=?",product);
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"PRICE_CHANGED");assertNoOrder();
        var revised=prepared();assertThat(revised.summary()).contains("125.00");assertThat(revised.status()).isEqualTo("AWAITING_CONFIRMATION");
    }
    @Test void stockLostAfterQuoteRollsBackOrderAndReservationAndDoesNotConsumeDraft() {
        var context=prepared();summarySent(context);claim("oui");approve(context);jdbc.update("UPDATE products SET stock_quantity=0 WHERE id=?",product);
        assertThatThrownBy(() -> orders.createOrder(command(context.checkoutId()))).isInstanceOf(InsufficientStockException.class);
        assertNoOrder();assertThat(checkout.context(contextRequest()).status()).isEqualTo("READY");
    }
    @Test void legitimateDiscountIsQuotedAndCommittedByTheSharedPricingPolicy() {
        var context=checkout.prepare(prepareWithPrice(new BigDecimal("85.00"),2));
        assertThat(context.orderCommand().items().get(0).agreedUnitPrice()).isEqualByComparingTo("85.00");
        assertThat(context.summary()).contains("170.00 MAD");
        assertNoOrder();summarySent(context);claim("je confirme");approve(context);
        var order=orders.createOrder(command(context.checkoutId()));
        assertThat(order.status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(order.subtotalAmount()).isEqualByComparingTo("200.00");
        assertThat(order.discountAmount()).isEqualByComparingTo("30.00");
        assertThat(order.totalAmount()).isEqualByComparingTo("170.00");
        assertThat(order.items().get(0).unitPrice()).isEqualByComparingTo("100.00");
        assertThat(order.items().get(0).agreedUnitPrice()).isEqualByComparingTo("85.00");
        assertThat(stock()).isEqualTo(18);
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);
        claim("oui");approve(context);assertThat(orders.createOrder(command(context.checkoutId())).id()).isEqualTo(order.id());
        assertThat(stock()).isEqualTo(18);assertThat(count("seller_order_notifications")).isEqualTo(1);
    }
    @Test void excessiveDiscountCannotProduceARecapOrMutateStock() {
        assertThatThrownBy(() -> checkout.prepare(prepareWithPrice(new BigDecimal("84.99"),1)))
                .isInstanceOf(DiscountNotAllowedException.class);
        assertThat(stock()).isEqualTo(20);assertNoOrder();
        assertThat(jdbc.queryForObject("SELECT checkout_context FROM conversations WHERE id=?",String.class,conversation)).isNull();
    }
    @Test void catalogPriceSnapshotRequiresRequoteEvenIfNewBasePriceEqualsTheDiscountedPrice() {
        var context=checkout.prepare(prepareWithPrice(new BigDecimal("85.00"),1));summarySent(context);claim("oui");approve(context);
        jdbc.update("UPDATE products SET price=85 WHERE id=?",product);
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"PRICE_CHANGED");assertNoOrder();
        assertThat(stock()).isEqualTo(20);
    }
    @Test void legacyDraftWithoutCatalogSnapshotStillConfirmsAndEnforcesPriceChangeBarrier() {
        var context=prepared();
        jdbc.update("UPDATE conversations SET checkout_context=checkout_context-'catalogPrices' WHERE id=?",conversation);
        summarySent(context);claim("oui");approve(context);
        jdbc.update("UPDATE products SET price=105 WHERE id=?",product);
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"PRICE_CHANGED");assertNoOrder();
        jdbc.update("UPDATE products SET price=100 WHERE id=?",product);
        assertThat(orders.createOrder(command(context.checkoutId())).status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(stock()).isEqualTo(19);assertThat(count("seller_order_notifications")).isEqualTo(1);
    }
    @Test void repeatedDiscountedProductLinesDecrementOneAggregateAndPreserveLineTotals() {
        var base=prepare(PHONE,"Rabat","Synthetic address");
        var context=checkout.prepare(new CheckoutContextService.PrepareRequest(seller,conversation,source,request,
                base.deliveryName(),PHONE,"Rabat","Synthetic address",List.of(
                        new OrderDTOs.OrderItemRequest(product,"Ignored",2,new BigDecimal("90.00")),
                        new OrderDTOs.OrderItemRequest(product,"Ignored",3,new BigDecimal("85.00"))),"fr"));
        assertThat(context.summary()).contains("435.00 MAD");summarySent(context);claim("oui");approve(context);
        var order=orders.createOrder(command(context.checkoutId()));
        assertThat(order.items()).hasSize(2);assertThat(order.totalAmount()).isEqualByComparingTo("435.00");
        assertThat(order.subtotalAmount()).isEqualByComparingTo("500.00");
        assertThat(order.discountAmount()).isEqualByComparingTo("65.00");
        assertThat(stock()).isEqualTo(15);assertThat(count("seller_order_notifications")).isEqualTo(1);
    }
    @Test void providerNotificationFailureCannotRollbackConfirmedCheckout() {
        var context=prepared();summarySent(context);claim("oui");approve(context);var order=orders.createOrder(command(context.checkoutId()));
        when(transport.sendTextMessageOnce(any(),anyString(),anyString(),anyString())).thenThrow(new org.springframework.web.client.ResourceAccessException("synthetic timeout"));
        notifications.dispatch(seller,order.id());notifications.dispatch(seller,order.id());
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?",String.class,order.id())).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT status FROM seller_order_notifications WHERE order_id=?",String.class,order.id())).isEqualTo("FAILED");
        verify(transport,times(1)).sendTextMessageOnce(any(),anyString(),anyString(),anyString());
    }
    @Test void selfNumberProtectionRemainsSkippedWithOrderCommitted() {
        var context=prepared();summarySent(context);claim("oui");approve(context);var order=orders.createOrder(command(context.checkoutId()));
        when(transport.getConnectedSenderNumber(any(),anyString())).thenReturn(Optional.of(PERSONAL));
        notifications.dispatch(seller,order.id());
        assertThat(jdbc.queryForObject("SELECT reason FROM seller_order_notifications WHERE order_id=?",String.class,order.id())).isEqualTo("SELF_NUMBER");
        verify(transport,never()).sendTextMessageOnce(any(),anyString(),anyString(),anyString());
        assertThat(count("orders")).isEqualTo(1);
    }
    @Test void rollbackCannotCommitOrderConsumeDraftOrNotify() {
        var context=prepared();summarySent(context);claim("oui");approve(context);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            orders.createOrder(command(context.checkoutId()));tx.setRollbackOnly();
        });
        assertNoOrder();assertThat(stock()).isEqualTo(20);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("READY");
    }
    @Test void claimedConfirmationCannotIgnoreNewerPersistedCorrection() {
        var context=prepared();summarySent(context);claim("oui");approve(context);addSource("je change la quantité",UUID.randomUUID());
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_SOURCE_SUPERSEDED");assertNoOrder();
    }
    @Test void foreignSellerForgedSourceAndRequestAreRejected() {
        var context=prepared();summarySent(context);claim("oui");
        var req=command(context.checkoutId());
        assertReason(() -> orders.createOrder(new OrderDTOs.CreateOrderRequest(seller,conversation,req.idempotencyKey(),
                req.deliveryName(),req.deliveryPhone(),null,"Rabat","Synthetic address",null,null,null,null,req.items(),"AI",
                context.checkoutId(),"mid.forged",request)),"CHECKOUT_SOURCE_UNAVAILABLE");
        assertThat(checkout.context(new CheckoutContextService.ContextRequest(UUID.randomUUID(),conversation,source,request)).status()).isEqualTo("NONE");
        assertThat(checkout.context(new CheckoutContextService.ContextRequest(seller,conversation,source,UUID.randomUUID())).status()).isEqualTo("NONE");
        assertNoOrder();
    }
    @Test void staleClaimConnectionReplacementAndFutureSourceRejectCheckout() {
        var context=prepared();summarySent(context);claim("oui");approve(context);
        jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW()-INTERVAL '6 minutes' WHERE ai_request_id=?",request);
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_SOURCE_UNAVAILABLE");
        jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW(),occurred_at=NOW()+INTERVAL '1 hour' WHERE ai_request_id=?",request);
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_SOURCE_UNAVAILABLE");
        jdbc.update("UPDATE conversation_messages SET occurred_at=NOW() WHERE ai_request_id=?",request);
        jdbc.update("UPDATE seller_integrations SET connection_generation=connection_generation+1 WHERE id=?",integration);
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_CONNECTION_CHANGED");assertNoOrder();
    }
    @Test void humanTakeoverInvalidatesQuoteAndCannotReviveItsPhoneAfterReturnToAi() {
        var context=prepared();summarySent(context);claim("oui");approve(context);turns.cancelPending(seller,conversation);
        jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?",conversation);
        assertReason(() -> orders.createOrder(command(context.checkoutId())),"CHECKOUT_SOURCE_UNAVAILABLE");
        jdbc.update("UPDATE conversations SET status='AI_HANDLING' WHERE id=?",conversation);claim("oui");
        assertThat(checkout.context(contextRequest()).reason()).isEqualTo("CHECKOUT_CANCELLED");
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")),"CHECKOUT_PURCHASE_INTENT_REQUIRED");
        claim("Je veux acheter Synthetic item; téléphone "+PHONE);
        assertThat(prepared().status()).isEqualTo("AWAITING_CONFIRMATION");assertNoOrder();
    }
    @Test void oversizedSummaryCannotBeTruncatedIntoUnconfirmableCheckout() {
        String address="Synthetic "+"界".repeat(600);
        assertReason(() -> checkout.prepare(prepare(PHONE,"Rabat",address)),"CHECKOUT_SUMMARY_TOO_LONG");assertNoOrder();
    }
    @Test void concurrentSameConfirmedDraftCommitsOneOrderAndOneStockDecrement() throws Exception {
        var context=prepared();summarySent(context);claim("oui");approve(context);var req=command(context.checkoutId());
        CountDownLatch start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(() -> { start.await();return orders.createOrder(req); });
            var second=executor.submit(() -> { start.await();return orders.createOrder(req); });
            start.countDown();assertThat(first.get(10,TimeUnit.SECONDS).id()).isEqualTo(second.get(10,TimeUnit.SECONDS).id());
        }
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"HUMAN_TAKEN","RESOLVED","REQUIRES_ATTENTION"})
    void whatsAppAiOrderRejectsIneligibleConversationBeforeAnyBusinessWrite(String status) {
        asWhatsApp(status);
        assertReason(() -> orders.createOrder(whatsAppCommand()),"CHECKOUT_STATE_CHANGED");
        assertNoOrder();assertThat(stock()).isEqualTo(20);
    }
    @ParameterizedTest @ValueSource(strings={"HUMAN_TAKEN","RESOLVED"})
    void whatsAppCommittedDuplicateSurvivesTakeoverWithoutAnotherStockOrNotificationEffect(String status) {
        asWhatsApp("AI_HANDLING");var command=whatsAppCommand();var first=orders.createOrder(command);
        jdbc.update("UPDATE conversations SET status=? WHERE id=?",status,conversation);
        var duplicate=orders.createOrder(command);
        assertThat(duplicate.id()).isEqualTo(first.id());assertThat(duplicate.duplicate()).isTrue();
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @ParameterizedTest @ValueSource(strings={"HUMAN_TAKEN","RESOLVED"})
    @SuppressWarnings("unchecked") void concurrentWhatsAppTakeoverOrResolveWinsBeforeTheAiBusinessCommit(String status) throws Exception {
        asWhatsApp("AI_HANDLING");var command=whatsAppCommand();
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class),anyList())).thenReturn(1L);
        try(var executor=Executors.newSingleThreadExecutor()) {
            var pending=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<OrderDTOs.OrderResponse>>();
            new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
                jdbc.queryForObject("SELECT id FROM conversations WHERE seller_id=? AND id=? FOR UPDATE",UUID.class,seller,conversation);
                if ("HUMAN_TAKEN".equals(status)) conversationService.takeover(seller,conversation);
                else conversationService.resolve(seller,conversation);
                pending.set(executor.submit(() -> orders.createOrder(command)));
                // The order's initial ordinary SELECT sees the preceding committed AI state;
                // its commit boundary must wait on this real PostgreSQL row lock.
                assertThat(awaitConversationLockWait()).isTrue();
            });
            assertThatThrownBy(() -> pending.get().get(10,TimeUnit.SECONDS))
                    .isInstanceOfSatisfying(java.util.concurrent.ExecutionException.class,error ->
                            assertThat(error.getCause()).isInstanceOfSatisfying(ResponseStatusException.class,rejection ->
                                    assertThat(rejection.getReason()).isEqualTo("CHECKOUT_STATE_CHANGED")));
        }
        assertNoOrder();assertThat(stock()).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?",String.class,conversation)).isEqualTo(status);
    }

    private boolean awaitConversationLockWait() {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime()<deadline) {
            // PostgreSQL may reuse a statistics snapshot inside this held transaction.
            jdbc.execute("SELECT pg_stat_clear_snapshot()");
            Boolean waiting=jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE '%conversations%')",Boolean.class);
            if (Boolean.TRUE.equals(waiting)) return true;
            try { Thread.sleep(20); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt();return false; }
        }
        return false;
    }
    private void asWhatsApp(String status) {
        // This fixture changes its synthetic lane; remove the IG-only seed source
        // before changing the composite provider-history owner key.
        jdbc.update("DELETE FROM conversation_messages WHERE seller_id=? AND conversation_id=?",seller,conversation);
        jdbc.update("UPDATE conversations SET channel='WHATSAPP',customer_phone=?,integration_id=NULL,provider_external_id=NULL,status=? WHERE id=?",
                "212612345678",status,conversation);
    }
    private OrderDTOs.CreateOrderRequest whatsAppCommand() {
        return new OrderDTOs.CreateOrderRequest(seller,conversation,"synthetic-wa-"+conversation,"Synthetic buyer",PHONE,null,
                "Rabat","Synthetic address",null,null,null,null,List.of(new OrderDTOs.OrderItemRequest(product,"Synthetic item",1)),"AI");
    }

    private void claim(String text) { request=UUID.randomUUID();source=addSource(text,request); }
    private String addSource(String text,UUID id) {
        String message="mid.synthetic."+UUID.randomUUID();
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,created_at,source_kind,source_subtype,attachment_count,ai_processing_status,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'CUSTOMER',?,NOW(),NOW(),'SUPPORTED_TEXT','TEXT',0,'GENERATING',?,NOW())
                """,seller,conversation,integration,message,text,id);return message;
    }
    private CheckoutContextService.ContextResponse review(CheckoutContextService.ContextResponse quote, CheckoutContextService.Decision decision) {
        return checkout.review(new CheckoutContextService.ReviewRequest(seller,conversation,source,request,
                quote.checkoutId(),quote.summaryRequestId(),decision));
    }
    private void approve(CheckoutContextService.ContextResponse quote) {
        review(quote,new CheckoutContextService.Decision("CONFIRM_ORDER",true,false,false));
    }
    private CheckoutContextService.ContextRequest contextRequest() { return new CheckoutContextService.ContextRequest(seller,conversation,source,request); }
    private CheckoutContextService.PrepareRequest prepare(String phone,String city,String address) {
        return new CheckoutContextService.PrepareRequest(seller,conversation,source,request,"Synthetic buyer",phone,city,address,
                List.of(new OrderDTOs.OrderItemRequest(product,"Model invented name",1)),"fr");
    }
    private CheckoutContextService.PrepareRequest prepareWithPrice(BigDecimal price,int quantity) {
        return new CheckoutContextService.PrepareRequest(seller,conversation,source,request,"Synthetic buyer",PHONE,"Rabat","Synthetic address",
                List.of(new OrderDTOs.OrderItemRequest(product,"Untrusted model name",quantity,price)),"fr");
    }
    private CheckoutContextService.PrepareRequest semanticPrepare(UUID previousCheckoutId,List<String> sourceMessageIds,
            String intent,boolean ambiguous) throws Exception {
        var body=semanticPrepareBody(previousCheckoutId,sourceMessageIds,intent,ambiguous);
        // Baseline ignores new optional wire fields; failures must demonstrate the business rejection.
        return mapper.copy().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .treeToValue(body,CheckoutContextService.PrepareRequest.class);
    }
    private com.fasterxml.jackson.databind.node.ObjectNode semanticPrepareBody(UUID previousCheckoutId,List<String> sourceMessageIds,
            String intent,boolean ambiguous) {
        var body=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(prepare(PHONE,"Rabat","Synthetic address"));
        body.putObject("purchaseIntent").put("intent",intent).put("ambiguous",ambiguous);
        var evidence=body.putObject("purchaseEvidence").put("previousCheckoutId",previousCheckoutId.toString());
        var ids=evidence.putArray("sourceMessageIds");sourceMessageIds.forEach(ids::add);
        return body;
    }
    private CheckoutContextService.ContextResponse consumePrevious() {
        var previous=prepared();summarySent(previous);claim("اه");approve(previous);
        orders.createOrder(command(previous.checkoutId()));return previous;
    }
    private void assertStoredCheckout(CheckoutContextService.ContextResponse expected) {
        assertThat(jdbc.queryForObject("SELECT checkout_context->>'checkoutId' FROM conversations WHERE id=?",String.class,conversation))
                .isEqualTo(expected.checkoutId().toString());
    }
    private void sentOrderReply() {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,created_at,delivery_status,source_message_id,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'AI','Synthetic order receipt',NOW(),NOW(),'SENT',?,?,NOW())
                """,seller,conversation,integration,"mid.receipt."+UUID.randomUUID(),source,request);
    }
    private CheckoutContextService.ContextResponse prepared() { return checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")); }
    private void summarySent(CheckoutContextService.ContextResponse context) {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,delivery_status,source_message_id,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'AI',?,NOW()-INTERVAL '1 second','SENT',?,?,NOW()-INTERVAL '1 second')
                """,seller,conversation,integration,"mid.summary."+UUID.randomUUID(),context.summary(),source,request);
    }
    private OrderDTOs.CreateOrderRequest command(UUID checkoutId) {
        return new OrderDTOs.CreateOrderRequest(seller,conversation,"model-key-"+UUID.randomUUID(),"Model ignored recipient",
                "0699999999",null,"Model ignored city","Model ignored address",null,null,null,null,
                List.of(new OrderDTOs.OrderItemRequest(product,"Model ignored name",50,BigDecimal.ONE)),"AI",checkoutId,source,request);
    }
    private int count(String table) { return jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE seller_id=?",Integer.class,seller); }
    private int stock() { return jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id=?",Integer.class,product); }
    private void assertNoOrder() { assertThat(count("orders")).isZero();assertThat(count("seller_order_notifications")).isZero();verifyNoInteractions(transport); }
    private static void assertReason(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,String reason) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,error -> assertThat(error.getReason()).isEqualTo(reason));
    }
}
