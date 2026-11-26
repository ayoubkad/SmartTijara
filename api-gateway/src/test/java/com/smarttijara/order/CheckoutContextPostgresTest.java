package com.smarttijara.order;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.smarttijara.conversation.ConversationAiTurnService;
import com.smarttijara.conversation.AiReplyMetadata;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.InstagramMessagingGateway;
import com.smarttijara.instagram.InstagramProperties;
import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.time.Clock;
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
import org.junit.jupiter.params.provider.CsvSource;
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
    @Autowired WhatsAppPurchaseService whatsAppPurchases;
    @Autowired SellerOrderNotificationService notifications;
    @Autowired ConversationAiTurnService turns;
    @Autowired ConversationRepository conversationRepository;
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
    @ParameterizedTest @ValueSource(strings={"0612345678","212612345678","+212 612 345 678","06 12-34-56-78"})
    void sequentialPurchaseReusesOnlyThePersistedConfirmedDeliveryPhone(String phone) throws Exception {
        var previous=consumePrevious();
        var oldOrder=jdbc.queryForMap("SELECT * FROM orders WHERE seller_id=?",seller);
        claim("Je veux acheter une nouvelle commande de Synthetic item");
        var body=semanticPrepareBody(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        body.put("deliveryPhone",phone);
        var proposal=mapper.treeToValue(body,CheckoutContextService.PrepareRequest.class);
        var next=checkout.prepare(proposal);
        assertThat(next.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(next.checkoutId()).isNotEqualTo(previous.checkoutId());
        assertThat(next.orderCommand().deliveryPhone()).isEqualTo("212612345678");
        assertThat(next.summary()).contains("••••5678");assertThat(next.confirmationEligible()).isFalse();
        for(int attempt=0;attempt<2;attempt++) {
            assertThat(checkout.prepare(proposal).checkoutId()).isEqualTo(next.checkoutId());
            assertThat(checkout.context(contextRequest()).checkoutId()).isEqualTo(next.checkoutId());
        }
        assertReason(() -> orders.createOrder(command(next.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertThat(jdbc.queryForMap("SELECT * FROM orders WHERE seller_id=?",seller)).isEqualTo(oldOrder);
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @Test void secondAndThirdPurchasesReuseVerifiedPhoneButEachRequireNewSummaryAndConfirmation() throws Exception {
        var previous=consumePrevious();
        var oldOrder=jdbc.queryForMap("SELECT * FROM orders WHERE seller_id=?",seller);
        for(int purchase=2;purchase<=3;purchase++) {
            claim("Je veux acheter une nouvelle commande de Synthetic item");
            var next=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
            assertThat(next.checkoutId()).isNotEqualTo(previous.checkoutId());
            assertThat(next.summaryRequestId()).isNotEqualTo(previous.summaryRequestId());
            assertThat(next.orderCommand().deliveryPhone()).isEqualTo("212612345678");
            assertReason(() -> orders.createOrder(command(next.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
            summarySent(next);claim("اه");approve(next);
            var confirmed=orders.createOrder(command(next.checkoutId()));
            assertThat(confirmed.deliveryPhone()).isEqualTo("212612345678");
            assertThat(orders.createOrder(command(next.checkoutId())).id()).isEqualTo(confirmed.id());
            assertThat(count("orders")).isEqualTo(purchase);
            assertThat(count("seller_order_notifications")).isEqualTo(purchase);
            assertThat(stock()).isEqualTo(20-purchase);previous=next;
        }
        assertThat(jdbc.queryForMap("SELECT * FROM orders WHERE id=?",oldOrder.get("id"))).isEqualTo(oldOrder);
        assertThat(jdbc.queryForObject("SELECT customer_phone FROM conversations WHERE id=?",String.class,conversation)).isNull();
        verifyNoInteractions(transport);
    }
    @Test void currentPurchaseCanReplaceVerifiedPhoneAndSubsequentReuseUsesTheNewConfirmedPhone() throws Exception {
        var previous=consumePrevious();
        var oldOrder=jdbc.queryForMap("SELECT * FROM orders WHERE seller_id=?",seller);
        claim("Je veux acheter une nouvelle commande; mon nouveau numéro est 0698765432");
        var body=semanticPrepareBody(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        body.put("deliveryPhone","0698765432");
        var next=checkout.prepare(mapper.treeToValue(body,CheckoutContextService.PrepareRequest.class));
        assertThat(next.orderCommand().deliveryPhone()).isEqualTo("212698765432");
        summarySent(next);claim("اه");approve(next);orders.createOrder(command(next.checkoutId()));
        claim("Je veux acheter une nouvelle commande de Synthetic item");
        assertReason(() -> checkout.prepare(semanticPrepare(next.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_PHONE_NOT_PROVIDED");
        var thirdBody=semanticPrepareBody(next.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        thirdBody.put("deliveryPhone","+212 698 765 432");
        var third=checkout.prepare(mapper.treeToValue(thirdBody,CheckoutContextService.PrepareRequest.class));
        assertThat(third.orderCommand().deliveryPhone()).isEqualTo("212698765432");
        assertThat(third.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(jdbc.queryForMap("SELECT * FROM orders WHERE id=?",oldOrder.get("id"))).isEqualTo(oldOrder);
        assertThat(count("orders")).isEqualTo(2);assertThat(stock()).isEqualTo(18);
    }
    @Test void replacementNumberInCurrentPurchaseCannotFallBackToTheOlderConfirmedPhone() throws Exception {
        var previous=consumePrevious();claim("Je veux acheter une nouvelle commande; mon nouveau numéro est 0698765432");
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_PHONE_NOT_PROVIDED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"Change mon numéro","Do not use my old phone","بدل نمرتي"})
    void explicitPhoneInvalidationWithoutNewDigitsPreventsConfirmedPhoneReuse(String correction) throws Exception {
        var previous=consumePrevious();claim("Je veux acheter une nouvelle commande de Synthetic item. "+correction);
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_PHONE_NOT_PROVIDED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"Nouvelle commande, même numéro","Change le produit, garde le même numéro",
            "My phone number has not changed","غير المنتج وخلي نفس الرقم","Je veux acheter un nouveau téléphone",
            "Nouvelle commande sans changer mon numéro","Another order without changing my phone number","Don’t change my phone number"})
    void sameNumberStatementWithoutDigitsCanReuseVerifiedPhoneForNewPurchase(String text) throws Exception {
        var previous=consumePrevious();claim(text);
        var next=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        assertThat(next.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(next.orderCommand().deliveryPhone()).isEqualTo("212612345678");
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void retiredSuccessorQuoteCannotImplicitlyRevivePreviouslyReusedPhone() throws Exception {
        var previous=consumePrevious();claim("Je veux acheter une nouvelle commande de Synthetic item");
        var next=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        summarySent(next);claim("Change le produit");
        assertThat(review(next,new CheckoutContextService.Decision("MODIFY_ORDER",false,true,false)).reason()).isEqualTo("CHECKOUT_NOT_READY");
        assertReason(() -> prepared(),"CHECKOUT_PHONE_NOT_PROVIDED");
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @Test void unrelatedHistoricalPhoneCannotBeReusedEvenWhenAnotherPhoneWasConfirmed() throws Exception {
        claim("Mon téléphone historique était 0698765432");
        claim("Je veux acheter Synthetic item; téléphone "+PHONE);
        var previous=consumePrevious();claim("Je veux acheter une nouvelle commande de Synthetic item");
        var body=semanticPrepareBody(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        body.put("deliveryPhone","0698765432");
        var proposal=mapper.treeToValue(body,CheckoutContextService.PrepareRequest.class);
        assertReason(() -> checkout.prepare(proposal),"CHECKOUT_PHONE_NOT_PROVIDED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"CANCELLED","SHIPPED","DELIVERED"})
    void phoneReuseRequiresAnOrderThatIsStillConfirmed(String status) throws Exception {
        var previous=consumePrevious();jdbc.update("UPDATE orders SET status=? WHERE seller_id=?",status,seller);
        claim("Je veux acheter une nouvelle commande de Synthetic item");
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_PHONE_NOT_PROVIDED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"FOREIGN_SELLER","FOREIGN_CONVERSATION"})
    void pendingSuccessorCannotReusePhoneFromAForeignConfirmedOrder(String scope) throws Exception {
        var previous=consumePrevious();var foreign=foreignConfirmedPhoneOrder("FOREIGN_SELLER".equals(scope));
        try {
            claim("Je veux acheter une nouvelle commande de Synthetic item");
            var next=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
            jdbc.update("UPDATE conversations SET checkout_context=jsonb_set(checkout_context,'{purchaseEvidence,previousCheckoutId}',to_jsonb(?::uuid)) WHERE id=?",
                    foreign.checkoutId(),conversation);
            assertReason(() -> prepared(),"CHECKOUT_PHONE_NOT_PROVIDED");
            assertStoredCheckout(next);assertThat(stock()).isEqualTo(19);
            assertThat(count("seller_order_notifications")).isEqualTo(1);verifyNoInteractions(transport);
        } finally { deleteForeignPhoneOrder(foreign); }
        assertThat(count("orders")).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"WRONG_KEY","WRONG_PHONE","CANCELLED","DELETED","WRONG_INTEGRATION","WRONG_GENERATION"})
    void pendingSuccessorRechecksTheAuthoritativeOrderAndItsIntegrationForPhoneReuse(String invalidation) throws Exception {
        var previous=consumePrevious();claim("Je veux acheter une nouvelle commande de Synthetic item");
        var next=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        switch(invalidation) {
            case "WRONG_KEY" -> jdbc.update("UPDATE orders SET idempotency_key='checkout:unbound' WHERE seller_id=?",seller);
            case "WRONG_PHONE" -> jdbc.update("UPDATE orders SET delivery_phone='212698765432' WHERE seller_id=?",seller);
            case "CANCELLED" -> jdbc.update("UPDATE orders SET status='CANCELLED' WHERE seller_id=?",seller);
            case "DELETED" -> jdbc.update("DELETE FROM orders WHERE seller_id=?",seller);
            case "WRONG_INTEGRATION" -> jdbc.update("UPDATE conversations SET checkout_context=jsonb_set(checkout_context,'{integrationId}',to_jsonb(?::uuid)) WHERE id=?",UUID.randomUUID(),conversation);
            case "WRONG_GENERATION" -> jdbc.update("UPDATE conversations SET checkout_context=jsonb_set(checkout_context,'{generation}',to_jsonb((checkout_context->>'generation')::bigint+1)) WHERE id=?",conversation);
        }
        assertReason(() -> prepared(),"CHECKOUT_PHONE_NOT_PROVIDED");
        assertStoredCheckout(next);assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @ParameterizedTest @ValueSource(strings={"صفي عجبني هاد قفطان صفطو ليا", "صافي عجبني هذا القفطان الأخضر صفطو ليا"})
    void explicitDarijaDeliveryRequestStartsIntakeWithoutAuthorizingAnOrder(String purchase) {
        claim(purchase);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("NONE");
        claim("Synthetic buyer؛ رقم الهاتف "+PHONE+"؛ الرباط؛ Synthetic address");
        var quote=prepared();
        assertThat(quote.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(quote.orderCommand().deliveryPhone()).isEqualTo("212612345678");
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();
        summarySent(quote);claim("اه");approve(quote);
        assertThat(orders.createOrder(command(quote.checkoutId())).status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"صفي عجبني هاد قفطان", "صفي عجبني هاد قفطان ما صفطو ليا",
            "لا صفي عجبني هاد قفطان صفطو ليا", "صفي عجبني هاد قفطان صفطو ليا ماشي دابا"})
    void productAppreciationOrQualifiedDarijaRequestDoesNotStartAnIntake(String text) {
        claim(text);checkout.context(contextRequest());
        claim("رقم الهاتف "+PHONE);
        assertReason(() -> prepared(),"CHECKOUT_PURCHASE_INTENT_REQUIRED");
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
    @ParameterizedTest @ValueSource(strings={"ahe", "ahe, kan2aked nafs talaba bla taghyir", "نعم أؤكد نفس الطلب بلا تغيير",
            "Je confirme la même commande sans modification", "Confirm the same order without changes", "ahe, je confirme sans changement"})
    void freshConfirmationAfterUnclearReviewsSameValidCanonicalSummary(String confirmation) {
        var quote=prepared();summarySent(quote);claim("Synthetic commercial question");
        var unclear=review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
        assertThat(unclear.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(unclear.checkoutId()).isEqualTo(quote.checkoutId());
        assertThat(unclear.confirmationEligible()).isFalse();
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();
        claim(confirmation);
        var candidate=checkout.context(contextRequest());
        assertThat(candidate.checkoutId()).isEqualTo(quote.checkoutId());
        assertThat(candidate.summaryRequestId()).isEqualTo(quote.summaryRequestId());
        assertThat(candidate.summary()).isEqualTo(quote.summary());
        assertThat(candidate.confirmationEligible()).isTrue();
        assertThat(candidate.status()).isEqualTo("AWAITING_CONFIRMATION");
        approve(quote);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("READY");
        var first=orders.createOrder(command(quote.checkoutId()));
        assertThat(orders.createOrder(command(quote.checkoutId())).id()).isEqualTo(first.id());
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @Test void repeatedUnclearReviewsNeverAuthorizeButAllowFreshIndependentConfirmation() {
        var quote=prepared();summarySent(quote);
        for (int turn=0;turn<3;turn++) {
            claim("Synthetic ambiguous clarification "+turn);
            assertThat(checkout.context(contextRequest()).confirmationEligible()).isTrue();
            review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
            assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
            assertNoOrder();
        }
        claim("Synthetic clear independent approval");approve(quote);
        assertThat(orders.createOrder(command(quote.checkoutId())).status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void unclearReviewedSourceCannotBeReclassifiedIntoApprovalWithoutFreshMessage() {
        var quote=prepared();summarySent(quote);claim("Synthetic ambiguous response");
        review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
        assertThat(checkout.context(contextRequest()).confirmationEligible()).isFalse();
        assertReason(() -> approve(quote),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"before", "same", "after"})
    void unclearRecoveryRequiresEventChronologyNotJustLaterInsertion(String chronology) {
        var quote=prepared();summarySent(quote);
        var boundary=java.time.Instant.now().minusSeconds(2);
        jdbc.update("UPDATE conversation_messages SET occurred_at=?,created_at=?,ai_updated_at=? WHERE conversation_id=? AND role='AI'",
                java.sql.Timestamp.from(boundary.minusSeconds(1)),java.sql.Timestamp.from(boundary.minusSeconds(1)),
                java.sql.Timestamp.from(boundary.minusSeconds(1)),conversation);
        claim("Synthetic ambiguous response");
        jdbc.update("UPDATE conversation_messages SET occurred_at=? WHERE provider_message_id=?",
                java.sql.Timestamp.from(boundary),source);
        review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
        claim("Synthetic delayed clear approval");
        var occurred=switch(chronology) {
            case "before" -> boundary.minusMillis(1);
            case "same" -> boundary;
            case "after" -> boundary.plusMillis(1);
            default -> throw new IllegalArgumentException("Unknown synthetic chronology");
        };
        jdbc.update("UPDATE conversation_messages SET occurred_at=? WHERE provider_message_id=?",
                java.sql.Timestamp.from(occurred),source);
        if (!"after".equals(chronology)) {
            assertThat(checkout.context(contextRequest()).reason()).isEqualTo("CHECKOUT_REVIEW_CHANGED");
            assertReason(() -> approve(quote),"CHECKOUT_REVIEW_CHANGED");
            assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_REVIEW_CHANGED");
            assertNoOrder();assertThat(stock()).isEqualTo(20);
            return;
        }
        assertThat(checkout.context(contextRequest()).confirmationEligible()).isTrue();
        approve(quote);
        assertThat(orders.createOrder(command(quote.checkoutId())).status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
    }
    @ParameterizedTest @ValueSource(strings={"missing", "role", "nonsemantic"})
    void unclearRecoveryRequiresRetainedOwnedSemanticEvidence(String invalidation) {
        var quote=prepared();summarySent(quote);claim("Synthetic ambiguous response");
        review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
        switch(invalidation) {
            case "missing" -> jdbc.update("DELETE FROM conversation_messages WHERE provider_message_id=?",source);
            case "role" -> jdbc.update("UPDATE conversation_messages SET role='HUMAN',source_kind=NULL,source_subtype=NULL,attachment_count=NULL WHERE provider_message_id=?",source);
            case "nonsemantic" -> jdbc.update("UPDATE conversation_messages SET source_kind='UNKNOWN_EVENT' WHERE provider_message_id=?",source);
            default -> throw new IllegalArgumentException("Unknown synthetic evidence invalidation");
        }
        claim("Synthetic new clear approval");
        assertThat(checkout.context(contextRequest()).reason()).isEqualTo("CHECKOUT_REVIEW_CHANGED");
        assertReason(() -> approve(quote),"CHECKOUT_REVIEW_CHANGED");
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_REVIEW_CHANGED");
        assertNoOrder();assertThat(stock()).isEqualTo(20);
    }
    @Test void unreviewedInterveningMessageStillBlocksConfirmationAfterUnclear() {
        var quote=prepared();summarySent(quote);claim("Synthetic ambiguous response");
        review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
        claim("Synthetic unreviewed quantity change");
        claim("Synthetic clear approval");
        assertThat(checkout.context(contextRequest()).reason()).isEqualTo("CHECKOUT_REVIEW_CHANGED");
        assertReason(() -> approve(quote),"CHECKOUT_REVIEW_CHANGED");assertNoOrder();
    }
    @ParameterizedTest @ValueSource(strings={"MODIFY_ORDER","REJECT_ORDER"})
    void explicitChangeOrRefusalAfterUnclearRetiresRecoveryEvidence(String intent) {
        var quote=prepared();summarySent(quote);claim("Synthetic ambiguous response");
        review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
        claim("Synthetic explicit change or refusal");
        var declined=review(quote,new CheckoutContextService.Decision(intent,false,"MODIFY_ORDER".equals(intent),false));
        assertThat(declined.status()).isEqualTo("NONE");
        assertThat(jdbc.queryForObject("SELECT checkout_context->'reviewedSourceIds' FROM conversations WHERE id=?",String.class,conversation))
                .isEqualTo("[]");
        claim("Synthetic clear approval");
        assertThat(checkout.context(contextRequest()).confirmationEligible()).isFalse();
        assertThatThrownBy(() -> approve(quote)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> orders.createOrder(command(quote.checkoutId()))).isInstanceOf(ResponseStatusException.class);
        assertNoOrder();assertThat(stock()).isEqualTo(20);
    }
    @ParameterizedTest @ValueSource(strings={"expired","reconnected","failed_summary","changed_summary","cancelled"})
    void unclearRecoveryCannotReviveInvalidCanonicalCheckout(String invalidation) {
        var quote=prepared();summarySent(quote);claim("Synthetic ambiguous response");
        review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true));
        switch (invalidation) {
            case "expired" -> jdbc.update("UPDATE conversations SET checkout_context=jsonb_set(checkout_context,'{createdAt}',to_jsonb(NOW()-INTERVAL '25 hours')) WHERE id=?",conversation);
            case "reconnected" -> jdbc.update("UPDATE seller_integrations SET connection_generation=connection_generation+1 WHERE id=?",integration);
            case "failed_summary" -> jdbc.update("UPDATE conversation_messages SET delivery_status='FAILED' WHERE role='AI' AND conversation_id=?",conversation);
            case "changed_summary" -> jdbc.update("UPDATE conversation_messages SET content='Synthetic different summary' WHERE role='AI' AND conversation_id=?",conversation);
            case "cancelled" -> jdbc.update("UPDATE conversations SET checkout_context=jsonb_set(checkout_context,'{cancelledAt}',to_jsonb(NOW())) WHERE id=?",conversation);
            default -> throw new IllegalArgumentException("Unknown synthetic invalidation");
        }
        claim("Synthetic clear approval");
        assertThat(checkout.context(contextRequest()).confirmationEligible()).isFalse();
        assertThatThrownBy(() -> approve(quote)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> orders.createOrder(command(quote.checkoutId()))).isInstanceOf(ResponseStatusException.class);
        assertNoOrder();assertThat(stock()).isEqualTo(20);
    }
    @Test void unclearReviewWindowIsBoundedWithoutAuthorizingExcessSources() {
        var quote=prepared();summarySent(quote);claim("Synthetic ambiguous response");
        for (int fragment=1;fragment<201;fragment++) addSource("Synthetic ambiguous fragment "+fragment,request);
        assertReason(() -> review(quote,new CheckoutContextService.Decision("UNCLEAR",false,false,true)),"CHECKOUT_REVIEW_CHANGED");
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();assertThat(stock()).isEqualTo(20);
    }
    @Test void legacyDraftWithoutReviewedSourceIdsRetainsNormalConfirmationBoundary() {
        var quote=prepared();summarySent(quote);
        jdbc.update("UPDATE conversations SET checkout_context=checkout_context-'reviewedSourceIds' WHERE id=?",conversation);
        claim("Synthetic clear independent approval");
        assertThat(checkout.context(contextRequest()).confirmationEligible()).isTrue();
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        approve(quote);
        assertThat(orders.createOrder(command(quote.checkoutId())).status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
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

    @ParameterizedTest @ValueSource(strings={"ACCEPTED","AMBIGUOUS_TIMEOUT"})
    void consumedCheckoutSendsItsAuthoritativeReceiptWithoutRepeatingOrderStockOrSellerNotification(String delivery) {
        var context=checkout.prepare(prepareWithPrice(new BigDecimal("85.00"),2));
        summarySent(context);claim("je confirme");approve(context);
        var create=command(context.checkoutId());
        var order=orders.createOrder(create);
        assertThat(orders.createOrder(create).id()).isEqualTo(order.id());
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("CONSUMED");
        var sender=mock(InstagramMessagingGateway.class);
        var publications=mock(ConversationService.class);
        var properties=new InstagramProperties();properties.setEnabled(true);
        var receipts=new ConversationAiTurnService(jdbc,conversationRepository,publications,sender,redis,
                Clock.systemUTC(),properties,transactionManager);
        String expected="Votre commande #"+order.orderNumber()+" a été enregistrée et confirmée.\nTotal : 170.00 MAD";
        when(sender.sendText(eq(seller),eq(integration),eq(PARTICIPANT),eq(expected),any())).thenAnswer(invocation -> {
            assertThat(count("orders")).isEqualTo(1);
            assertThat(count("seller_order_notifications")).isEqualTo(1);
            assertThat(stock()).isEqualTo(18);
            assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?",String.class,order.id())).isEqualTo("CONFIRMED");
            if ("AMBIGUOUS_TIMEOUT".equals(delivery)) throw new org.springframework.web.client.ResourceAccessException("Synthetic ambiguous acknowledgment");
            return "mid.authoritative.receipt";
        });
        String result=receipts.sendOrderReceipt(seller,conversation,source,request,order.id(),
                "Votre commande #CMD-999999 total 0.01 MAD",AiReplyMetadata.LEGACY);
        assertThat(result).isEqualTo("ACCEPTED".equals(delivery) ? "SENT" : "UNKNOWN");
        assertThat(receipts.sendOrderReceipt(seller,conversation,source,request,order.id(),
                "Duplicated reply",AiReplyMetadata.LEGACY)).isEqualTo("SKIPPED");
        verify(sender,times(1)).sendText(eq(seller),eq(integration),eq(PARTICIPANT),eq(expected),any());
        verify(sender,never()).sendImage(any(),any(),anyString(),anyString(),any());
        assertThat(jdbc.queryForMap("""
                SELECT content,delivery_status FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND source_message_id=? AND role='AI'
                """,seller,conversation,source)).containsEntry("content",expected)
                .containsEntry("delivery_status","ACCEPTED".equals(delivery) ? "SENT" : "FAILED");
        notifications.dispatch(seller,order.id());notifications.dispatch(seller,order.id());
        verify(transport,times(1)).sendTextMessageOnce(eq(seller),eq("synthetic-instance"),eq(PERSONAL),anyString());
        assertThat(jdbc.queryForObject("SELECT status FROM seller_order_notifications WHERE order_id=?",String.class,order.id())).isEqualTo("SENT");
        assertThat(jdbc.queryForObject("SELECT checkout_context->>'orderId' FROM conversations WHERE id=?",String.class,conversation))
                .isEqualTo(order.id().toString());
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);assertThat(stock()).isEqualTo(18);
        assertThat(jdbc.queryForObject("SELECT customer_phone FROM conversations WHERE id=?",String.class,conversation)).isNull();
    }

    @ParameterizedTest @ValueSource(strings={"RECONNECTED","UNBOUND_ORDER","FOREIGN_SELLER"})
    void authoritativeReceiptQueryRejectsUnboundOrForeignConsumedOrder(String invalidation) {
        var context=prepared();summarySent(context);claim("je confirme");approve(context);
        var order=orders.createOrder(command(context.checkoutId()));
        var sender=mock(InstagramMessagingGateway.class);
        var properties=new InstagramProperties();properties.setEnabled(true);
        var receipts=new ConversationAiTurnService(jdbc,conversationRepository,mock(ConversationService.class),sender,redis,
                Clock.systemUTC(),properties,transactionManager);
        if ("RECONNECTED".equals(invalidation))
            jdbc.update("UPDATE seller_integrations SET connection_generation=connection_generation+1 WHERE id=?",integration);
        if ("UNBOUND_ORDER".equals(invalidation))
            jdbc.update("UPDATE conversations SET checkout_context=checkout_context-'orderId' WHERE id=?",conversation);
        UUID owner="FOREIGN_SELLER".equals(invalidation) ? UUID.randomUUID() : seller;
        assertReason(() -> receipts.sendOrderReceipt(owner,conversation,source,request,order.id(),
                "Votre commande confirmée",AiReplyMetadata.LEGACY),"INVALID_ORDER_RECEIPT");
        verifyNoInteractions(sender);
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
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
    @ParameterizedTest @ValueSource(booleans={false,true})
    void unifiedTokenLifecyclePreservesReviewedCheckoutOrderAndNotificationIdempotence(boolean nonExpiring) {
        jdbc.update("""
                UPDATE seller_integrations SET connection_mode='UNIFIED_LOGIN',token_non_expiring=?,
                    token_expires_at=CASE WHEN ? THEN NULL ELSE NOW()+INTERVAL '1 day' END WHERE id=?
                """,nonExpiring,nonExpiring,integration);
        var context=prepared();
        assertReason(()->orders.createOrder(command(context.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        summarySent(context);claim("oui");approve(context);
        var first=orders.createOrder(command(context.checkoutId()));
        var retry=orders.createOrder(command(context.checkoutId()));
        assertThat(retry.id()).isEqualTo(first.id());
        assertThat(retry.duplicate()).isTrue();
        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);
        assertThat(jdbc.queryForObject("SELECT integration_id FROM conversations WHERE id=?",UUID.class,conversation)).isEqualTo(integration);
        verifyNoInteractions(transport);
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
    @ParameterizedTest @CsvSource({"UNKNOWN_EVENT,true", "UNKNOWN_EVENT,false", "UNSUPPORTED_MEDIA,true", "UNSUPPORTED_MEDIA,false"})
    void mixedPurchasePreparesFromTextOnlyAndRequiresIndependentConfirmation(String sourceKind,boolean mediaFirst) throws Exception {
        var previous=consumePrevious();
        UUID firstOrder=jdbc.queryForObject("SELECT id FROM orders WHERE seller_id=?",UUID.class,seller);
        var firstSnapshot=jdbc.queryForMap("SELECT id,status,total_amount,delivery_phone,updated_at FROM orders WHERE id=?",firstOrder);
        request=UUID.randomUUID();
        String media;
        String purchaseSource;
        if(mediaFirst) {
            source=addSource("Synthetic attachment",request);media=source;
            purchaseSource=addSource("صفي عجبني هاد قفطان صفطو ليا؛ رقم الهاتف "+PHONE,request);
        } else {
            source=addSource("صفي عجبني هاد قفطان صفطو ليا؛ رقم الهاتف "+PHONE,request);purchaseSource=source;
            media=addSource("Synthetic attachment",request);
        }
        jdbc.update("UPDATE conversation_messages SET source_kind=?,source_subtype=?,attachment_count=1 WHERE provider_message_id=?",
                sourceKind,"UNKNOWN_EVENT".equals(sourceKind)?"UNKNOWN":"IMAGE",media);
        var current=checkout.context(contextRequest());
        assertThat(current.status()).isEqualTo("NONE");
        assertThat(current.purchaseEvidence().previousCheckoutId()).isEqualTo(previous.checkoutId());
        assertThat(current.purchaseEvidence().sourceMessageIds()).containsExactly(purchaseSource);
        assertStoredCheckout(previous);
        var proposal=semanticPrepare(previous.checkoutId(),current.purchaseEvidence().sourceMessageIds(),"NEW_PURCHASE_INTENT",false);
        var next=checkout.prepare(proposal);
        assertThat(next.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(next.checkoutId()).isNotEqualTo(previous.checkoutId());
        assertThat(checkout.prepare(proposal).checkoutId()).isEqualTo(next.checkoutId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_messages WHERE conversation_id=? AND ai_request_id=? AND role='CUSTOMER'",
                Integer.class,conversation,request)).isEqualTo(2);
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);
        assertReason(() -> orders.createOrder(command(next.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        summarySent(next);claim("اه");approve(next);
        var confirmed=orders.createOrder(command(next.checkoutId()));
        assertThat(confirmed.id()).isNotEqualTo(firstOrder);
        assertThat(orders.createOrder(command(next.checkoutId())).id()).isEqualTo(confirmed.id());
        assertThat(count("orders")).isEqualTo(2);assertThat(count("seller_order_notifications")).isEqualTo(2);
        assertThat(stock()).isEqualTo(18);
        assertThat(jdbc.queryForMap("SELECT id,status,total_amount,delivery_phone,updated_at FROM orders WHERE id=?",firstOrder)).isEqualTo(firstSnapshot);
        verifyNoInteractions(transport);
    }
    @ParameterizedTest @ValueSource(strings={"UNKNOWN_EVENT", "UNSUPPORTED_MEDIA", "SUPPORTED_MEDIA"})
    void mediaOnlyTurnCannotPrepareUsingAnEarlierTextPurchase(String sourceKind) throws Exception {
        var previous=consumePrevious();
        claim("Je veux une nouvelle commande; téléphone "+PHONE);
        String purchaseSource=source;
        claim("Synthetic attachment");
        jdbc.update("UPDATE conversation_messages SET source_kind=?,source_subtype='IMAGE',attachment_count=1 WHERE provider_message_id=?",
                sourceKind,source);
        assertThat(checkout.context(contextRequest()).reason()).isEqualTo("CHECKOUT_SOURCE_UNAVAILABLE");
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(purchaseSource),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_SOURCE_UNAVAILABLE");
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"UNKNOWN_EVENT", "UNSUPPORTED_MEDIA"})
    void attachmentCannotBeIncludedInNewPurchaseEvidence(String sourceKind) throws Exception {
        var previous=consumePrevious();claim("Je veux acheter Synthetic item; téléphone "+PHONE);
        String media=addSource("Synthetic attachment",request);
        jdbc.update("UPDATE conversation_messages SET source_kind=? WHERE provider_message_id=?",sourceKind,media);
        var current=checkout.context(contextRequest());
        assertThat(current.purchaseEvidence().sourceMessageIds()).containsExactly(source);
        assertReason(() -> checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(source,media),"NEW_PURCHASE_INTENT",false)),
                "CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertStoredCheckout(previous);assertThat(count("orders")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);verifyNoInteractions(transport);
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
    @Test void newPurchaseCanReuseVerifiedDeliveryPhoneFromConsumedOrder() throws Exception {
        var previous=consumePrevious();claim("سلام بغيت ميزان 5kg");String firstSource=source;
        claim("اه عجبني هذا صيفطو ليا");
        var next=checkout.prepare(semanticPrepare(previous.checkoutId(),List.of(firstSource,source),"NEW_PURCHASE_INTENT",false));
        assertThat(next.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(next.orderCommand().deliveryPhone()).isEqualTo("212612345678");
        assertThat(next.checkoutId()).isNotEqualTo(previous.checkoutId());
        assertReason(() -> orders.createOrder(command(next.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertStoredCheckout(next);assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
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
    @Test void exactHistoricalLegacyShapeRecoversWithoutInventingApprovalAndRequiresIndependentConfirmation() throws Exception {
        var previous=historicalLegacyPurchase(true,false);
        var legacy=mapper.readTree(storedCheckoutJson());
        for(String field:List.of("consumedAt","approval","approvedSourceIds","purchaseEvidence"))
            assertThat(legacy.has(field)).as(field).isFalse();
        claim("صفي صفطو ليا؛ رقم الهاتف "+PHONE);
        var current=checkout.context(contextRequest());
        assertThat(current.status()).isEqualTo("NONE");assertThat(current.successorRecovery()).isEqualTo("VERIFIED");
        assertThat(current.purchaseEvidence().previousCheckoutId()).isEqualTo(previous.quote().checkoutId());
        assertThat(current.purchaseEvidence().sourceMessageIds()).containsExactly(source);
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());assertOldOrderUnchanged(previous);
        var next=checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        assertThat(next.checkoutId()).isNotEqualTo(previous.quote().checkoutId());
        assertThat(next.summaryRequestId()).isNotEqualTo(previous.quote().summaryRequestId());
        assertThat(next.summary()).isNotBlank();assertThat(next.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(next.confirmationEligible()).isFalse();
        assertReason(() -> orders.createOrder(command(next.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);assertOldOrderUnchanged(previous);
        summarySent(next);claim("اه");
        assertReason(() -> orders.createOrder(command(next.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        approve(next);var confirmed=orders.createOrder(command(next.checkoutId()));
        assertThat(confirmed.id()).isNotEqualTo(previous.orderId());assertThat(confirmed.status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(orders.createOrder(command(next.checkoutId())).id()).isEqualTo(confirmed.id());
        assertThat(count("orders")).isEqualTo(2);assertThat(count("seller_order_notifications")).isEqualTo(2);
        assertThat(stock()).isEqualTo(18);assertOldOrderUnchanged(previous);
        assertThat(jdbc.queryForObject("SELECT customer_phone FROM conversations WHERE id=?",String.class,conversation)).isNull();
        verifyNoInteractions(transport);
    }
    @ParameterizedTest @CsvSource({"Où est mon ancienne commande ?,FOLLOW_UP,false","Quel est le prix ?,UNCLEAR,true",
            "Nouvelle commande peut-être ?,NEW_PURCHASE_INTENT,true"})
    void historicalLegacyContextCannotTreatFollowUpOrUncertainProposalAsNewPurchase(String text,String intent,boolean ambiguous) throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim(text+" téléphone "+PHONE);
        assertThat(checkout.context(contextRequest()).successorRecovery()).isEqualTo("VERIFIED");
        assertReason(() -> checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(source),intent,ambiguous)),
                "CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());assertOldOrderUnchanged(previous);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void legacyKeywordFallbackCannotRecoverWithoutSemanticProposalEvenWithoutContextFetch() {
        var previous=historicalLegacyPurchase(true,false);claim("Je veux une nouvelle commande; téléphone "+PHONE);
        assertReason(() -> prepared(),"CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());assertOldOrderUnchanged(previous);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"UNKNOWN_EVENT","UNSUPPORTED_MEDIA","SUPPORTED_MEDIA"})
    void mediaOnlyLegacyFollowUpCannotReuseHistoricalTextOrDeliveryDetails(String kind) throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim("Synthetic attachment");
        jdbc.update("UPDATE conversation_messages SET source_kind=?,source_subtype='IMAGE',attachment_count=1 WHERE provider_message_id=?",kind,source);
        var current=checkout.context(contextRequest());assertThat(current.status()).isEqualTo("NONE");
        assertThat(current.purchaseEvidence()).isNull();
        assertReason(() -> checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),"CHECKOUT_SOURCE_UNAVAILABLE");
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());assertOldOrderUnchanged(previous);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @CsvSource({"STALE_CLAIM,CHECKOUT_SOURCE_UNAVAILABLE","STALE_REQUEST,CHECKOUT_SOURCE_UNAVAILABLE",
            "TOKEN_EXPIRED,CHECKOUT_CONNECTION_CHANGED","RECONNECTED,CHECKOUT_CONNECTION_CHANGED",
            "HUMAN_TAKEN,CHECKOUT_SOURCE_UNAVAILABLE","FOREIGN_SELLER,CHECKOUT_SOURCE_UNAVAILABLE",
            "FOREIGN_CONVERSATION,CHECKOUT_SOURCE_UNAVAILABLE"})
    void legacyRecoveryRetainsCurrentClaimTenantAndConnectionFences(String invalidation,String reason) throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var body=semanticPrepareBody(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        switch(invalidation) {
            case "STALE_CLAIM" -> jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW()-INTERVAL '6 minutes' WHERE provider_message_id=?",source);
            case "STALE_REQUEST" -> jdbc.update("UPDATE conversation_messages SET ai_request_id=? WHERE provider_message_id=?",UUID.randomUUID(),source);
            case "TOKEN_EXPIRED" -> jdbc.update("UPDATE seller_integrations SET token_expires_at=NOW()-INTERVAL '1 minute' WHERE id=?",integration);
            case "RECONNECTED" -> jdbc.update("UPDATE seller_integrations SET connection_generation=connection_generation+1 WHERE id=?",integration);
            case "HUMAN_TAKEN" -> jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?",conversation);
            case "FOREIGN_SELLER" -> body.put("sellerId",UUID.randomUUID().toString());
            case "FOREIGN_CONVERSATION" -> body.put("conversationId",UUID.randomUUID().toString());
        }
        var proposal=mapper.treeToValue(body,CheckoutContextService.PrepareRequest.class);
        var current=checkout.context(proposal.contextRequest());assertThat(current.status()).isEqualTo("NONE");
        assertThat(current.purchaseEvidence()).isNull();assertReason(() -> checkout.prepare(proposal),reason);
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());assertOldOrderUnchanged(previous);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void consumedTimestampWithoutApprovedSourcesUsesVerifiedLegacyRecoveryWithoutRewritingHistory() throws Exception {
        var previous=historicalLegacyPurchase(true,true);claim("صفي عجبني هاد قفطان صفطو ليا؛ رقم الهاتف "+PHONE);
        assertThat(mapper.readTree(previous.checkoutJson()).hasNonNull("consumedAt")).isTrue();
        assertThat(mapper.readTree(previous.checkoutJson()).has("approvedSourceIds")).isFalse();
        var current=checkout.context(contextRequest());assertThat(current.successorRecovery()).isEqualTo("VERIFIED");
        assertThat(current.purchaseEvidence().sourceMessageIds()).containsExactly(source);
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());
        var next=checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        assertThat(next.checkoutId()).isNotEqualTo(previous.quote().checkoutId());assertOldOrderUnchanged(previous);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void legacyMixedTemplateBatchUsesTextEvidenceWithoutReclassifyingOrAuthorizingMixedApproval() throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        String purchaseSource=source;String template=addSource("Synthetic template envelope",request);
        jdbc.update("UPDATE conversation_messages SET source_kind='UNKNOWN_EVENT',source_subtype='UNKNOWN',attachment_count=1 WHERE provider_message_id=?",template);
        jdbc.update("""
                INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,status)
                SELECT ?,id,0,'template','UNSUPPORTED' FROM conversation_messages WHERE provider_message_id=?
                """,UUID.randomUUID(),template);
        var current=checkout.context(contextRequest());assertThat(current.successorRecovery()).isEqualTo("VERIFIED");
        assertThat(current.purchaseEvidence().sourceMessageIds()).containsExactly(purchaseSource);
        var next=checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(purchaseSource),"NEW_PURCHASE_INTENT",false));
        assertThat(next.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(jdbc.queryForObject("SELECT source_kind FROM conversation_messages WHERE provider_message_id=?",String.class,template)).isEqualTo("UNKNOWN_EVENT");
        assertThat(jdbc.queryForObject("SELECT provider_type FROM conversation_message_attachments WHERE message_id=(SELECT id FROM conversation_messages WHERE provider_message_id=?)",String.class,template)).isEqualTo("template");
        summarySent(next);claim("اه");String mixed=addSource("Synthetic unknown envelope",request);
        jdbc.update("UPDATE conversation_messages SET source_kind='UNKNOWN_EVENT' WHERE provider_message_id=?",mixed);
        assertReason(() -> approve(next),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertReason(() -> orders.createOrder(command(next.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);assertOldOrderUnchanged(previous);
    }
    @Test void historicalLegacyRecoveryKeepsConcurrentPrepareAndConfirmationIdempotent() throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var proposal=semanticPrepare(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false);
        var prepareStart=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var first=executor.submit(() -> {prepareStart.await();return checkout.prepare(proposal);});
            var second=executor.submit(() -> {prepareStart.await();return checkout.prepare(proposal);});
            prepareStart.countDown();var next=first.get(10,TimeUnit.SECONDS);
            assertThat(second.get(10,TimeUnit.SECONDS).checkoutId()).isEqualTo(next.checkoutId());
            assertThat(checkout.prepare(proposal).checkoutId()).isEqualTo(next.checkoutId());
            assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
            summarySent(next);claim("اه");approve(next);var command=command(next.checkoutId());
            var confirmStart=new CountDownLatch(1);
            var firstOrder=executor.submit(() -> {confirmStart.await();return orders.createOrder(command);});
            var secondOrder=executor.submit(() -> {confirmStart.await();return orders.createOrder(command);});
            confirmStart.countDown();assertThat(secondOrder.get(10,TimeUnit.SECONDS).id()).isEqualTo(firstOrder.get(10,TimeUnit.SECONDS).id());
        }
        assertThat(count("orders")).isEqualTo(2);assertThat(count("seller_order_notifications")).isEqualTo(2);
        assertThat(stock()).isEqualTo(18);assertOldOrderUnchanged(previous);verifyNoInteractions(transport);
    }
    @Test void legacyRecoveryCannotAcceptOnlyPartOfTheCurrentSemanticBatch() throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        String first=source;String second=addSource("زيد ليا وحدة أخرى",request);
        var current=checkout.context(contextRequest());
        assertThat(current.purchaseEvidence().sourceMessageIds()).containsExactly(first,second);
        assertReason(() -> checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(first),"NEW_PURCHASE_INTENT",false)),"CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());assertOldOrderUnchanged(previous);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void recoveredLegacyPurchaseCanBeFollowedByAThirdIndependentPurchase() throws Exception {
        var first=historicalLegacyPurchase(true,false);claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var second=checkout.prepare(semanticPrepare(first.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        summarySent(second);claim("اه");approve(second);var secondOrder=orders.createOrder(command(second.checkoutId()));
        var secondSnapshot=jdbc.queryForMap("SELECT * FROM orders WHERE id=?",secondOrder.id());
        claim("صفي عجبني هاد قفطان صفطو ليا؛ رقم الهاتف "+PHONE);
        var third=checkout.prepare(semanticPrepare(second.checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        assertThat(third.checkoutId()).isNotIn(first.quote().checkoutId(),second.checkoutId());
        assertThat(third.summaryRequestId()).isNotEqualTo(second.summaryRequestId());
        assertReason(() -> orders.createOrder(command(third.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        summarySent(third);claim("اه");approve(third);var thirdOrder=orders.createOrder(command(third.checkoutId()));
        assertThat(thirdOrder.id()).isNotIn(first.orderId(),secondOrder.id());
        assertThat(jdbc.queryForMap("SELECT * FROM orders WHERE id=?",secondOrder.id())).isEqualTo(secondSnapshot);
        assertThat(count("orders")).isEqualTo(3);assertThat(count("seller_order_notifications")).isEqualTo(3);
        assertThat(stock()).isEqualTo(17);assertOldOrderUnchanged(first);
    }
    @Test void recoveredLegacyConfirmationRollsBackOnlyItsNewOrderAndStockReservation() throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        var next=checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        summarySent(next);claim("اه");approve(next);
        new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
            orders.createOrder(command(next.checkoutId()));transaction.setRollbackOnly();
        });
        assertThat(count("orders")).isEqualTo(1);assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertThat(stock()).isEqualTo(19);assertThat(checkout.context(contextRequest()).status()).isEqualTo("READY");
        assertStoredCheckout(next);assertOldOrderUnchanged(previous);verifyNoInteractions(transport);
    }
    @ParameterizedTest @ValueSource(strings={"NO_MARKER","UNBOUND_SOURCE","WRONG_REQUEST","WRONG_INTEGRATION","NOT_SENT",
            "NON_SEMANTIC_SOURCE","SOURCE_AFTER_ORDER","FUTURE_MARKER","WRONG_ORDER_KEY","NON_CONFIRMED_ORDER"})
    void unverifiableLegacyBoundaryCannotPublishPurchaseEvidenceOrRetireOldCheckout(String invalidation) throws Exception {
        var previous=historicalLegacyPurchase(!"NO_MARKER".equals(invalidation),false);
        switch(invalidation) {
            case "UNBOUND_SOURCE" -> jdbc.update("UPDATE conversation_messages SET source_message_id='mid.unbound' WHERE conversation_id=? AND content='Synthetic order receipt'",conversation);
            case "WRONG_REQUEST" -> jdbc.update("UPDATE conversation_messages SET ai_request_id=? WHERE conversation_id=? AND content='Synthetic order receipt'",UUID.randomUUID(),conversation);
            case "WRONG_INTEGRATION" -> jdbc.update("UPDATE conversations SET checkout_context=jsonb_set(checkout_context,'{integrationId}',to_jsonb(?::uuid)) WHERE id=?",UUID.randomUUID(),conversation);
            case "NOT_SENT" -> jdbc.update("UPDATE conversation_messages SET delivery_status='FAILED' WHERE conversation_id=? AND content='Synthetic order receipt'",conversation);
            case "NON_SEMANTIC_SOURCE" -> jdbc.update("UPDATE conversation_messages SET source_kind='UNKNOWN_EVENT' WHERE provider_message_id=?",source);
            case "SOURCE_AFTER_ORDER" -> jdbc.update("UPDATE conversation_messages SET occurred_at=NOW()-INTERVAL '1 day',created_at=NOW()-INTERVAL '1 day' WHERE provider_message_id=?",source);
            case "FUTURE_MARKER" -> jdbc.update("UPDATE conversation_messages SET occurred_at=NOW()+INTERVAL '1 hour',created_at=NOW()+INTERVAL '1 hour',ai_updated_at=NOW()+INTERVAL '1 hour' WHERE conversation_id=? AND content='Synthetic order receipt'",conversation);
            case "WRONG_ORDER_KEY" -> jdbc.update("UPDATE conversations SET checkout_context=jsonb_set(checkout_context,'{command,idempotencyKey}','\"checkout:unbound\"') WHERE id=?",conversation);
            case "NON_CONFIRMED_ORDER" -> jdbc.update("UPDATE orders SET status='SHIPPED' WHERE id=?",previous.orderId());
        }
        String unchanged=storedCheckoutJson();var orderSnapshot=jdbc.queryForMap("SELECT * FROM orders WHERE id=?",previous.orderId());
        claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);var current=checkout.context(contextRequest());
        assertThat(current.status()).isEqualTo("NONE");assertThat(current.successorRecovery()).isEqualTo("REQUIRED");
        assertThat(current.purchaseEvidence()).isNull();
        assertReason(() -> checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),
                "WRONG_INTEGRATION".equals(invalidation) ? "CHECKOUT_CONNECTION_CHANGED" : "CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertThat(storedCheckoutJson()).isEqualTo(unchanged);
        assertThat(jdbc.queryForMap("SELECT * FROM orders WHERE id=?",previous.orderId())).isEqualTo(orderSnapshot);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @ParameterizedTest @ValueSource(strings={"OLD_OCCURRED_AT","OLD_CREATED_AT","STALE_PURCHASE"})
    void delayedOrStaleTextCannotBecomeLegacyRecoveryEvidence(String invalidation) throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim("سلام بغيت ميزان 5kg؛ رقم الهاتف "+PHONE);
        switch(invalidation) {
            case "OLD_OCCURRED_AT" -> jdbc.update("UPDATE conversation_messages SET occurred_at=NOW()-INTERVAL '11 days' WHERE provider_message_id=?",source);
            case "OLD_CREATED_AT" -> jdbc.update("UPDATE conversation_messages SET created_at=NOW()-INTERVAL '11 days' WHERE provider_message_id=?",source);
            case "STALE_PURCHASE" -> jdbc.update("UPDATE conversation_messages SET occurred_at=NOW()-INTERVAL '6 minutes',created_at=NOW()-INTERVAL '6 minutes' WHERE provider_message_id=?",source);
        }
        var current=checkout.context(contextRequest());assertThat(current.successorRecovery()).isEqualTo("REQUIRED");
        assertThat(current.purchaseEvidence()).isNull();
        assertReason(() -> checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false)),"CHECKOUT_NEW_PURCHASE_REQUIRED");
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());assertOldOrderUnchanged(previous);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void legacyRecoveryCanReuseAuthoritativeConfirmedDeliveryPhone() throws Exception {
        var previous=historicalLegacyPurchase(true,false);claim("سلام بغيت ميزان 5kg");
        assertThat(checkout.context(contextRequest()).successorRecovery()).isEqualTo("VERIFIED");
        assertThat(storedCheckoutJson()).isEqualTo(previous.checkoutJson());assertOldOrderUnchanged(previous);
        var next=checkout.prepare(semanticPrepare(previous.quote().checkoutId(),List.of(source),"NEW_PURCHASE_INTENT",false));
        assertThat(next.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(next.checkoutId()).isNotEqualTo(previous.quote().checkoutId());
        assertThat(next.orderCommand().deliveryPhone()).isEqualTo("212612345678");
        assertReason(() -> orders.createOrder(command(next.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertOldOrderUnchanged(previous);
        assertThat(count("orders")).isEqualTo(1);assertThat(stock()).isEqualTo(19);
    }
    @Test void rejectedMultiProductCandidateDoesNotPersistQuoteDeductStockOrNotify() {
        var basket=stockRecoveryBasket();
        checkout.context(contextRequest());
        String previousContext=storedCheckoutJson();
        assertReason(() -> checkout.prepare(stockRecoveryPrepare(basket,3)),"OUT_OF_STOCK");
        assertThat(storedCheckoutJson()).isEqualTo(previousContext);
        assertRecoveryStocks(basket,20,2,20);
        assertNoOrder();
    }
    @Test void correctedMultiProductShortageRequiresFreshCanonicalConfirmationAndCreatesOnce() {
        var basket=stockRecoveryBasket();
        checkout.context(contextRequest());
        assertReason(() -> checkout.prepare(stockRecoveryPrepare(basket,3)),"OUT_OF_STOCK");
        claim("sf dire ghire 2kg");
        var quote=checkout.prepare(stockRecoveryPrepare(basket,2));
        assertThat(quote.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(quote.summary()).contains("590.00 MAD");
        assertThat(quote.orderCommand().items()).extracting(OrderDTOs.OrderItemRequest::productId)
                .containsExactly(product,basket.datesProductId(),basket.honeyProductId());
        assertThat(quote.orderCommand().items()).extracting(OrderDTOs.OrderItemRequest::quantity)
                .containsExactly(2,2,1);
        assertReason(() -> orders.createOrder(command(quote.checkoutId())),"CHECKOUT_CONFIRMATION_REQUIRED");
        assertRecoveryStocks(basket,20,2,20);
        assertNoOrder();
        summarySent(quote);
        claim("je confirme le panier corrigé");
        approve(quote);
        var order=orders.createOrder(command(quote.checkoutId()));
        assertThat(order.totalAmount()).isEqualByComparingTo("590.00");
        assertThat(orders.createOrder(command(quote.checkoutId())).id()).isEqualTo(order.id());
        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("seller_order_notifications")).isEqualTo(1);
        assertRecoveryStocks(basket,18,0,19);
        verifyNoInteractions(transport);
    }
    @Test void stockLostAfterCorrectedMultiProductQuoteRollsBackAllLinesAndNotification() {
        var basket=stockRecoveryBasket();
        checkout.context(contextRequest());
        assertReason(() -> checkout.prepare(stockRecoveryPrepare(basket,3)),"OUT_OF_STOCK");
        claim("sf dire ghire 2kg");
        var quote=checkout.prepare(stockRecoveryPrepare(basket,2));
        summarySent(quote);
        claim("je confirme le panier corrigé");
        approve(quote);
        jdbc.update("UPDATE products SET stock_quantity=1 WHERE id=?",basket.datesProductId());
        assertThatThrownBy(() -> orders.createOrder(command(quote.checkoutId())))
                .isInstanceOf(InsufficientStockException.class);
        assertRecoveryStocks(basket,20,1,20);
        assertNoOrder();
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("READY");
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
        asWhatsApp("AI_HANDLING");
        var command=whatsAppCommand();
        jdbc.update("UPDATE conversations SET status=? WHERE id=?",status,conversation);
        assertReason(() -> orders.createOrder(command),"CHECKOUT_STATE_CHANGED");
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
        String selection="synthetic-wa-selection-"+UUID.randomUUID();
        whatsAppPurchases.recordCustomerSource(seller,conversation,0,selection,"Je sélectionne un article",
                java.time.Instant.now().minusSeconds(2));
        var quote=whatsAppPurchases.quote(new WhatsAppPurchaseService.QuoteRequest(seller,conversation,selection,0L,null,
                List.of(new OrderDTOs.OrderItemRequest(product,"Synthetic item",1)),"Synthetic buyer",PHONE,"Rabat","Synthetic address"));
        whatsAppPurchases.summarySent(seller,conversation,quote.summary());
        String approval="synthetic-wa-approval-"+UUID.randomUUID();
        whatsAppPurchases.recordCustomerSource(seller,conversation,0,approval,"Je confirme ce panier",
                java.time.Instant.now().plusSeconds(1));
        whatsAppPurchases.review(new WhatsAppPurchaseService.ReviewRequest(seller,conversation,approval,0L,
                quote.purchaseId(),quote.fingerprint(),"APPROVE",approval));
        return new OrderDTOs.CreateOrderRequest(seller,conversation,"synthetic-wa-"+conversation,"Synthetic buyer",PHONE,null,
                "Rabat","Synthetic address",null,null,null,null,List.of(new OrderDTOs.OrderItemRequest(product,"Synthetic item",1)),"AI",
                null,approval,UUID.randomUUID(),0L,quote.purchaseId(),quote.fingerprint());
    }

    private record ForeignPhoneOrder(UUID orderId,UUID checkoutId,UUID sellerId,UUID conversationId,UUID integrationId) {}
    private ForeignPhoneOrder foreignConfirmedPhoneOrder(boolean otherSeller) {
        UUID owner=otherSeller ? UUID.randomUUID() : seller;
        UUID otherIntegration=otherSeller ? UUID.randomUUID() : integration;
        UUID otherConversation=UUID.randomUUID(),otherCheckout=UUID.randomUUID(),otherOrder=UUID.randomUUID();
        var timestamp=java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(1));
        if(otherSeller) {
            jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Synthetic phone owner',?,'test-hash',NOW(),NOW())",owner,owner+"@example.test");
            jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status,token_expires_at) VALUES (?,?,'INSTAGRAM',?,'CONNECTED',NOW()+INTERVAL '1 day')",
                    otherIntegration,owner,"synthetic-"+otherIntegration);
        }
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,priority_score,last_activity,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,?,'AI_HANDLING',0,NOW(),NOW(),NOW())
                """,otherConversation,owner,otherIntegration,"synthetic-"+otherConversation);
        jdbc.update("""
                INSERT INTO orders(id,seller_id,conversation_id,idempotency_key,delivery_name,delivery_phone,shipping_city,shipping_address,
                    currency,subtotal_amount,discount_amount,total_amount,status,created_at,updated_at)
                VALUES (?,?,?,?,'Synthetic buyer','212612345678','Rabat','Synthetic address','MAD',100,0,100,'CONFIRMED',?,?)
                """,otherOrder,owner,otherConversation,"checkout:"+otherCheckout,timestamp,timestamp);
        return new ForeignPhoneOrder(otherOrder,otherCheckout,owner,otherConversation,otherIntegration);
    }
    private void deleteForeignPhoneOrder(ForeignPhoneOrder foreign) {
        jdbc.update("DELETE FROM orders WHERE id=?",foreign.orderId());
        jdbc.update("DELETE FROM conversations WHERE id=?",foreign.conversationId());
        if(!seller.equals(foreign.sellerId())) {
            jdbc.update("DELETE FROM seller_integrations WHERE id=?",foreign.integrationId());
            jdbc.update("DELETE FROM sellers WHERE id=?",foreign.sellerId());
        }
    }
    private record StockRecoveryBasket(UUID datesProductId,UUID honeyProductId) {}
    private StockRecoveryBasket stockRecoveryBasket() {
        UUID datesProductId=UUID.randomUUID(),honeyProductId=UUID.randomUUID();
        jdbc.update("UPDATE products SET name=?,price=? WHERE id=?","Huile d'Olive Extra Vierge 1L",new BigDecimal("95.00"),product);
        jdbc.update("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,created_at,updated_at)
                VALUES (?,?,'Dattes Medjool 1kg','Synthetic catalog',130.00,'test',2,NOW(),NOW()),
                    (?,?,'Miel Pur de Thym 500g','Synthetic catalog',140.00,'test',20,NOW(),NOW())
                """,datesProductId,seller,honeyProductId,seller);
        claim("Je veux acheter huile x2, dattes x3, miel x1; téléphone "+PHONE);
        return new StockRecoveryBasket(datesProductId,honeyProductId);
    }
    private CheckoutContextService.PrepareRequest stockRecoveryPrepare(StockRecoveryBasket basket,int datesQuantity) {
        return new CheckoutContextService.PrepareRequest(seller,conversation,source,request,"Synthetic buyer",PHONE,"Rabat","Synthetic address",
                List.of(new OrderDTOs.OrderItemRequest(product,"Untrusted oil name",2),
                    new OrderDTOs.OrderItemRequest(basket.datesProductId(),"Untrusted dates name",datesQuantity),
                    new OrderDTOs.OrderItemRequest(basket.honeyProductId(),"Untrusted honey name",1)),"fr");
    }
    private void assertRecoveryStocks(StockRecoveryBasket basket,int oilStock,int datesStock,int honeyStock) {
        assertThat(stock()).isEqualTo(oilStock);
        assertThat(jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id=?",Integer.class,basket.datesProductId())).isEqualTo(datesStock);
        assertThat(jdbc.queryForObject("SELECT stock_quantity FROM products WHERE id=?",Integer.class,basket.honeyProductId())).isEqualTo(honeyStock);
    }
    @ParameterizedTest @ValueSource(strings={"bhite 2", "bghite 2 t3 korate", "bghit 2", "بغيت جوج كرات"})
    void initialStructuredSelectionUsesVerifiedIngressAndStillRequiresPresentedQuoteApproval(String selection) {
        jdbc.update("UPDATE products SET name=?,price=? WHERE id=?", "Ballon Football Taille 5", new BigDecimal("180"), product);
        claim(selection + "; " + PHONE);
        var proposal = initialSemanticPrepare("NEW_PURCHASE_INTENT", false);
        var quote = checkout.prepare(proposal);
        assertThat(quote.status()).isEqualTo("AWAITING_CONFIRMATION");
        assertThat(quote.summary()).contains("Ballon Football Taille 5", "360");
        assertThat(checkout.prepare(proposal).checkoutId()).isEqualTo(quote.checkoutId());
        assertReason(() -> orders.createOrder(command(quote.checkoutId())), "CHECKOUT_CONFIRMATION_REQUIRED");
        assertNoOrder();
        summarySent(quote); claim("ahe"); approve(quote);
        assertThat(checkout.context(contextRequest()).status()).isEqualTo("READY");
        var first = orders.createOrder(command(quote.checkoutId()));
        var duplicate = orders.createOrder(command(quote.checkoutId()));
        assertThat(first.totalAmount()).isEqualByComparingTo("360");
        assertThat(duplicate.id()).isEqualTo(first.id());
        assertThat(count("orders")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings={"UNCLEAR", "FOLLOW_UP"})
    void initialStructuredAmbiguityNeverFallsBackToLexicalPurchase(String intent) {
        assertReason(() -> checkout.prepare(initialSemanticPrepare(intent, false)), "CHECKOUT_PURCHASE_INTENT_REQUIRED");
        assertNoOrder();
    }

    @Test void initialStructuredSelectionCannotUseForgedOrStaleIngress() {
        var proposal = initialSemanticPrepare("NEW_PURCHASE_INTENT", false);
        source = "forged-source";
        assertReason(() -> checkout.prepare(initialSemanticPrepare("NEW_PURCHASE_INTENT", false)), "CHECKOUT_SOURCE_UNAVAILABLE");
        claim("newer customer message");
        assertReason(() -> checkout.prepare(proposal), "CHECKOUT_SOURCE_SUPERSEDED");
        assertNoOrder();
    }

    private CheckoutContextService.PrepareRequest initialSemanticPrepare(String intent, boolean ambiguous) {
        return new CheckoutContextService.PrepareRequest(seller,conversation,source,request,"Synthetic buyer",PHONE,"Rabat","Synthetic address",
                List.of(new OrderDTOs.OrderItemRequest(product,"Untrusted model name",2)),"fr",
                new CheckoutContextService.PurchaseIntent(intent, ambiguous),null);
    }

    private void claim(String text) { request=UUID.randomUUID();source=addSource(text,request); }
    private String addSource(String text,UUID id) {
        String message="mid.synthetic."+UUID.randomUUID();
        var timestamp=java.sql.Timestamp.from(java.time.Instant.now());
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,created_at,source_kind,source_subtype,attachment_count,ai_processing_status,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'CUSTOMER',?,?,?,'SUPPORTED_TEXT','TEXT',0,'GENERATING',?,?)
                """,seller,conversation,integration,message,text,timestamp,timestamp,id,timestamp);return message;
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
    private record LegacyPurchase(CheckoutContextService.ContextResponse quote,UUID orderId,
            java.util.Map<String,Object> orderSnapshot,String checkoutJson) {}
    private LegacyPurchase historicalLegacyPurchase(boolean marker,boolean keepBoundary) {
        var previous=consumePrevious();if(marker) sentOrderReply();
        UUID orderId=jdbc.queryForObject("SELECT id FROM orders WHERE seller_id=?",UUID.class,seller);
        jdbc.update("""
                UPDATE conversation_messages SET created_at=created_at-INTERVAL '10 days',
                    occurred_at=occurred_at-INTERVAL '10 days',ai_updated_at=ai_updated_at-INTERVAL '10 days'
                WHERE conversation_id=?
                """,conversation);
        jdbc.update("UPDATE orders SET created_at=created_at-INTERVAL '10 days',updated_at=updated_at-INTERVAL '10 days' WHERE id=?",orderId);
        jdbc.update("""
                UPDATE conversations SET checkout_context=jsonb_set(jsonb_set(checkout_context,
                    '{createdAt}',to_jsonb((checkout_context->>'createdAt')::timestamptz-INTERVAL '10 days')),
                    '{consumedAt}',to_jsonb((checkout_context->>'consumedAt')::timestamptz-INTERVAL '10 days'))
                WHERE id=?
                """,conversation);
        jdbc.update(keepBoundary
                ? "UPDATE conversations SET checkout_context=checkout_context-'approvedSourceIds'-'purchaseEvidence' WHERE id=?"
                : "UPDATE conversations SET checkout_context=checkout_context-'consumedAt'-'approval'-'approvedSourceIds'-'purchaseEvidence' WHERE id=?",conversation);
        return new LegacyPurchase(previous,orderId,jdbc.queryForMap("SELECT * FROM orders WHERE id=?",orderId),storedCheckoutJson());
    }
    private String storedCheckoutJson() {
        return jdbc.queryForObject("SELECT checkout_context::text FROM conversations WHERE id=?",String.class,conversation);
    }
    private void assertOldOrderUnchanged(LegacyPurchase previous) {
        assertThat(jdbc.queryForMap("SELECT * FROM orders WHERE id=?",previous.orderId())).isEqualTo(previous.orderSnapshot());
    }
    private void assertStoredCheckout(CheckoutContextService.ContextResponse expected) {
        assertThat(jdbc.queryForObject("SELECT checkout_context->>'checkoutId' FROM conversations WHERE id=?",String.class,conversation))
                .isEqualTo(expected.checkoutId().toString());
    }
    private void sentOrderReply() {
        var timestamp=java.sql.Timestamp.from(java.time.Instant.now());
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,created_at,delivery_status,source_message_id,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'AI','Synthetic order receipt',?,?,'SENT',?,?,?)
                """,seller,conversation,integration,"mid.receipt."+UUID.randomUUID(),timestamp,timestamp,source,request,timestamp);
    }
    private CheckoutContextService.ContextResponse prepared() { return checkout.prepare(prepare(PHONE,"Rabat","Synthetic address")); }
    private void summarySent(CheckoutContextService.ContextResponse context) {
        var created=java.time.Instant.now();
        var sent=java.sql.Timestamp.from(created.minusSeconds(1));
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,
                    occurred_at,created_at,delivery_status,source_message_id,ai_request_id,ai_updated_at)
                VALUES (?,?,?,?,'AI',?,?,?,'SENT',?,?,?)
                """,seller,conversation,integration,"mid.summary."+UUID.randomUUID(),context.summary(),sent,
                java.sql.Timestamp.from(created),source,request,sent);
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
