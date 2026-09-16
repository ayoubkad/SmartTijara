package com.smarttijara.order;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;

    // --- Internal API (Called by AI-Service / Webhooks) ---
    @PostMapping("/api/internal/orders")
    public ResponseEntity<OrderDTOs.OrderResponse> createInternalOrder(
            @Valid @RequestBody OrderDTOs.CreateOrderRequest request
    ) {
        OrderDTOs.OrderResponse response = orderService.createOrder(request);
        HttpStatus status = response.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(response);
    }

    @GetMapping("/api/internal/orders/active")
    public ResponseEntity<List<OrderDTOs.OrderResponse>> getActiveInternalOrders(
            @RequestParam UUID sellerId,
            @RequestParam(required = false) UUID conversationId,
            @RequestParam(required = false) String phone
    ) {
        return ResponseEntity.ok(orderService.listActiveCustomerOrders(sellerId, conversationId, phone));
    }

    // --- Merchant Authenticated APIs ---
    @GetMapping("/api/orders")
    public ResponseEntity<Page<OrderDTOs.OrderResponse>> getOrders(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return ResponseEntity.ok(orderService.listOrders(sellerId, page, size));
    }

    @GetMapping("/api/orders/customer")
    public ResponseEntity<List<OrderDTOs.OrderResponse>> getCustomerOrders(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestParam(required = false) UUID conversationId,
            @RequestParam(required = false) String phone
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return ResponseEntity.ok(orderService.listCustomerOrders(sellerId, conversationId, phone));
    }

    @GetMapping("/api/orders/customer/{phone}")
    public ResponseEntity<List<OrderDTOs.OrderResponse>> getCustomerOrders(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable String phone
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return ResponseEntity.ok(orderService.listCustomerOrders(sellerId, phone));
    }

    @PatchMapping("/api/orders/{orderId}/status")
    public ResponseEntity<OrderDTOs.OrderResponse> updateStatus(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID orderId,
            @Valid @RequestBody OrderDTOs.UpdateOrderStatusRequest request
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return ResponseEntity.ok(orderService.updateOrderStatus(sellerId, orderId, request.status()));
    }

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
