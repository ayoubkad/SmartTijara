package com.smarttijara.webhook;

import com.smarttijara.auth.PhoneNumberUtils;
import com.smarttijara.order.OrderDTOs;
import com.smarttijara.order.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Legacy checkout adapter. Seller alerts are exclusively emitted by the committed order reservation. */
@RestController
@RequestMapping("/api/webhook")
public class NotificationController {
    private final OrderService orderService;

    public NotificationController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping("/notify-seller")
    public ResponseEntity<Void> notifySeller(@Valid @RequestBody NotifySellerRequest request) {
        if (orderService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "ORDER_SERVICE_UNAVAILABLE");
        }
        if (request.sellerId() == null || !StringUtils.hasText(request.customerName())
                || !StringUtils.hasText(request.city()) || !StringUtils.hasText(request.address())
                || !StringUtils.hasText(request.productName()) || request.quantity() != null
                && (request.quantity() < 1 || request.quantity() > 99)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "COMPLETE_CHECKOUT_REQUIRED");
        }
        String phone = PhoneNumberUtils.normalize(request.customerPhone());
        if (!PhoneNumberUtils.isValid(phone)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "CHECKOUT_PHONE_REQUIRED");
        }
        String key = StringUtils.hasText(request.idempotencyKey()) ? request.idempotencyKey()
                : sha256Hex(request.sellerId() + "|" + phone + "|" + request.productName());
        if (key.length() > 64) {
            key = sha256Hex(key);
        }
        // The canonical service performs order/stock validation and commits its durable reservation.
        // Any failure propagates; an attempted checkout never falls through to an outbound message.
        orderService.createOrder(new OrderDTOs.CreateOrderRequest(request.sellerId(), null, key,
                request.customerName(), phone, request.city(), request.address(), null,
                request.productName(), request.quantity() == null ? 1 : request.quantity(), null));
        return ResponseEntity.ok().build();
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public record NotifySellerRequest(
            @NotNull UUID sellerId,
            @NotBlank @Size(max = 150) String customerName,
            @NotBlank @Size(max = 30) String customerPhone,
            @NotBlank @Size(max = 100) String city,
            @NotBlank @Size(max = 1_000) String address,
            @NotBlank @Size(max = 255) String productName,
            @Size(max = 128) @Pattern(regexp = "[A-Za-z0-9._:-]*") String idempotencyKey,
            @Positive @Max(99) Integer quantity
    ) {
        public NotifySellerRequest(UUID sellerId, String customerName, String customerPhone, String city,
                String address, String productName, String idempotencyKey) {
            this(sellerId, customerName, customerPhone, city, address, productName, idempotencyKey, 1);
        }
    }
}
