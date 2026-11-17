package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;

class InternalConversationControllerTest {

    @Test
    void escalateMarksConversationAndAlertsSellerWithTechnicalErrorTemplate() throws Exception {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        String correlationId = "ERR-ABC12345";
        InternalConversationController.EscalationRequest request = request(sellerId, userId, correlationId);
        Seller seller = seller(sellerId, "212611111111");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = controller(
                conversationService, sellerRepositoryReturning(Optional.of(seller)), evolutionApiService, redisTemplate);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);
        // Await async notification completion
        controller.notifyFuture.get();

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().outcome()).isEqualTo(ConversationDTOs.EscalationResponse.OUTCOME_APPLIED);
        assertThat(response.getBody().conversationId()).isNotNull();
        assertThat(conversationService.sellerId).isEqualTo(sellerId);
        assertThat(conversationService.customerPhone).isEqualTo(userId);
        assertThat(conversationService.reason).isEqualTo(request.reason());
        assertThat(evolutionApiService.sellerId).isEqualTo(sellerId);
        assertThat(evolutionApiService.userId).isEqualTo("212611111111");
        assertThat(evolutionApiService.text)
                .contains(userId)
                .contains(correlationId)
                .contains("تنبيه عاجل من SmartTijara: عطل تقني")
                .contains("تفاصيل الخطأ: Gemini terminal failure")
                .contains("المحادثة تحولت الآن إلى الوضع اليدوي");
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void escalateWithTakeoverMotifSendsTakeoverAlertTemplate() throws Exception {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        String correlationId = "TAKEOVER";
        InternalConversationController.EscalationRequest request = new InternalConversationController.EscalationRequest(
                sellerId, userId, MessageClassifier.REQUIRES_ATTENTION, correlationId, "AI agent requested manual takeover textually.");
        Seller seller = seller(sellerId, "212611111111");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = controller(
                conversationService, sellerRepositoryReturning(Optional.of(seller)), evolutionApiService, redisTemplate);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);
        controller.notifyFuture.get();

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(evolutionApiService.text)
                .contains(userId)
                .contains(correlationId)
                .contains("طلب تدخل بشري - SmartTijara")
                .contains("طلب التحدث مع مسؤول أو تم تحويل المحادثة للتدخل البشري")
                .contains("AI agent requested manual takeover textually.")
                .contains("المحادثة تحولت الآن إلى الوضع اليدوي");
    }

    @Test
    void escalateWithComplaintMotifSendsComplaintAlertTemplate() throws Exception {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        String correlationId = "COMPLAINT-101";
        InternalConversationController.EscalationRequest request = new InternalConversationController.EscalationRequest(
                sellerId, userId, MessageClassifier.REQUIRES_ATTENTION, correlationId, "الزبون عنده مشكل وبغى إرجاع البرودوي");
        Seller seller = seller(sellerId, "212611111111");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = controller(
                conversationService, sellerRepositoryReturning(Optional.of(seller)), evolutionApiService, redisTemplate);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);
        controller.notifyFuture.get();

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(evolutionApiService.text)
                .contains(userId)
                .contains(correlationId)
                .contains("تنبيه شكاية / مشكل زبون - SmartTijara")
                .contains("طبيعة المشكل")
                .contains("الزبون عنده مشكل وبغى إرجاع البرودوي")
                .contains("المحادثة تحولت الآن إلى الوضع اليدوي");
    }

    @Test
    void escalateWithGeneralMotifSendsGeneralAlertTemplate() throws Exception {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        String correlationId = "GEN-999";
        InternalConversationController.EscalationRequest request = new InternalConversationController.EscalationRequest(
                sellerId, userId, MessageClassifier.REQUIRES_ATTENTION, correlationId, "Other business rule triggered");
        Seller seller = seller(sellerId, "212611111111");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = controller(
                conversationService, sellerRepositoryReturning(Optional.of(seller)), evolutionApiService, redisTemplate);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);
        controller.notifyFuture.get();

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(evolutionApiService.text)
                .contains(userId)
                .contains(correlationId)
                .contains("تنبيه عاجل من SmartTijara")
                .contains("المساعد الذكي قام بتصعيد المحادثة مع الزبون")
                .contains("Other business rule triggered")
                .contains("المحادثة تحولت الآن إلى الوضع اليدوي");
    }

    @Test
    void testClassifyMotifLogic() {
        // Takeover cases
        assertThat(InternalConversationController.classifyMotif("TAKEOVER", null))
                .isEqualTo(InternalConversationController.EscalationMotif.TAKEOVER);
        assertThat(InternalConversationController.classifyMotif("ref-1", "AI agent requested manual takeover textually."))
                .isEqualTo(InternalConversationController.EscalationMotif.TAKEOVER);
        assertThat(InternalConversationController.classifyMotif("HANDOFF-01", "some info"))
                .isEqualTo(InternalConversationController.EscalationMotif.TAKEOVER);
        assertThat(InternalConversationController.classifyMotif("ref-2", "الزبون بغيت نهضر مع الإدارة"))
                .isEqualTo(InternalConversationController.EscalationMotif.TAKEOVER);

        // Complaint cases
        assertThat(InternalConversationController.classifyMotif("ref-3", "الزبون عنده مشكل في السلعة"))
                .isEqualTo(InternalConversationController.EscalationMotif.COMPLAINT);
        assertThat(InternalConversationController.classifyMotif("ref-4", "Customer complaint about return"))
                .isEqualTo(InternalConversationController.EscalationMotif.COMPLAINT);

        // Technical error cases
        assertThat(InternalConversationController.classifyMotif("ERR-9999", "Rate limit 429"))
                .isEqualTo(InternalConversationController.EscalationMotif.TECHNICAL_ERROR);
        assertThat(InternalConversationController.classifyMotif("ref-5", "Gemini inference timeout"))
                .isEqualTo(InternalConversationController.EscalationMotif.TECHNICAL_ERROR);

        // General / Fallback cases
        assertThat(InternalConversationController.classifyMotif("REQ-123", "Custom tag"))
                .isEqualTo(InternalConversationController.EscalationMotif.GENERAL);
        assertThat(InternalConversationController.classifyMotif(null, null))
                .isEqualTo(InternalConversationController.EscalationMotif.GENERAL);
    }

    @Test
    void testSanitizeWhatsAppTemplate() {
        assertThat(InternalConversationController.sanitizeWhatsAppTemplate(null)).isEqualTo("");
        assertThat(InternalConversationController.sanitizeWhatsAppTemplate("*bold* _italic_ ~strike~ `code`\r\nline2"))
                .isEqualTo("bold   italic   strike   code   line2");
    }

    @Test
    void escalateStillReturnsOkWhenSellerNotificationFails() throws Exception {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        InternalConversationController.EscalationRequest request = request(sellerId, userId, "ERR-FAIL1234");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        evolutionApiService.failure = new RuntimeException("Evolution down");
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = controller(
                conversationService,
                sellerRepositoryReturning(Optional.of(seller(sellerId, "212611111111"))),
                evolutionApiService,
                redisTemplate);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);
        // Await async notification completion
        controller.notifyFuture.get();

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(response.getBody().outcome()).isEqualTo(ConversationDTOs.EscalationResponse.OUTCOME_APPLIED);
        assertThat(conversationService.sellerId).isEqualTo(sellerId);
        assertThat(conversationService.customerPhone).isEqualTo(userId);
        assertThat(evolutionApiService.calls).isEqualTo(1);
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void escalateSkipsNotificationWhenSellerPhoneIsMissing() throws Exception {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        InternalConversationController.EscalationRequest request = request(sellerId, userId, "ERR-NOPHONE");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = controller(
                conversationService,
                sellerRepositoryReturning(Optional.of(seller(sellerId, " "))),
                evolutionApiService,
                redisTemplate);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);
        // Await async notification completion
        controller.notifyFuture.get();

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(evolutionApiService.calls).isZero();
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void escalateReturnsOkWhenSellerWasDeleted() {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        InternalConversationController.EscalationRequest request = request(sellerId, userId, "ERR-DELETED1");
        CapturingConversationService conversationService = new CapturingConversationService();
        conversationService.throwSellerDeleted = true;
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = controller(
                conversationService,
                sellerRepositoryReturning(Optional.of(seller(sellerId, "212611111111"))),
                evolutionApiService,
                redisTemplate);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().outcome()).isEqualTo(ConversationDTOs.EscalationResponse.OUTCOME_IGNORED);
        assertThat(response.getBody().reason()).isEqualTo(ConversationDTOs.EscalationResponse.REASON_SELLER_DELETED);
        assertThat(conversationService.calls).isEqualTo(1);
        assertThat(evolutionApiService.calls).isZero();
        assertThat(controller.notifyFuture).isNull();
        verify(redisTemplate, never()).delete(anyString());
    }

    @Test
    void escalateBlocksUnsupportedStatusWithoutCreatingConversation() {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        // An unsupported status — escalation MUST be blocked
        InternalConversationController.EscalationRequest request = new InternalConversationController.EscalationRequest(
                sellerId, userId, "AI_HANDLING", "ERR-BADSTAT", "test reason");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = controller(
                conversationService,
                sellerRepositoryReturning(Optional.of(seller(sellerId, "212611111111"))),
                evolutionApiService,
                redisTemplate);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(response.getBody().outcome()).isEqualTo(ConversationDTOs.EscalationResponse.OUTCOME_IGNORED);
        assertThat(response.getBody().reason()).isEqualTo(ConversationDTOs.EscalationResponse.REASON_UNSUPPORTED_STATUS);
        assertThat(conversationService.calls).isZero();
        assertThat(evolutionApiService.calls).isZero();
    }

    @Test
    void escalateRecordsPersistentInAppSellerNotificationWhenConfigured() throws Exception {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        InternalConversationController.EscalationRequest request = new InternalConversationController.EscalationRequest(
                sellerId, userId, MessageClassifier.REQUIRES_ATTENTION, "COMPLAINT-42", "مشكل في الطلبية");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        var inAppNotifications = mock(com.smarttijara.notification.SellerNotificationService.class);
        InternalConversationController controller = controller(
                conversationService, sellerRepositoryReturning(Optional.of(seller(sellerId, "212611111111"))),
                evolutionApiService, redisTemplate);
        controller.setSellerNotificationService(inAppNotifications);

        ResponseEntity<ConversationDTOs.EscalationResponse> response = controller.escalate(request);
        controller.notifyFuture.get();

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        verify(inAppNotifications).recordUrgentEscalation(org.mockito.ArgumentMatchers.argThat(alert ->
                sellerId.equals(alert.sellerId())
                        && "COMPLAINT".equals(alert.motif())
                        && "مشكل في الطلبية".equals(alert.reason())));
    }

    private static InternalConversationController controller(
            CapturingConversationService conversationService,
            SellerRepository sellerRepository,
            CapturingEvolutionApiService evolutionApiService,
            StringRedisTemplate redisTemplate
    ) {
        return new InternalConversationController(
                conversationService,
                sellerRepository,
                evolutionApiService,
                redisTemplate,
                directExecutor()
        );
    }

    /** Runs notification tasks inline so tests can await {@code notifyFuture} deterministically. */
    private static Executor directExecutor() {
        return Runnable::run;
    }

    private static InternalConversationController.EscalationRequest request(
            UUID sellerId,
            String userId,
            String correlationId
    ) {
        return new InternalConversationController.EscalationRequest(
                sellerId,
                userId,
                MessageClassifier.REQUIRES_ATTENTION,
                correlationId,
                "Gemini terminal failure"
        );
    }

    private static Seller seller(UUID sellerId, String phoneNumber) {
        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone(phoneNumber);
        return seller;
    }

    private static SellerRepository sellerRepositoryReturning(Optional<Seller> seller) {
        return (SellerRepository) Proxy.newProxyInstance(
                SellerRepository.class.getClassLoader(),
                new Class<?>[] { SellerRepository.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "findById" -> seller;
                    case "toString" -> "SellerRepositoryFake";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static ConversationDTOs.ConversationSummary summary(UUID sellerId, String userId) {
        return new ConversationDTOs.ConversationSummary(
                UUID.randomUUID(),
                userId,
                null,
                "فشل الرد الآلي",
                "AI",
                null,
                MessageClassifier.REQUIRES_ATTENTION,
                50,
                0,
                Instant.now(),
                "WHATSAPP", null, null, null, null, null
        );
    }

    private static class CapturingConversationService extends ConversationService {

        int calls;
        boolean throwSellerDeleted;
        private UUID sellerId;
        private String customerPhone;
        private String reason;

        CapturingConversationService() {
            super(null, null, null, null, null);
        }

        @Override
        public ConversationDTOs.ConversationSummary escalateToRequiresAttention(
                UUID sellerId,
                String customerPhone,
                String reason
        ) {
            calls++;
            if (throwSellerDeleted) {
                throw new SellerDeletedException(sellerId);
            }
            this.sellerId = sellerId;
            this.customerPhone = customerPhone;
            this.reason = reason;
            return summary(sellerId, customerPhone);
        }
    }

    private static class CapturingEvolutionApiService extends EvolutionApiService {

        private int calls;
        private UUID sellerId;
        private String userId;
        private String text;
        private RuntimeException failure;

        CapturingEvolutionApiService() {
            super(null, null, null);
        }

        @Override
        public boolean sendTextMessage(UUID sellerId, String userId, String text) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            this.sellerId = sellerId;
            this.userId = userId;
            this.text = text;
            return true;
        }
    }
}
