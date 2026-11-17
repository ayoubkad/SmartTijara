package com.smarttijara.notification;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.smarttijara.notification.SellerNotificationDTOs.MarkAllReadResponse;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationReadResponse;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationSummary;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationsListResponse;
import com.smarttijara.security.AuthenticatedSeller;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SellerNotificationControllerTest {

    private final SellerNotificationService service = mock(SellerNotificationService.class);
    private final UUID sellerId = UUID.randomUUID();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var principal = new AuthenticatedSeller(sellerId, "seller@smarttijara.test", Set.of("ROLE_SELLER"));
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        mvc = MockMvcBuilders.standaloneSetup(new SellerNotificationController(service))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listMarkReadAndMarkAllReadUseAuthenticatedSellerScope() throws Exception {
        UUID notificationId = UUID.randomUUID();
        var summary = new NotificationSummary(
                notificationId, SellerNotificationType.ORDER_CONFIRMED,
                "طلبية مؤكدة #CMD-000010", "Salma · 250 MAD",
                UUID.randomUUID().toString(), "WHATSAPP", Map.of(), false,
                Instant.parse("2026-11-15T10:00:00Z"));
        when(service.listRecent(sellerId, 30)).thenReturn(new NotificationsListResponse(List.of(summary), 1L));
        when(service.markAsRead(sellerId, notificationId)).thenReturn(new NotificationReadResponse(
                new NotificationSummary(summary.id(), summary.type(), summary.title(), summary.body(),
                        summary.referenceId(), summary.channel(), summary.metadata(), true, summary.createdAt()),
                0L));
        when(service.markAllAsRead(sellerId)).thenReturn(new MarkAllReadResponse(2, 0L));

        mvc.perform(get("/api/notifications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andExpect(jsonPath("$.notifications[0].type").value("ORDER_CONFIRMED"))
                .andExpect(jsonPath("$.notifications[0].isRead").value(false));

        mvc.perform(patch("/api/notifications/{id}/read", notificationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notification.isRead").value(true))
                .andExpect(jsonPath("$.unreadCount").value(0));

        mvc.perform(post("/api/notifications/read-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updatedCount").value(2))
                .andExpect(jsonPath("$.unreadCount").value(0));

        verify(service).listRecent(sellerId, 30);
        verify(service).markAsRead(sellerId, notificationId);
        verify(service).markAllAsRead(sellerId);
    }

    @Test
    void unauthenticatedCallerIsRejectedWith401() throws Exception {
        SecurityContextHolder.clearContext();
        mvc.perform(get("/api/notifications")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/notifications/read-all")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
}
