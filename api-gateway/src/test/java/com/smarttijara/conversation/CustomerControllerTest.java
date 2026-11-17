package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.security.AuthenticatedSeller;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class CustomerControllerTest {

    @Mock
    private ConversationService conversationService;

    private CustomerController customerController;

    private final UUID sellerId = UUID.randomUUID();
    private final AuthenticatedSeller authenticatedSeller = new AuthenticatedSeller(sellerId, "seller@test.com", Set.of("ROLE_SELLER"));

    @BeforeEach
    void setUp() {
        customerController = new CustomerController(conversationService);
    }

    @Test
    void createCustomerDelegatesToService() {
        ConversationDTOs.CreateCustomerRequest request = new ConversationDTOs.CreateCustomerRequest("John Doe", "0658957078");
        ConversationDTOs.ConversationSummary expectedSummary = new ConversationDTOs.ConversationSummary(
                UUID.randomUUID(),
                "212658957078",
                "John Doe",
                null,
                null,
                null,
                "AI_HANDLING",
                0,
                0,
                Instant.now(),
                "WHATSAPP", null, null, null, null, null
        );

        when(conversationService.createCustomer(sellerId, "John Doe", "0658957078"))
                .thenReturn(expectedSummary);

        ConversationDTOs.ConversationSummary response = customerController.create(authenticatedSeller, request);

        assertThat(response).isEqualTo(expectedSummary);
        verify(conversationService).createCustomer(sellerId, "John Doe", "0658957078");
    }

    @Test
    void listCustomersDelegatesToService() {
        ConversationDTOs.ConversationSummary summary = new ConversationDTOs.ConversationSummary(
                UUID.randomUUID(),
                "212658957078",
                "John Doe",
                null,
                null,
                null,
                "AI_HANDLING",
                0,
                0,
                Instant.now(),
                "WHATSAPP", null, null, null, null, null
        );
        Page<ConversationDTOs.ConversationSummary> expectedPage = new PageImpl<>(List.of(summary));

        when(conversationService.listCustomers(sellerId, 0, 20)).thenReturn(expectedPage);

        Page<ConversationDTOs.ConversationSummary> response = customerController.list(authenticatedSeller, 0, 20);

        assertThat(response).isEqualTo(expectedPage);
        verify(conversationService).listCustomers(sellerId, 0, 20);
    }

    @Test
    void getCustomerDelegatesToService() {
        UUID customerId = UUID.randomUUID();
        ConversationDTOs.ConversationSummary expectedSummary = new ConversationDTOs.ConversationSummary(
                customerId,
                "212658957078",
                "John Doe",
                null,
                null,
                null,
                "AI_HANDLING",
                0,
                0,
                Instant.now(),
                "WHATSAPP", null, null, null, null, null
        );

        when(conversationService.getCustomer(sellerId, customerId)).thenReturn(expectedSummary);

        ConversationDTOs.ConversationSummary response = customerController.get(authenticatedSeller, customerId);

        assertThat(response).isEqualTo(expectedSummary);
        verify(conversationService).getCustomer(sellerId, customerId);
    }

    @Test
    void updateCustomerDelegatesToService() {
        UUID customerId = UUID.randomUUID();
        ConversationDTOs.UpdateCustomerRequest request = new ConversationDTOs.UpdateCustomerRequest("Updated Name", "0611111111");
        ConversationDTOs.ConversationSummary expectedSummary = new ConversationDTOs.ConversationSummary(
                customerId,
                "212611111111",
                "Updated Name",
                null,
                null,
                null,
                "AI_HANDLING",
                0,
                0,
                Instant.now(),
                "WHATSAPP", null, null, null, null, null
        );

        when(conversationService.updateCustomer(sellerId, customerId, "Updated Name", "0611111111"))
                .thenReturn(expectedSummary);

        ConversationDTOs.ConversationSummary response = customerController.update(authenticatedSeller, customerId, request);

        assertThat(response).isEqualTo(expectedSummary);
        verify(conversationService).updateCustomer(sellerId, customerId, "Updated Name", "0611111111");
    }

    @Test
    void deleteCustomerDelegatesToService() {
        UUID customerId = UUID.randomUUID();

        customerController.delete(authenticatedSeller, customerId);

        verify(conversationService).deleteCustomer(sellerId, customerId);
    }

    @Test
    void requireSellerIdThrowsUnauthorizedWhenSellerIsNull() {
        ConversationDTOs.CreateCustomerRequest request = new ConversationDTOs.CreateCustomerRequest("John Doe", "0658957078");

        assertThatThrownBy(() -> customerController.create(null, request))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Authenticated seller is required.")
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void requireSellerIdThrowsUnauthorizedWhenSellerIdIsNull() {
        ConversationDTOs.CreateCustomerRequest request = new ConversationDTOs.CreateCustomerRequest("John Doe", "0658957078");
        AuthenticatedSeller sellerNoId = new AuthenticatedSeller(null, "seller@test.com", Set.of("ROLE_SELLER"));

        assertThatThrownBy(() -> customerController.create(sellerNoId, request))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Authenticated seller is required.")
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
