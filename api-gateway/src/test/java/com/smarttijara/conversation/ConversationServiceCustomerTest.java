package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.webhook.EvolutionApiService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class ConversationServiceCustomerTest {

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private EvolutionApiService evolutionApiService;

    private ConversationService conversationService;

    private final UUID sellerId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        conversationService = new ConversationService(
                conversationRepository,
                redisTemplate,
                evolutionApiService,
                new ObjectMapper()
        );
    }

    @Test
    void phoneNormalizerStripsWhitespaceAndNonDigits() {
        // Space-separated Moroccan formats
        assertThat(PhoneNormalizer.normalizeMoroccan("06 58 95 70 78")).isEqualTo("212658957078");
        assertThat(PhoneNormalizer.normalizeMoroccan("+212 658-957078")).isEqualTo("212658957078");
        assertThat(PhoneNormalizer.normalizeMoroccan("06-58-95-70-78")).isEqualTo("212658957078");
        assertThat(PhoneNormalizer.normalizeMoroccan(" 0658957078 ")).isEqualTo("212658957078");
        // Non-Moroccan or already normalized
        assertThat(PhoneNormalizer.normalizeMoroccan("212658957078")).isEqualTo("212658957078");
        assertThat(PhoneNormalizer.normalizeMoroccan("658957078")).isEqualTo("212658957078");
    }

    @Test
    void createCustomerAllowsNullOrEmptyName() {
        String phone = "0658957078";
        String normalizedPhone = "212658957078";

        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, normalizedPhone))
                .thenReturn(Optional.empty());

        Conversation savedEntity = new Conversation();
        savedEntity.setSellerId(sellerId);
        savedEntity.setCustomerPhone(normalizedPhone);
        savedEntity.setStatus("AI_HANDLING");
        savedEntity.setPriorityScore(0);
        // It should save successfully

        when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> {
            Conversation c = invocation.getArgument(0);
            assertThat(c.getCustomerName()).isNull();
            return c;
        });

        ConversationDTOs.ConversationSummary summary = conversationService.createCustomer(sellerId, null, phone);

        assertThat(summary.customerPhone()).isEqualTo(normalizedPhone);
        assertThat(summary.customerName()).isNull();
        verify(conversationRepository).save(any(Conversation.class));
    }

    @Test
    void listCustomersPagingDelegatesToRepository() {
        Conversation conversation = new Conversation();
        conversation.setSellerId(sellerId);
        conversation.setCustomerPhone("212658957078");

        Page<Conversation> page = new PageImpl<>(List.of(conversation));
        when(conversationRepository.findBySellerIdOrderByLastActivityDesc(eq(sellerId), any(PageRequest.class)))
                .thenReturn(page);

        Page<ConversationDTOs.ConversationSummary> result = conversationService.listCustomers(sellerId, 0, 10);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).customerPhone()).isEqualTo("212658957078");
    }

    @Test
    void getCustomerReturnsNotFoundWhenMissing() {
        UUID customerId = UUID.randomUUID();
        when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> conversationService.getCustomer(sellerId, customerId))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Customer not found.");
    }

    @Test
    void updateCustomerModifiesFields() {
        UUID customerId = UUID.randomUUID();
        Conversation existing = new Conversation();
        existing.setId(customerId);
        existing.setSellerId(sellerId);
        existing.setCustomerPhone("212658957078");
        existing.setCustomerName("Old Name");

        when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(Conversation.class))).thenAnswer(inv -> inv.getArgument(0));

        ConversationDTOs.ConversationSummary result = conversationService.updateCustomer(sellerId, customerId, "New Name", "0611111111");

        assertThat(result.customerName()).isEqualTo("New Name");
        assertThat(result.customerPhone()).isEqualTo("212611111111");
        verify(conversationRepository).save(existing);
    }

    @Test
    void updateCustomerThrowsWhenPhoneAlreadyInUse() {
        UUID customerId = UUID.randomUUID();
        Conversation existing = new Conversation();
        existing.setId(customerId);
        existing.setSellerId(sellerId);
        existing.setCustomerPhone("212658957078");

        UUID otherCustomerId = UUID.randomUUID();
        Conversation other = new Conversation();
        other.setId(otherCustomerId);
        other.setSellerId(sellerId);
        other.setCustomerPhone("212611111111");

        when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));
        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212611111111")).thenReturn(Optional.of(other));

        assertThatThrownBy(() -> conversationService.updateCustomer(sellerId, customerId, "Some Name", "0611111111"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Phone number already in use by another customer.");

        verify(conversationRepository, never()).save(any(Conversation.class));
    }

    @Test
    void deleteCustomerRemovesEntityAndRedisHistory() {
        UUID customerId = UUID.randomUUID();
        Conversation existing = new Conversation();
        existing.setId(customerId);
        existing.setSellerId(sellerId);
        existing.setCustomerPhone("212658957078");

        when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));

        conversationService.deleteCustomer(sellerId, customerId);

        verify(conversationRepository).delete(existing);
        verify(redisTemplate).delete(anyString()); // historyKey cleanup
    }
}
