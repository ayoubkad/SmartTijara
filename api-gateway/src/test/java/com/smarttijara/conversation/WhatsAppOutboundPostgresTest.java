package com.smarttijara.conversation;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.order.WhatsAppPurchaseService;
import com.smarttijara.testsupport.TestFlywayPostgresConfiguration;
import com.smarttijara.webhook.EvolutionApiService;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest @Testcontainers @ActiveProfiles("test")
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({TestFlywayPostgresConfiguration.class, ConversationService.class, WhatsAppOutboundPostgresTest.Config.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class WhatsAppOutboundPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres=create();
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",postgres::getJdbcUrl);r.add("spring.datasource.username",postgres::getUsername);
        r.add("spring.datasource.password",postgres::getPassword);
    }
    @TestConfiguration static class Config { @Bean ObjectMapper mapper(){return new ObjectMapper().findAndRegisterModules();} }
    @Autowired ConversationService service;
    @Autowired JdbcTemplate jdbc;
    @MockBean EvolutionApiService evolution;
    @MockBean StringRedisTemplate redis;
    @MockBean SellerRepository sellers;
    @MockBean WhatsAppPurchaseService purchases;
    UUID seller, conversation, foreign;
    final String phone="212600000001";
    ValueOperations<String,String> values;

    @BeforeEach void seed(){
        seller=UUID.randomUUID();foreign=UUID.randomUUID();conversation=UUID.randomUUID();
        for(UUID id:List.of(seller,foreign))jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Synthetic',?,'synthetic',NOW(),NOW())",id,id+"@example.test");
        jdbc.update("INSERT INTO conversations(id,seller_id,customer_phone,channel,status,priority_score,last_activity,created_at,updated_at) VALUES (?, ?,?,'WHATSAPP','AI_HANDLING',0,NOW(),NOW(),NOW())",conversation,seller,phone);
        var owner=new Seller();owner.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(sellers.findById(seller)).thenReturn(java.util.Optional.of(owner));
        values=mock(ValueOperations.class);when(redis.opsForValue()).thenReturn(values);when(values.get(anyString())).thenReturn("2");
        when(purchases.replyCurrent(eq(seller),eq(conversation),anyString())).thenReturn(true);
        when(evolution.sendTextMessage(any(),anyString(),anyString())).thenReturn(true);
        when(evolution.sendTextMessageOnce(any(),anyString(),anyString())).thenReturn(true);
    }
    boolean send(String source){return service.dispatchWhatsAppAiReply(seller,phone,"Same reply",null,null,false,conversation,2L,AiReplyMetadata.LEGACY,source);}
    String state(){return jdbc.queryForObject("SELECT delivery_status FROM conversation_messages WHERE conversation_id=? AND role='AI'",String.class,conversation);}

    @Test void committedReservationPrecedesProviderAndDuplicateSourceNeverSendsAgain() throws Exception {
        when(evolution.sendTextMessageOnce(any(),anyString(),anyString())).thenAnswer(invocation->{
            try(var connection=DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
                var statement=connection.prepareStatement("SELECT delivery_status FROM conversation_messages WHERE conversation_id=?")) {
                statement.setObject(1,conversation);try(var result=statement.executeQuery()){
                    assertThat(result.next()).isTrue();assertThat(result.getString(1)).isEqualTo("SENDING");
                }
            }return true;
        });
        assertThat(send("source-1")).isTrue();assertThat(send("source-1")).isFalse();
        assertThat(state()).isEqualTo("SENT");
        verify(evolution,times(1)).sendTextMessageOnce(any(),anyString(),anyString());
        verify(evolution,never()).sendTextMessage(any(),anyString(),anyString());
    }
    @Test void identicalTextOnDifferentSourcesRemainsDeliverable(){
        assertThat(send("source-1")).isTrue();assertThat(send("source-2")).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE conversation_id=? AND delivery_status='SENT'",Integer.class,conversation)).isEqualTo(2);
        verify(evolution,times(2)).sendTextMessageOnce(any(),anyString(),anyString());
    }
    @Test void concurrentWorkersShareOneDurableIntent() throws Exception {
        var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var one=pool.submit(()->{ready.countDown();start.await(5,TimeUnit.SECONDS);return send("source-1");});
            var two=pool.submit(()->{ready.countDown();start.await(5,TimeUnit.SECONDS);return send("source-1");});
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();start.countDown();
            assertThat(List.of(one.get(10,TimeUnit.SECONDS),two.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }
        verify(evolution,times(1)).sendTextMessageOnce(any(),anyString(),anyString());
    }
    @Test void acceptedButLostAcknowledgementCannotBeResent(){
        when(evolution.sendTextMessageOnce(any(),anyString(),anyString())).thenThrow(new org.springframework.web.client.ResourceAccessException("synthetic lost acknowledgement"));
        assertThatThrownBy(()->send("source-1")).isInstanceOf(RuntimeException.class);
        assertThat(send("source-1")).isFalse();assertThat(state()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT delivery_failure_reason FROM conversation_messages WHERE conversation_id=?",String.class,conversation)).isEqualTo("OUTCOME_UNKNOWN");
        verify(evolution,times(1)).sendTextMessageOnce(any(),anyString(),anyString());
    }
    @ParameterizedTest @ValueSource(strings={"STALE_EPOCH","STALE_SOURCE","HUMAN_TAKEN","FOREIGN_SELLER"})
    void invalidOwnershipNeverReservesOrSends(String mismatch){
        if("STALE_EPOCH".equals(mismatch))when(values.get(anyString())).thenReturn("3");
        if("STALE_SOURCE".equals(mismatch))when(purchases.replyCurrent(any(),any(),anyString())).thenReturn(false);
        if("HUMAN_TAKEN".equals(mismatch))jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?",conversation);
        assertThat(service.dispatchWhatsAppAiReply("FOREIGN_SELLER".equals(mismatch)?foreign:seller,phone,"Reply",null,null,false,conversation,2L,AiReplyMetadata.LEGACY,"source-1")).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE conversation_id=?",Integer.class,conversation)).isZero();verifyNoInteractions(evolution);
    }

    @Test void crashedReservationCannotBeReclaimedEvenUnderANewerEpoch() {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,channel,provider_message_id,role,content,
                    occurred_at,delivery_status,source_message_id,ai_epoch)
                VALUES (?,?,'WHATSAPP','ai.crashed','AI','Same reply',NOW(),'SENDING','source-1',2)
                """, seller, conversation);
        when(values.get(anyString())).thenReturn("3");
        assertThat(service.dispatchWhatsAppAiReply(seller,phone,"Same reply",null,null,false,conversation,3L,
                AiReplyMetadata.LEGACY,"source-1")).isFalse();
        assertThat(state()).isEqualTo("SENDING");
        verifyNoInteractions(evolution);
    }

    @Test void epochChangesAfterReservationButBeforeProviderInvocationAreNotAttempted() {
        when(values.get(anyString())).thenReturn("2", "3");
        assertThat(send("source-1")).isFalse();
        assertThat(state()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT delivery_failure_reason FROM conversation_messages WHERE conversation_id=?",
                String.class,conversation)).isEqualTo("NOT_ATTEMPTED");
        verifyNoInteractions(evolution);
    }

    @Test void acceptedReplyWhoseHistoryFailsRemainsAcceptedAndNonReplayable() {
        doThrow(new IllegalStateException("synthetic history failure")).when(purchases).summarySent(any(),any(),anyString());
        assertThatThrownBy(()->send("source-1")).hasMessageContaining("WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED");
        assertThat(state()).isEqualTo("SENT");
        assertThat(jdbc.queryForObject("SELECT delivery_failure_reason FROM conversation_messages WHERE conversation_id=?",
                String.class,conversation)).isEqualTo("ACCEPTED_HISTORY_FAILED");
        assertThat(send("source-1")).isFalse();
        verify(evolution,times(1)).sendTextMessageOnce(any(),anyString(),anyString());
    }

    @Test void processFailureAfterProviderInvocationLeavesCommittedSendingAndNeverResends() {
        when(evolution.sendTextMessageOnce(any(),anyString(),anyString())).thenThrow(new AssertionError("synthetic process crash"));
        assertThatThrownBy(()->send("source-1")).isInstanceOf(AssertionError.class);
        assertThat(state()).isEqualTo("SENDING");
        assertThat(send("source-1")).isFalse();
        verify(evolution,times(1)).sendTextMessageOnce(any(),anyString(),anyString());
    }

    @Test void acceptanceWithDatabaseResultFailureLeavesSendingAndNeverResends() {
        jdbc.execute("ALTER TABLE conversation_messages ADD CONSTRAINT synthetic_reject_sent CHECK (conversation_id <> '" + conversation + "'::uuid OR delivery_status <> 'SENT')");
        try {
            assertThatThrownBy(()->send("source-1")).isInstanceOf(RuntimeException.class);
            assertThat(state()).isEqualTo("SENDING");
            assertThat(send("source-1")).isFalse();
            verify(evolution,times(1)).sendTextMessageOnce(any(),anyString(),anyString());
        } finally { jdbc.execute("ALTER TABLE conversation_messages DROP CONSTRAINT synthetic_reject_sent"); }
    }

    @Test void failedReservationNeverReachesTheProvider() {
        jdbc.execute("ALTER TABLE conversation_messages ADD CONSTRAINT synthetic_reject_reservation CHECK (conversation_id <> '" + conversation + "'::uuid)");
        try {
            assertThatThrownBy(()->send("source-1")).isInstanceOf(RuntimeException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE conversation_id=?",Integer.class,conversation)).isZero();
            verifyNoInteractions(evolution);
        } finally { jdbc.execute("ALTER TABLE conversation_messages DROP CONSTRAINT synthetic_reject_reservation"); }
    }

    @ParameterizedTest @ValueSource(strings={"FOREIGN_OWNER","WRONG_CHANNEL","NO_EPOCH","NO_SOURCE"})
    void databaseRejectsUnownedOrIncompleteWhatsAppIntent(String invalid) {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,channel,provider_message_id,role,content,
                    occurred_at,delivery_status,source_message_id,ai_epoch)
                VALUES (?,?,?,'ai.forged','AI','Synthetic',NOW(),'SENDING',?,?)
                """, "FOREIGN_OWNER".equals(invalid) ? foreign : seller, conversation,
                "WRONG_CHANNEL".equals(invalid) ? "INSTAGRAM" : "WHATSAPP",
                "NO_SOURCE".equals(invalid) ? null : "source-1", "NO_EPOCH".equals(invalid) ? null : 2L))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        verifyNoInteractions(evolution);
    }
}
