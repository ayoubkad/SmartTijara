package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;

class InternalConversationControllerTest {

    @Test
    void escalateMarksConversationAndAlertsSeller() {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        String correlationId = "ERR-ABC12345";
        InternalConversationController.EscalationRequest request = request(sellerId, userId, correlationId);
        Seller seller = seller(sellerId, "212611111111");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = new InternalConversationController(
                conversationService,
                sellerRepositoryReturning(Optional.of(seller)),
                evolutionApiService,
                redisTemplate
        );

        ResponseEntity<Void> response = controller.escalate(request);

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(conversationService.sellerId).isEqualTo(sellerId);
        assertThat(conversationService.customerPhone).isEqualTo(userId);
        assertThat(conversationService.reason).isEqualTo(request.reason());
        assertThat(evolutionApiService.sellerId).isEqualTo(sellerId);
        assertThat(evolutionApiService.userId).isEqualTo("212611111111");
        assertThat(evolutionApiService.text)
                .contains(userId)
                .contains(correlationId)
                .contains("المحادثة تحولت الآن إلى الوضع اليدوي");
        verify(redisTemplate).delete("smarttijara:dashboard:overview:" + sellerId);
    }

    @Test
    void escalateStillReturnsOkWhenSellerNotificationFails() {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        InternalConversationController.EscalationRequest request = request(sellerId, userId, "ERR-FAIL1234");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        evolutionApiService.failure = new RuntimeException("Evolution down");
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = new InternalConversationController(
                conversationService,
                sellerRepositoryReturning(Optional.of(seller(sellerId, "212611111111"))),
                evolutionApiService,
                redisTemplate
        );

        ResponseEntity<Void> response = controller.escalate(request);

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(conversationService.sellerId).isEqualTo(sellerId);
        assertThat(conversationService.customerPhone).isEqualTo(userId);
        assertThat(evolutionApiService.calls).isEqualTo(1);
        verify(redisTemplate).delete("smarttijara:dashboard:overview:" + sellerId);
    }

    @Test
    void escalateSkipsNotificationWhenSellerPhoneIsMissing() {
        UUID sellerId = UUID.randomUUID();
        String userId = "212600000000";
        InternalConversationController.EscalationRequest request = request(sellerId, userId, "ERR-NOPHONE");
        CapturingConversationService conversationService = new CapturingConversationService();
        CapturingEvolutionApiService evolutionApiService = new CapturingEvolutionApiService();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        InternalConversationController controller = new InternalConversationController(
                conversationService,
                sellerRepositoryReturning(Optional.of(seller(sellerId, " "))),
                evolutionApiService,
                redisTemplate
        );

        ResponseEntity<Void> response = controller.escalate(request);

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(evolutionApiService.calls).isZero();
        verify(redisTemplate).delete("smarttijara:dashboard:overview:" + sellerId);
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
                Instant.now()
        );
    }

    private static class CapturingConversationService extends ConversationService {

        private UUID sellerId;
        private String customerPhone;
        private String reason;

        CapturingConversationService() {
            super(null, null, null, null);
        }

        @Override
        public ConversationDTOs.ConversationSummary escalateToRequiresAttention(
                UUID sellerId,
                String customerPhone,
                String reason
        ) {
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
        public void sendTextMessage(UUID sellerId, String userId, String text) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            this.sellerId = sellerId;
            this.userId = userId;
            this.text = text;
        }
    }
}
