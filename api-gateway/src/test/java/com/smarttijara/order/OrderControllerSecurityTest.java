package com.smarttijara.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.smarttijara.security.AuthenticatedSeller;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class OrderControllerSecurityTest {

    @Mock
    private OrderService orderService;

    private OrderController orderController;

    private final UUID sellerAId = UUID.randomUUID();
    private final AuthenticatedSeller sellerA = new AuthenticatedSeller(sellerAId, "sellerA@smarttijara.ma", Set.of("ROLE_SELLER"));

    @BeforeEach
    void setUp() {
        orderController = new OrderController(orderService);
    }

    @Test
    @DisplayName("JWT seller A + conversation du seller B -> 404 Not Found")
    void crossTenantCustomerConversation_returns404() {
        UUID sellerBConversationId = UUID.randomUUID();
        when(orderService.listCustomerOrders(sellerAId, sellerBConversationId))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer conversation not found"));

        assertThatThrownBy(() -> orderController.getCustomerOrders(sellerA, sellerBConversationId))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                });
    }

    @Test
    @DisplayName("Appel sans JWT (authenticatedSeller == null) -> 401 Unauthorized")
    void withoutJwt_returns401() {
        UUID conversationId = UUID.randomUUID();

        assertThatThrownBy(() -> orderController.getCustomerOrders(null, conversationId))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                });

        assertThatThrownBy(() -> orderController.getOrders(null, 0, 20))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                });
    }

    @Test
    @DisplayName("Seller A tente d'accéder/modifier commande du Seller B -> 404 Not Found")
    void crossTenantUpdateOrderStatus_returns404() {
        UUID sellerBOrderId = UUID.randomUUID();
        when(orderService.updateOrderStatus(sellerAId, sellerBOrderId, OrderStatus.SHIPPED))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found with id: " + sellerBOrderId));

        OrderDTOs.UpdateOrderStatusRequest req = new OrderDTOs.UpdateOrderStatusRequest(OrderStatus.SHIPPED);

        assertThatThrownBy(() -> orderController.updateStatus(sellerA, sellerBOrderId, req))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                });
    }

    @Test
    @DisplayName("CreateOrderRequest deserializes 'city' and 'address' via @JsonAlias correctly")
    void createOrderRequest_deserializesAliases() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String json = """
            {
              "sellerId": "%s",
              "deliveryName": "Kamal",
              "deliveryPhone": "0612345678",
              "city": "Rabat",
              "address": "Avenue France",
              "productName": "HP Laptop",
              "quantity": 1,
              "idempotencyKey": "abc12345"
            }
        """.formatted(UUID.randomUUID());

        OrderDTOs.CreateOrderRequest request = mapper.readValue(json, OrderDTOs.CreateOrderRequest.class);

        assertThat(request.shippingCity()).isEqualTo("Rabat");
        assertThat(request.shippingAddress()).isEqualTo("Avenue France");
        assertThat(request.deliveryPhone()).isEqualTo("0612345678");
    }
}
