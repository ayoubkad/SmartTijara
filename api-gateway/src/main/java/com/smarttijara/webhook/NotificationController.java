package com.smarttijara.webhook;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/api/webhook")
public class NotificationController {

    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final String IDEMPOTENCY_KEY_PREFIX = "smarttijara:notify:idempotency:";

    private final SellerRepository sellerRepository;
    private final EvolutionApiService evolutionApiService;
    private final StringRedisTemplate redisTemplate;
    private com.smarttijara.order.OrderService orderService;

    public NotificationController(SellerRepository sellerRepository,
                                  EvolutionApiService evolutionApiService,
                                  StringRedisTemplate redisTemplate) {
        this.sellerRepository = sellerRepository;
        this.evolutionApiService = evolutionApiService;
        this.redisTemplate = redisTemplate;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public NotificationController(SellerRepository sellerRepository,
                                  EvolutionApiService evolutionApiService,
                                  StringRedisTemplate redisTemplate,
                                  @org.springframework.lang.Nullable com.smarttijara.order.OrderService orderService) {
        this.sellerRepository = sellerRepository;
        this.evolutionApiService = evolutionApiService;
        this.redisTemplate = redisTemplate;
        this.orderService = orderService;
    }

    @PostMapping("/notify-seller")
    public ResponseEntity<Void> notifySeller(@Valid @RequestBody NotifySellerRequest request) {
        log.info("Received notify-seller request for sellerId={}", request.sellerId());

        if (orderService != null) {
            try {
                String idempKey = StringUtils.hasText(request.idempotencyKey())
                        ? request.idempotencyKey()
                        : sha256Hex(request.sellerId() + "|" + request.customerPhone() + "|" + request.productName());
                if (idempKey.length() > 64) {
                    idempKey = sha256Hex(idempKey);
                }
                int qty = request.quantity() != null && request.quantity() > 0 ? request.quantity() : 1;
                orderService.createOrder(new com.smarttijara.order.OrderDTOs.CreateOrderRequest(
                        request.sellerId(),
                        null,
                        idempKey,
                        request.customerName(),
                        StringUtils.hasText(request.customerPhone()) ? request.customerPhone().trim() : "00000000",
                        request.city(),
                        request.address(),
                        null,
                        request.productName(),
                        qty,
                        null
                ));
                return ResponseEntity.ok().build();
            } catch (com.smarttijara.order.InsufficientStockException | com.smarttijara.order.DiscountNotAllowedException e) {
                log.warn("Order creation rejected via notify-seller: {}", e.getClass().getSimpleName());
                throw e;
            } catch (Exception e) {
                log.warn("OrderService could not process notify-seller request directly (fallback to legacy notify): {}", e.getClass().getSimpleName());
            }
        }

        // Idempotency: AI agent retries (Gemini double-tool-call, Spring retry,
        // FastAPI retry) can deliver the same order twice within seconds. Only
        // the first wins; the rest are 200 OK no-ops so the caller doesn't loop.
        String idempotencyKey = buildIdempotencyKey(request);
        Boolean firstSeen = redisTemplate.opsForValue().setIfAbsent(
                idempotencyKey, "1", IDEMPOTENCY_TTL);
        if (Boolean.FALSE.equals(firstSeen)) {
            log.info("notify-seller duplicate suppressed sellerId={} key={}",
                    request.sellerId(), idempotencyKey);
            return ResponseEntity.ok().build();
        }

        Seller seller = sellerRepository.findById(request.sellerId()).orElse(null);
        if (seller == null) {
            log.warn("Seller not found for sellerId={}", request.sellerId());
            return ResponseEntity.ok().build(); // Graceful
        }

        String phone = seller.getPersonalPhone();
        if (!StringUtils.hasText(phone)) {
            log.warn("Seller {} does not have a personal phone configured", request.sellerId());
            return ResponseEntity.ok().build(); // Graceful
        }

        int qty = request.quantity() != null && request.quantity() > 0 ? request.quantity() : 1;
        String phoneDisplay = PhoneNormalizer.toLocalMoroccanDisplay(request.customerPhone());
        String message = String.format(
                "🎉 *طلب جديد!* 🎉\n\n👤 *الزبون:* %s\n📞 *الهاتف:* %s\n📍 *المدينة:* %s\n🏠 *العنوان:* %s\n📦 *المنتج:* %s\n🔢 *الكمية:* %d",
                request.customerName(),
                phoneDisplay,
                request.city(),
                request.address(),
                request.productName(),
                qty
        );

        try {
            evolutionApiService.sendTextMessage(seller.getId(), phone, message);
            log.info("Sent WhatsApp notification to seller {} on phone {}",
                    seller.getId(), LogSanitizer.maskPhone(phone));
        } catch (Exception e) {
            // On send failure, drop the idempotency key so a legitimate retry
            // from upstream actually reaches the seller.
            redisTemplate.delete(idempotencyKey);
            log.error("Failed to send WhatsApp notification to seller {} errorType={}", seller.getId(), e.getClass().getSimpleName());
        }

        return ResponseEntity.ok().build();
    }

    private static String buildIdempotencyKey(NotifySellerRequest req) {
        // The caller may also supply an explicit idempotency_key — honour it so
        // the FastAPI agent can pin uniqueness to its own conversation context.
        String explicit = req.idempotencyKey();
        if (StringUtils.hasText(explicit)) {
            return IDEMPOTENCY_KEY_PREFIX + explicit;
        }
        String composite = String.join("|",
                String.valueOf(req.sellerId()),
                nullToEmpty(req.customerName()),
                nullToEmpty(req.customerPhone()),
                nullToEmpty(req.city()),
                nullToEmpty(req.address()),
                nullToEmpty(req.productName())
        );
        return IDEMPOTENCY_KEY_PREFIX + sha256Hex(composite);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s.trim().toLowerCase();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public record NotifySellerRequest(
            @NotNull UUID sellerId,
            @NotBlank @Size(max = 256) String customerName,
            @Size(max = 50) String customerPhone,
            @NotBlank @Size(max = 256) String city,
            @NotBlank @Size(max = 1_000) String address,
            @NotBlank @Size(max = 256) String productName,
            @Size(max = 128) @Pattern(regexp = "[A-Za-z0-9._:-]*") String idempotencyKey,
            @jakarta.validation.constraints.Positive Integer quantity
    ) {
        public NotifySellerRequest(UUID sellerId, String customerName, String customerPhone, String city, String address, String productName, String idempotencyKey) {
            this(sellerId, customerName, customerPhone, city, address, productName, idempotencyKey, 1);
        }
    }
}


