package com.smarttijara.order;

import com.smarttijara.auth.PhoneNumberUtils;
import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/** Durable once-per-order delivery. Ambiguous network results are terminal, never automatically resent. */
@Slf4j
@Service
public class SellerOrderNotificationService {
    private final JdbcTemplate jdbc;
    private final EvolutionApiService transport;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate independentTransaction;
    private final AtomicBoolean draining = new AtomicBoolean();
    private final boolean automaticDispatch;

    public SellerOrderNotificationService(JdbcTemplate jdbc, EvolutionApiService transport,
            ApplicationEventPublisher events, PlatformTransactionManager transactionManager,
            @Value("${smarttijara.orders.seller-notifications.automatic-dispatch:true}") boolean automaticDispatch) {
        this.jdbc = jdbc;
        this.transport = transport;
        this.events = events;
        this.automaticDispatch = automaticDispatch;
        independentTransaction = new TransactionTemplate(transactionManager);
        independentTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Called only at a real confirmation boundary, in the same transaction as the order. */
    public void queueConfirmed(UUID sellerId, UUID orderId) {
        long started = System.nanoTime();
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Order notification reservation requires the order transaction");
        }
        int inserted = jdbc.update("""
                INSERT INTO seller_order_notifications(order_id, seller_id)
                SELECT id, seller_id FROM orders
                WHERE id = ? AND seller_id = ? AND status = 'CONFIRMED'
                ON CONFLICT (order_id) DO NOTHING
                """, orderId, sellerId);
        TraceContext context = traceContext(sellerId, orderId);
        if (inserted == 1) {
            trace("ORDER_CONFIRMED_EVENT_CREATED", "RESERVED", sellerId, orderId,
                    context.originChannel(), "FIRST_CONFIRMED_RESERVATION", started);
            // This event has no fallback execution: rollback cannot trigger dispatch.
            events.publishEvent(new OrderConfirmedEvent(sellerId, orderId));
        } else if (context.status() != null) {
            trace("SELLER_NOTIFICATION_DUPLICATE_SKIPPED", "SKIPPED", sellerId, orderId,
                    context.originChannel(), "RESERVATION_ALREADY_EXISTS", started);
        } else {
            trace("SELLER_NOTIFICATION_ELIGIBILITY", "SKIPPED", sellerId, orderId,
                    context.originChannel(), "OWNED_CONFIRMED_ORDER_NOT_RESERVED", started);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderConfirmed(OrderConfirmedEvent event) {
        // The scheduled dispatcher performs I/O. Executor/provider failures cannot fail the order response.
        long started = System.nanoTime();
        TraceContext context = traceContext(event.sellerId(), event.orderId());
        if ("QUEUED".equals(context.status())) {
            marker("QUEUED", event.sellerId(), event.orderId(), context.originChannel(), "ORDER_CONFIRMED", started);
        } else {
            trace("SELLER_NOTIFICATION_DUPLICATE_SKIPPED", "SKIPPED", event.sellerId(), event.orderId(),
                    context.originChannel(), "RESERVATION_NOT_QUEUED", started);
        }
    }

    @Async("webhookExecutor")
    @Scheduled(fixedDelayString = "${smarttijara.orders.seller-notifications.poll-ms:5000}")
    public void poll() {
        if (automaticDispatch) {
            drainPending();
        }
    }

    /** Recovery scans only committed reservations. Multiple replicas still claim each row once. */
    public void drainPending() {
        if (!draining.compareAndSet(false, true)) {
            return;
        }
        try {
            expireAmbiguousAttempts();
            List<Target> targets = jdbc.query("""
                    SELECT seller_id, order_id FROM seller_order_notifications
                    WHERE status = 'QUEUED' ORDER BY created_at, order_id LIMIT 20
                    """, (rs, index) -> new Target(rs.getObject("seller_id", UUID.class),
                            rs.getObject("order_id", UUID.class)));
            targets.forEach(target -> dispatch(target.sellerId(), target.orderId()));
        } catch (RuntimeException exception) {
            marker("FAILED", null, null, "UNKNOWN", "DISPATCH_STORAGE_UNAVAILABLE", System.nanoTime());
        } finally {
            draining.set(false);
        }
    }

    public void dispatch(UUID sellerId, UUID orderId) {
        long started = System.nanoTime();
        TraceContext context = traceContext(sellerId, orderId);
        String originChannel = context.originChannel();
        boolean claimed;
        try {
            // This commit precedes all provider calls. Crash recovery never reclaims SENDING.
            claimed = Boolean.TRUE.equals(independentTransaction.execute(status -> jdbc.update("""
                    UPDATE seller_order_notifications SET status = 'SENDING', updated_at = now()
                    WHERE seller_id = ? AND order_id = ? AND status = 'QUEUED'
                    """, sellerId, orderId) == 1));
        } catch (RuntimeException exception) {
            marker("FAILED", sellerId, orderId, originChannel, "CLAIM_STORAGE_UNAVAILABLE", started);
            return;
        }
        if (!claimed) {
            trace(context.status() == null ? "SELLER_NOTIFICATION_ELIGIBILITY" : "SELLER_NOTIFICATION_DUPLICATE_SKIPPED",
                    "SKIPPED", sellerId, orderId, originChannel,
                    context.status() == null ? "OWNED_RESERVATION_NOT_FOUND" : "RESERVATION_NOT_CLAIMABLE", started);
            return;
        }

        boolean providerAccepted = false;
        try {
            NotificationData data = load(sellerId, orderId);
            // The committed reservation proves confirmation; later shipping/cancellation cannot erase that event.
            if (data == null) {
                finish(sellerId, orderId, "SKIPPED", "OWNED_ORDER_NOT_FOUND", originChannel, started);
                return;
            }
            originChannel = knownOriginChannel(data.originChannel());
            String phone = PhoneNumberUtils.normalize(data.personalPhone());
            if (!StringUtils.hasText(phone)) {
                finish(sellerId, orderId, "SKIPPED", "SELLER_PHONE_MISSING", originChannel, started);
                return;
            }
            if (!PhoneNumberUtils.isValid(phone)) {
                finish(sellerId, orderId, "SKIPPED", "SELLER_PHONE_INVALID", originChannel, started);
                return;
            }
            trace("SELLER_NOTIFICATION_TARGET_RESOLVED", "RESOLVED", sellerId, orderId, originChannel,
                    "SELLER_PERSONAL_PHONE", started);
            if (!"READY".equals(data.whatsappStatus()) || !StringUtils.hasText(data.instanceName())) {
                finish(sellerId, orderId, "SKIPPED", "WHATSAPP_NOT_CONNECTED", originChannel, started);
                return;
            }
            if (transport.isMockDeliveryMode()) {
                finish(sellerId, orderId, "SKIPPED", "MOCK_PROVIDER", originChannel, started);
                return;
            }
            Optional<String> connectedNumber;
            try {
                connectedNumber = transport.getConnectedSenderNumber(sellerId, data.instanceName());
            } catch (RuntimeException exception) {
                finish(sellerId, orderId, "SKIPPED", "WHATSAPP_OWNER_UNAVAILABLE", originChannel, started);
                return;
            }
            if (connectedNumber.isEmpty()) {
                finish(sellerId, orderId, "SKIPPED", "WHATSAPP_OWNER_UNKNOWN", originChannel, started);
                return;
            }
            if (phone.equals(PhoneNumberUtils.normalize(connectedNumber.get()))) {
                finish(sellerId, orderId, "SKIPPED", "SELF_NUMBER", originChannel, started);
                return;
            }
            trace("SELLER_NOTIFICATION_ELIGIBILITY", "ELIGIBLE", sellerId, orderId, originChannel,
                    "CONNECTED_DISTINCT_SELLER_TARGET", started);
            trace("SELLER_NOTIFICATION_SEND_STARTED", "SENDING", sellerId, orderId, originChannel,
                    "COMMITTED_RESERVATION_CLAIMED", started);
            providerAccepted = transport.sendTextMessageOnce(sellerId, data.instanceName(), phone, message(data));
            finish(sellerId, orderId, providerAccepted ? "SENT" : "SKIPPED",
                    providerAccepted ? "PROVIDER_ACCEPTED" : "MOCK_PROVIDER", originChannel, started);
        } catch (RuntimeException exception) {
            // Never print provider exceptions: they may contain request/response content or credentials.
            try {
                finish(sellerId, orderId, "FAILED", providerAccepted
                        ? "ACCEPTANCE_NOT_RECORDED" : "PROVIDER_DELIVERY_UNKNOWN", originChannel, started);
            } catch (RuntimeException storageFailure) {
                marker("FAILED", sellerId, orderId, originChannel, "RESULT_STORAGE_UNAVAILABLE", started);
                // Leave SENDING durable; expiry is terminal and does not resend.
            }
        }
    }

    private NotificationData load(UUID sellerId, UUID orderId) {
        return jdbc.query("""
                SELECT o.order_number, o.delivery_name, o.total_amount, o.currency,
                       s.personal_phone, s.whatsapp_status, s.whatsapp_instance_name, c.channel AS origin_channel,
                       (SELECT COALESCE(SUM(i.quantity), 0) FROM order_items i WHERE i.order_id = o.id) item_count
                FROM orders o JOIN sellers s ON s.id = o.seller_id
                LEFT JOIN conversations c ON c.id = o.conversation_id AND c.seller_id = o.seller_id
                WHERE o.id = ? AND o.seller_id = ?
                """, (rs, index) -> new NotificationData(rs.getObject("order_number", Long.class), rs.getString("delivery_name"),
                        rs.getBigDecimal("total_amount"), rs.getString("currency"),
                        rs.getString("personal_phone"), rs.getString("whatsapp_status"),
                        rs.getString("whatsapp_instance_name"), rs.getLong("item_count"),
                        knownOriginChannel(rs.getString("origin_channel"))), orderId, sellerId)
                .stream().findFirst().orElse(null);
    }

    private void finish(UUID sellerId, UUID orderId, String result, String reason, String originChannel, long started) {
        if ("SKIPPED".equals(result)) {
            trace("SELLER_NOTIFICATION_ELIGIBILITY", "SKIPPED", sellerId, orderId, originChannel, reason, started);
        }
        Boolean updated = independentTransaction.execute(status -> jdbc.update("""
                UPDATE seller_order_notifications SET status = ?, reason = ?, updated_at = now()
                WHERE seller_id = ? AND order_id = ? AND status = 'SENDING'
                """, result, reason, sellerId, orderId) == 1);
        if (Boolean.TRUE.equals(updated)) {
            marker(result, sellerId, orderId, originChannel, reason, started);
        }
    }

    private void expireAmbiguousAttempts() {
        List<Target> expired = independentTransaction.execute(status -> jdbc.query("""
                UPDATE seller_order_notifications SET status = 'FAILED', reason = 'DELIVERY_RESULT_UNKNOWN', updated_at = now()
                WHERE status = 'SENDING' AND updated_at < now() - interval '5 minutes'
                RETURNING seller_id, order_id
                """, (rs, index) -> new Target(rs.getObject("seller_id", UUID.class),
                        rs.getObject("order_id", UUID.class))));
        if (expired != null) {
            expired.forEach(target -> marker("FAILED", target.sellerId(), target.orderId(),
                    traceContext(target.sellerId(), target.orderId()).originChannel(),
                    "DELIVERY_RESULT_UNKNOWN", System.nanoTime()));
        }
    }

    /** Trace reads are seller scoped and cannot turn a logging failure into a delivery failure. */
    private TraceContext traceContext(UUID sellerId, UUID orderId) {
        try {
            return jdbc.query("""
                    SELECT n.status, c.channel AS origin_channel
                    FROM seller_order_notifications n JOIN orders o ON o.id = n.order_id AND o.seller_id = n.seller_id
                    LEFT JOIN conversations c ON c.id = o.conversation_id AND c.seller_id = o.seller_id
                    WHERE n.order_id = ? AND n.seller_id = ?
                    """, (rs, index) -> new TraceContext(knownOriginChannel(rs.getString("origin_channel")),
                            rs.getString("status")), orderId, sellerId)
                    .stream().findFirst().orElse(new TraceContext("UNKNOWN", null));
        } catch (RuntimeException exception) {
            return new TraceContext("UNKNOWN", null);
        }
    }

    private static String knownOriginChannel(String channel) {
        return "WHATSAPP".equals(channel) || "INSTAGRAM".equals(channel) ? channel : "UNKNOWN";
    }

    private static String message(NotificationData data) {
        StringBuilder text = new StringBuilder("✅ Nouvelle commande confirmée");
        if (data.orderNumber() != null) {
            text.append("\nCommande : #CMD-").append(String.format("%06d", data.orderNumber()));
        }
        if (StringUtils.hasText(data.customerName())) {
            text.append("\nClient : ").append(data.customerName().replaceAll("[\\r\\n]", " ").strip());
        }
        if (data.itemCount() > 0) {
            text.append("\nArticles : ").append(data.itemCount());
        }
        if (data.total() != null && StringUtils.hasText(data.currency())) {
            text.append("\nTotal : ").append(data.total().stripTrailingZeros().toPlainString())
                    .append(' ').append(data.currency());
        }
        return text.append("\n\nOuvrez SmartTijara pour voir les détails.").toString();
    }

    private static void marker(String status, UUID sellerId, UUID orderId, String originChannel, String reason, long started) {
        // Preserve the historical marker names and channel field for existing safe collectors.
        trace("SELLER_ORDER_NOTIFICATION_" + status, status, sellerId, orderId, originChannel, reason, started);
    }

    private static void trace(String stage, String result, UUID sellerId, UUID orderId, String originChannel,
            String reason, long started) {
        long latencyMs = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
        log.info("{} seller_id={} order_id={} origin_channel={} notification_channel=WHATSAPP channel=WHATSAPP correlation_id={} result={} reason={} latency_ms={}",
                stage, sellerId, orderId, knownOriginChannel(originChannel), orderId, result, reason, latencyMs);
    }

    private record Target(UUID sellerId, UUID orderId) {}
    private record TraceContext(String originChannel, String status) {}
    private record NotificationData(Long orderNumber, String customerName, BigDecimal total,
            String currency, String personalPhone, String whatsappStatus, String instanceName, long itemCount, String originChannel) {}
}
