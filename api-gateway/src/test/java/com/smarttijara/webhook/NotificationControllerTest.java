package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@ExtendWith(MockitoExtension.class)
class NotificationControllerTest {

    @Mock
    private SellerRepository sellerRepository;

    @Mock
    private EvolutionApiService evolutionApiService;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private NotificationController controller;

    @BeforeEach
    void setUp() {
        controller = new NotificationController(sellerRepository, evolutionApiService, redisTemplate);
    }

    @Test
    void notifySeller_withCustomerPhone_sendsFormattedMessageWithPhone() {
        UUID sellerId = UUID.randomUUID();
        NotificationController.NotifySellerRequest request = new NotificationController.NotifySellerRequest(
                sellerId,
                "Mohamed Alami",
                "0612345678",
                "Casablanca",
                "Maarif Rue 10",
                "Sneakers Air Max",
                "test-idemp-key-1"
        );

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("smarttijara:notify:idempotency:test-idemp-key-1"), eq("1"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone("+212699999999");
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        ResponseEntity<Void> response = controller.notifySeller(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(evolutionApiService).sendTextMessage(eq(sellerId), eq("+212699999999"), messageCaptor.capture());

        String message = messageCaptor.getValue();
        assertThat(message).contains("Mohamed Alami");
        assertThat(message).contains("📞 *الهاتف:* \u200E0612345678\u200E");
        assertThat(message).contains("📍 *المدينة:* Casablanca");
        assertThat(message).contains("🏠 *العنوان:* Maarif Rue 10");
        assertThat(message).contains("📦 *المنتج:* Sneakers Air Max");
        assertThat(message).contains("🔢 *الكمية:* 1");
    }

    @Test
    void notifySeller_withoutCustomerPhone_usesFallback() {
        UUID sellerId = UUID.randomUUID();
        NotificationController.NotifySellerRequest request = new NotificationController.NotifySellerRequest(
                sellerId,
                "Fatima Zahra",
                null,
                "Rabat",
                "Agdal Appt 5",
                "Caftan Bleu",
                "test-idemp-key-2"
        );

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("smarttijara:notify:idempotency:test-idemp-key-2"), eq("1"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone("+212688888888");
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        ResponseEntity<Void> response = controller.notifySeller(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        verify(evolutionApiService).sendTextMessage(eq(sellerId), eq("+212688888888"), messageCaptor.capture());

        String message = messageCaptor.getValue();
        assertThat(message).contains("Fatima Zahra");
        assertThat(message).contains("📞 *الهاتف:* غير محدد");
    }

    @Test
    void notifySeller_duplicateRequest_suppressed() {
        UUID sellerId = UUID.randomUUID();
        NotificationController.NotifySellerRequest request = new NotificationController.NotifySellerRequest(
                sellerId,
                "Ahmed",
                "0611223344",
                "Fes",
                "Medina",
                "Sac Cuir",
                "test-idemp-duplicate"
        );

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("smarttijara:notify:idempotency:test-idemp-duplicate"), eq("1"), any(Duration.class)))
                .thenReturn(Boolean.FALSE);

        ResponseEntity<Void> response = controller.notifySeller(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(sellerRepository, never()).findById(any());
        verify(evolutionApiService, never()).sendTextMessage(any(), any(), any());
    }

    @Test
    void notifySeller_sendFailure_deletesIdempotencyKey() {
        UUID sellerId = UUID.randomUUID();
        NotificationController.NotifySellerRequest request = new NotificationController.NotifySellerRequest(
                sellerId,
                "Yassine",
                "0677889900",
                "Marrakech",
                "Gueliz",
                "Montre Argent",
                "test-idemp-fail"
        );

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("smarttijara:notify:idempotency:test-idemp-fail"), eq("1"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone("+212677777777");
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        doThrow(new RuntimeException("Network error")).when(evolutionApiService)
                .sendTextMessage(eq(sellerId), eq("+212677777777"), anyString());

        ResponseEntity<Void> response = controller.notifySeller(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(redisTemplate).delete("smarttijara:notify:idempotency:test-idemp-fail");
    }
}
