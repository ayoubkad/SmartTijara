package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.smarttijara.order.OrderDTOs;
import com.smarttijara.order.OrderService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class NotificationControllerTest {
    @Mock OrderService orders;
    NotificationController controller;
    UUID seller;

    @BeforeEach void setup() {
        seller = UUID.randomUUID();
        controller = new NotificationController(orders);
    }

    @Test void completeCheckoutDelegatesToCanonicalOrderAndNeverDirectProvider() {
        var response = controller.notifySeller(request("0600000004", "synthetic-idempotency", 2));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        ArgumentCaptor<OrderDTOs.CreateOrderRequest> created = ArgumentCaptor.forClass(OrderDTOs.CreateOrderRequest.class);
        verify(orders).createOrder(created.capture());
        assertThat(created.getValue().sellerId()).isEqualTo(seller);
        assertThat(created.getValue().deliveryPhone()).isEqualTo("212600000004");
        assertThat(created.getValue().deliveryName()).isEqualTo("Synthetic buyer");
        assertThat(created.getValue().quantity()).isEqualTo(2);
        assertThat(created.getValue().idempotencyKey()).isEqualTo("synthetic-idempotency");
        // The adapter owns no Evolution/Redis dependency or send fallback.
        assertThat(java.util.Arrays.stream(NotificationController.class.getDeclaredFields())
                .map(java.lang.reflect.Field::getType)).containsExactly(OrderService.class);
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = {" ", "17841400000123456", "00000000", "invalid"})
    void missingInvalidOrInstagramScopedPhoneCannotCreateOrNotify(String phone) {
        assertThatThrownBy(() -> controller.notifySeller(request(phone, "invalid-checkout", 1)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verifyNoInteractions(orders);
    }

    @Test void orderCreationFailurePropagatesAndHasNoNotificationFallback() {
        when(orders.createOrder(any())).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "CHECKOUT_REJECTED"));
        assertThatThrownBy(() -> controller.notifySeller(request("0600000004", "rejected-order", 1)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getReason()).isEqualTo("CHECKOUT_REJECTED"));
        verify(orders, times(1)).createOrder(any());
        verifyNoMoreInteractions(orders);
    }

    @Test void retriedRequestUsesSameDurableOrderIdempotencyKey() {
        var input = request("0600000004", null, 1);
        controller.notifySeller(input); controller.notifySeller(input);
        ArgumentCaptor<OrderDTOs.CreateOrderRequest> created = ArgumentCaptor.forClass(OrderDTOs.CreateOrderRequest.class);
        verify(orders, times(2)).createOrder(created.capture());
        assertThat(created.getAllValues().get(0).idempotencyKey())
                .isEqualTo(created.getAllValues().get(1).idempotencyKey()).hasSize(64);
    }

    @Test void longExplicitKeyIsBoundedAndMissingQuantityDefaultsToOne() {
        controller.notifySeller(request("0600000004", "a".repeat(100), null));
        ArgumentCaptor<OrderDTOs.CreateOrderRequest> created = ArgumentCaptor.forClass(OrderDTOs.CreateOrderRequest.class);
        verify(orders).createOrder(created.capture());
        assertThat(created.getValue().idempotencyKey()).hasSize(64);
        assertThat(created.getValue().quantity()).isEqualTo(1);
    }

    @Test void incompleteProposalCannotBecomeNotification() {
        var incomplete = new NotificationController.NotifySellerRequest(seller, "Synthetic buyer", "0600000004",
                null, "Synthetic address", "Synthetic item", "incomplete", 1);
        assertThatThrownBy(() -> controller.notifySeller(incomplete)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(orders);
    }

    @ParameterizedTest @ValueSource(ints = {0, -1, 100})
    void invalidQuantityCannotBecomeNotification(int quantity) {
        assertThatThrownBy(() -> controller.notifySeller(request("0600000004", "invalid-quantity", quantity)))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(orders);
    }

    @Test void missingOrderServiceCannotFallbackToOutbound() {
        assertThatThrownBy(() -> new NotificationController(null).notifySeller(request("0600000004", "unavailable", 1)))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    private NotificationController.NotifySellerRequest request(String phone, String key, Integer quantity) {
        return new NotificationController.NotifySellerRequest(seller, "Synthetic buyer", phone, "Rabat", "Synthetic address",
                "Synthetic item", key, quantity);
    }
}
