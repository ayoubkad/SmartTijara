package com.smarttijara.notification;

import com.smarttijara.notification.SellerNotificationDTOs.MarkAllReadResponse;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationReadResponse;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationsListResponse;
import com.smarttijara.security.AuthenticatedSeller;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class SellerNotificationController {

    private final SellerNotificationService notificationService;

    @GetMapping
    public NotificationsListResponse listNotifications(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestParam(defaultValue = "30") int limit
    ) {
        return notificationService.listRecent(requireSellerId(authenticatedSeller), limit);
    }

    @PatchMapping("/{id}/read")
    public NotificationReadResponse markAsRead(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID id
    ) {
        return notificationService.markAsRead(requireSellerId(authenticatedSeller), id);
    }

    @PostMapping("/read-all")
    public MarkAllReadResponse markAllAsRead(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return notificationService.markAllAsRead(requireSellerId(authenticatedSeller));
    }

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
