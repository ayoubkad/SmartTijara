package com.smarttijara.conversation;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Slf4j
@Component
@RequiredArgsConstructor
public class ConversationSseBroker {

    private static final long SSE_TIMEOUT_MILLIS = 30L * 60L * 1_000L;
    private static final String INITIAL_STREAM_ID = "0-0";

    private final StringRedisTemplate redisTemplate;
    private final Map<UUID, CopyOnWriteArrayList<SseEmitter>> emittersBySeller = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastStreamIdBySeller = new ConcurrentHashMap<>();

    public SseEmitter register(UUID sellerId) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        emittersBySeller.computeIfAbsent(sellerId, ignored -> new CopyOnWriteArrayList<>()).add(emitter);
        lastStreamIdBySeller.putIfAbsent(sellerId, INITIAL_STREAM_ID);

        emitter.onCompletion(() -> remove(sellerId, emitter));
        emitter.onTimeout(() -> remove(sellerId, emitter));
        emitter.onError(error -> remove(sellerId, emitter));

        try {
            emitter.send(SseEmitter.event().name("connected").data("{\"status\":\"ok\"}").reconnectTime(2_000L));
        } catch (IOException exception) {
            remove(sellerId, emitter);
        }

        return emitter;
    }

    @Scheduled(fixedDelay = 1_000L)
    void pollStreams() {
        for (UUID sellerId : emittersBySeller.keySet()) {
            List<SseEmitter> emitters = emittersBySeller.get(sellerId);
            if (emitters == null || emitters.isEmpty()) {
                continue;
            }

            String streamKey = streamKey(sellerId);
            String lastStreamId = lastStreamIdBySeller.getOrDefault(sellerId, INITIAL_STREAM_ID);
            try {
                List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                        StreamReadOptions.empty().count(50),
                        StreamOffset.create(streamKey, ReadOffset.from(lastStreamId))
                );
                if (records == null || records.isEmpty()) {
                    continue;
                }

                for (MapRecord<String, Object, Object> record : records) {
                    lastStreamIdBySeller.put(sellerId, record.getId().getValue());
                    Object payload = record.getValue().get("payload");
                    if (payload == null) {
                        payload = record.getValue().get("data");
                    }
                    if (payload != null) {
                        send(sellerId, "conversation", payload.toString());
                    }
                }
            } catch (Exception exception) {
                log.debug("Could not poll inbox stream sellerId={} error={}", sellerId, exception.getMessage());
            }
        }
    }

    @Scheduled(fixedDelay = 25_000L)
    void heartbeat() {
        for (UUID sellerId : emittersBySeller.keySet()) {
            send(sellerId, "heartbeat", "{}");
        }
    }

    private void send(UUID sellerId, String eventName, String payload) {
        List<SseEmitter> emitters = emittersBySeller.get(sellerId);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(payload).reconnectTime(2_000L));
            } catch (IOException exception) {
                remove(sellerId, emitter);
                emitter.completeWithError(exception);
            }
        }
    }

    private void remove(UUID sellerId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> emitters = emittersBySeller.get(sellerId);
        if (emitters == null) {
            return;
        }

        emitters.remove(emitter);
        if (emitters.isEmpty()) {
            emittersBySeller.remove(sellerId);
            lastStreamIdBySeller.remove(sellerId);
        }
    }

    static String streamKey(UUID sellerId) {
        return "stream:inbox:" + sellerId;
    }
}
