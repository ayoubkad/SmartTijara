package com.smarttijara.conversation;

import com.smarttijara.common.LogSanitizer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.EnumMap;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Slf4j
@Component
public class ConversationSseBroker {

    private static final long SSE_TIMEOUT_MILLIS = 30L * 60L * 1_000L;
    private static final long RECONNECT_TIME_MILLIS = 2_000L;

    private final StringRedisTemplate redisTemplate;
    private final RedisMessageListenerContainer listenerContainer;
    private final ObjectMapper objectMapper;
    private final Counter openedCounter;
    private final Map<CloseReason, Counter> closedCounters = new EnumMap<>(CloseReason.class);
    private final AtomicInteger activeConnections = new AtomicInteger();
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> emittersBySeller = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, MessageListener> activeListeners = new ConcurrentHashMap<>();

    public ConversationSseBroker(StringRedisTemplate redisTemplate,
                                 RedisMessageListenerContainer listenerContainer,
                                 ObjectMapper objectMapper,
                                 MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.listenerContainer = listenerContainer;
        this.objectMapper = objectMapper;
        openedCounter = Counter.builder("gateway.sse.opened")
                .description("Conversation SSE connections registered")
                .register(meterRegistry);
        Gauge.builder("gateway.sse.active", activeConnections, AtomicInteger::get)
                .description("Currently registered conversation SSE connections")
                .register(meterRegistry);
        for (CloseReason reason : CloseReason.values()) {
            closedCounters.put(reason, Counter.builder("gateway.sse.closed")
                    .description("Conversation SSE connections removed")
                    .tag("reason", reason.name().toLowerCase(java.util.Locale.ROOT))
                    .register(meterRegistry));
        }
    }

    public SseEmitter register(UUID sellerId) {
        return register(sellerId, null);
    }

    public SseEmitter register(UUID sellerId, String lastEventId) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        addEmitter(sellerId, emitter);

        emitter.onCompletion(() -> remove(sellerId, emitter, CloseReason.COMPLETION));
        emitter.onTimeout(() -> remove(sellerId, emitter, CloseReason.TIMEOUT));
        emitter.onError(error -> remove(sellerId, emitter, CloseReason.ERROR));

        try {
            emitter.send(SseEmitter.event()
                    .name("connected")
                    .data("{\"status\":\"ok\"}")
                    .reconnectTime(RECONNECT_TIME_MILLIS));
            if (StringUtils.hasText(lastEventId)) {
                replayMissed(sellerId, lastEventId, emitter);
            }
        } catch (IOException exception) {
            remove(sellerId, emitter, CloseReason.SEND_FAILURE);
        }

        return emitter;
    }

    @Scheduled(fixedDelay = 25_000L)
    void heartbeat() {
        for (UUID sellerId : emittersBySeller.keySet()) {
            send(sellerId, "heartbeat", "{}");
        }
    }

    private void send(UUID sellerId, String eventName, String payload) {
        send(sellerId, eventName, payload, null);
    }

    private void send(UUID sellerId, String eventName, String payload, String recordId) {
        List<SseEmitter> emitters = emittersBySeller.get(sellerId);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        for (SseEmitter emitter : emitters) {
            sendToEmitter(sellerId, emitter, eventName, payload, recordId);
        }
    }

    private void addEmitter(UUID sellerId, SseEmitter emitter) {
        activeListeners.compute(sellerId, (id, listener) -> {
            MessageListener activeListener = listener;
            if (activeListener == null) {
                activeListener = createListener(id);
                listenerContainer.addMessageListener(activeListener, new ChannelTopic(pubSubChannel(id)));
            }
            emittersBySeller.computeIfAbsent(id, ignored -> new CopyOnWriteArrayList<>()).add(emitter);
            activeConnections.incrementAndGet();
            openedCounter.increment();
            return activeListener;
        });
    }

    private MessageListener createListener(UUID sellerId) {
        return (message, pattern) -> handleMessage(sellerId, message);
    }

    private void handleMessage(UUID sellerId, Message message) {
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        try {
            JsonNode event = objectMapper.readTree(body);
            String recordId = textOrEmpty(event.get("id"));
            String eventName = StringUtils.hasText(textOrEmpty(event.get("event")))
                    ? textOrEmpty(event.get("event"))
                    : "conversation";
            String payload = payloadFrom(event);
            if (payload == null) {
                log.debug("Received inbox Pub/Sub event without payload sellerId={}", sellerId);
                return;
            }
            send(sellerId, eventName, payload, recordId);
        } catch (Exception exception) {
            // Parser diagnostics can contain customer payload fragments.
            log.warn("Could not handle inbox Pub/Sub event sellerId={} errorType={}",
                    sellerId, exception.getClass().getSimpleName());
        }
    }

    private void replayMissed(UUID sellerId, String lastEventId, SseEmitter emitter) {
        try {
            List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                    StreamReadOptions.empty().count(1_000L),
                    StreamOffset.create(streamKey(sellerId), ReadOffset.from(lastEventId))
            );
            if (records == null || records.isEmpty()) {
                return;
            }

            for (MapRecord<String, Object, Object> record : records) {
                String payload = payloadFrom(record.getValue());
                if (payload != null) {
                    String recordId = record.getId() != null ? record.getId().getValue() : "";
                    Object eventName = record.getValue().get("event");
                    sendToEmitter(sellerId, emitter, eventName != null ? eventName.toString() : "conversation", payload, recordId);
                }
            }
        } catch (Exception exception) {
            log.warn("Could not replay inbox stream sellerId={} lastEventId={} error={}",
                    sellerId, LogSanitizer.sanitize(lastEventId), exception.getMessage());
        }
    }

    private void sendToEmitter(UUID sellerId, SseEmitter emitter, String eventName, String payload, String recordId) {
        try {
            SseEmitter.SseEventBuilder event = SseEmitter.event()
                    .name(eventName)
                    .data(payload)
                    .reconnectTime(RECONNECT_TIME_MILLIS);
            if (StringUtils.hasText(recordId)) {
                event.id(recordId);
            }
            emitter.send(event);
            if (RealtimeDiagnostics.enabled() && "message".equals(eventName)) {
                JsonNode message = objectMapper.readTree(payload).path("message");
                RealtimeDiagnostics.mark("sse_sent_at", sellerId, message.path("id").asText(null));
            }
        } catch (Exception exception) {
            remove(sellerId, emitter, CloseReason.SEND_FAILURE);
            emitter.completeWithError(exception);
        }
    }

    private void remove(UUID sellerId, SseEmitter emitter, CloseReason reason) {
        activeListeners.computeIfPresent(sellerId, (id, listener) -> {
            CopyOnWriteArrayList<SseEmitter> emitters = emittersBySeller.get(id);
            if (emitters != null && emitters.remove(emitter)) {
                activeConnections.decrementAndGet();
                closedCounters.get(reason).increment();
            }
            if (emitters == null || emitters.isEmpty()) {
                listenerContainer.removeMessageListener(listener);
                emittersBySeller.remove(id);
                return null;
            }
            return listener;
        });
    }

    private enum CloseReason { COMPLETION, TIMEOUT, ERROR, SEND_FAILURE }

    private static String payloadFrom(JsonNode event) {
        JsonNode payload = event.get("payload");
        if (payload == null || payload.isNull()) {
            payload = event.get("data");
        }
        if (payload == null || payload.isNull()) {
            return null;
        }
        return payload.isTextual() ? payload.asText() : payload.toString();
    }

    private static String payloadFrom(Map<Object, Object> value) {
        Object payload = value.get("payload");
        if (payload == null) {
            payload = value.get("data");
        }
        return payload != null ? payload.toString() : null;
    }

    private static String textOrEmpty(JsonNode node) {
        return node != null && !node.isNull() ? node.asText("") : "";
    }

    private static String pubSubChannel(UUID sellerId) {
        return ConversationStreamConstants.PUB_CHANNEL_PREFIX + sellerId;
    }

    static String streamKey(UUID sellerId) {
        return ConversationStreamConstants.STREAM_KEY_PREFIX + sellerId;
    }
}
