package com.smarttijara.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.conversation.ConversationService;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class LiveChatDebouncer {

    private static final String BUFFER_KEY_PREFIX = "livechat:buffer:";
    private static final String TIMER_KEY_PREFIX = "livechat:timer:";
    private static final String LOCK_KEY_PREFIX = "livechat:lock:";
    private static final String WAIT_SENTINEL = "__WAIT__";
    private static final long DEBOUNCE_MS = 2500;
    private static final long LOCK_RETRY_MS = 100;
    private static final Duration BUFFER_TTL = Duration.ofMinutes(5);
    private static final Duration LOCK_TTL = Duration.ofSeconds(10);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AiServiceClient aiServiceClient;
    private final ConversationService conversationService;
    private final SellerRepository sellerRepository;
    private final ThreadPoolTaskExecutor aiCallExecutor;
    private final ScheduledExecutorService debounceScheduler;
    /** One local wake-up per conversation; Redis remains the cross-replica source of truth. */
    private final ConcurrentMap<DebounceKey, Boolean> scheduledFlushes = new ConcurrentHashMap<>();

    public LiveChatDebouncer(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            AiServiceClient aiServiceClient,
            ConversationService conversationService,
            SellerRepository sellerRepository,
            @Qualifier("aiCallExecutor") ThreadPoolTaskExecutor aiCallExecutor,
            @Qualifier("liveChatDebounceScheduler") ScheduledExecutorService debounceScheduler
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.aiServiceClient = aiServiceClient;
        this.conversationService = conversationService;
        this.sellerRepository = sellerRepository;
        this.aiCallExecutor = aiCallExecutor;
        this.debounceScheduler = debounceScheduler;
    }

    private static final String PUSH_AND_TOUCH_DEADLINE_LUA =
            "local now = redis.call('TIME'); " +
            "local now_ms = (now[1] * 1000) + math.floor(now[2] / 1000); " +
            "local deadline_ms = now_ms + tonumber(ARGV[3]); " +
            "redis.call('RPUSH', KEYS[1], ARGV[1]); " +
            "redis.call('PEXPIRE', KEYS[1], ARGV[2]); " +
            "redis.call('SET', KEYS[2], tostring(deadline_ms), 'PX', ARGV[2]); " +
            "return tostring(deadline_ms);";

    private static final String FLUSH_IF_DUE_LUA =
            "local now = redis.call('TIME'); " +
            "local now_ms = (now[1] * 1000) + math.floor(now[2] / 1000); " +
            "local deadline = redis.call('GET', KEYS[2]); " +
            "if deadline then " +
            "  local deadline_ms = tonumber(deadline); " +
            "  if deadline_ms and deadline_ms > now_ms then " +
            "    return {ARGV[1], tostring(deadline_ms - now_ms)}; " +
            "  end; " +
            "end; " +
            "local messages = redis.call('LRANGE', KEYS[1], 0, -1); " +
            "if #messages > 0 then " +
            "  redis.call('DEL', KEYS[1]); " +
            "  redis.call('DEL', KEYS[2]); " +
            "end; " +
            "return messages;";

    private static final String RELEASE_LOCK_LUA =
            "if redis.call('GET', KEYS[1]) == ARGV[1] then " +
            "  return redis.call('DEL', KEYS[1]); " +
            "end; " +
            "return 0;";

    public void debounce(InternalChatController.LogMessageRequest request) {
        String bufferKey = BUFFER_KEY_PREFIX + request.sellerId() + ":" + request.phone();
        String timerKey = TIMER_KEY_PREFIX + request.sellerId() + ":" + request.phone();

        try {
            String json = objectMapper.writeValueAsString(request);
            
            redisTemplate.execute(
                    new DefaultRedisScript<>(PUSH_AND_TOUCH_DEADLINE_LUA, String.class),
                    List.of(bufferKey, timerKey),
                    json, 
                    String.valueOf(BUFFER_TTL.toMillis()),
                    String.valueOf(DEBOUNCE_MS)
            );

            log.info("⏱️ Touched sliding debounce window for sellerId={} phone={}",
                    request.sellerId(), LogSanitizer.sanitize(request.phone()));

            scheduleFlush(request.sellerId(), request.phone(), DEBOUNCE_MS);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize message for debouncing errorType={}", e.getClass().getSimpleName());
        } catch (Exception e) {
            log.error("Failed to enqueue live chat message for debouncing sellerId={} phone={} errorType={}",
                    request.sellerId(), LogSanitizer.sanitize(request.phone()), e.getClass().getSimpleName());
        }
    }

    private void scheduleFlush(UUID sellerId, String phone, long delayMs) {
        long safeDelayMs = Math.max(1, delayMs);
        DebounceKey key = new DebounceKey(sellerId, phone);
        if (scheduledFlushes.putIfAbsent(key, Boolean.TRUE) != null) {
            return;
        }
        try {
            debounceScheduler.schedule(() -> {
                scheduledFlushes.remove(key);
                flushIfDue(sellerId, phone);
            }, safeDelayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException rejected) {
            scheduledFlushes.remove(key);
            log.warn("Debounce scheduler saturated sellerId={} phone={}",
                    sellerId, LogSanitizer.sanitize(phone));
        }
    }

    private void flushIfDue(UUID sellerId, String phone) {
        FlushResult flushResult;

        try {
            flushResult = drainDueMessages(sellerId, phone);
        } catch (Exception e) {
            log.error("Error while checking debounced live chat buffer for sellerId={} phone={} errorType={}",
                    sellerId, LogSanitizer.sanitize(phone), e.getClass().getSimpleName());
            return;
        }

        if (flushResult.retryAfterMs() != null) {
            scheduleFlush(sellerId, phone, flushResult.retryAfterMs());
            return;
        }

        if (flushResult.rawMessages().isEmpty()) {
            return;
        }

        List<InternalChatController.LogMessageRequest> messages = flushResult.rawMessages().stream()
                .map(json -> {
                    try {
                        return objectMapper.readValue(json, InternalChatController.LogMessageRequest.class);
                    } catch (JsonProcessingException e) {
                        log.error("Failed to deserialize buffered message errorType={}", e.getClass().getSimpleName());
                        return null;
                    }
                })
                .filter(Objects::nonNull)
                .toList();

        if (messages.isEmpty()) {
            return;
        }

        String combinedContent = messages.stream()
                .map(InternalChatController.LogMessageRequest::content)
                .filter(StringUtils::hasText)
                .collect(Collectors.joining(" "));

        if (!StringUtils.hasText(combinedContent)) {
            return;
        }

        log.info("🚀 Flushing debounced messages (count={}) for sellerId={} phone={}",
                messages.size(), sellerId, LogSanitizer.sanitize(phone));

        InternalChatController.LogMessageRequest lastMessage = messages.get(messages.size() - 1);
        submitAiInference(
                sellerId,
                phone,
                combinedContent,
                lastMessage.conversationId(),
                lastMessage.messageId()
        );
    }

    private FlushResult drainDueMessages(UUID sellerId, String phone) {
        String bufferKey = BUFFER_KEY_PREFIX + sellerId + ":" + phone;
        String timerKey = TIMER_KEY_PREFIX + sellerId + ":" + phone;
        String lockKey = LOCK_KEY_PREFIX + sellerId + ":" + phone;
        String lockToken = UUID.randomUUID().toString();

        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, LOCK_TTL);
        if (!Boolean.TRUE.equals(acquired)) {
            return FlushResult.retryAfter(LOCK_RETRY_MS);
        }

        try {
            List<?> redisResult = redisTemplate.execute(
                    new DefaultRedisScript<>(FLUSH_IF_DUE_LUA, List.class),
                    List.of(bufferKey, timerKey),
                    WAIT_SENTINEL
            );

            if (redisResult == null || redisResult.isEmpty()) {
                return FlushResult.empty();
            }

            Object firstEntry = redisResult.get(0);
            if (WAIT_SENTINEL.equals(String.valueOf(firstEntry))) {
                Object rawDelayMs = redisResult.size() > 1 ? redisResult.get(1) : null;
                return FlushResult.retryAfter(parseWaitDelayMs(rawDelayMs));
            }

            List<String> rawMessages = redisResult.stream()
                    .filter(Objects::nonNull)
                    .map(Object::toString)
                    .toList();

            return FlushResult.flushed(rawMessages);
        } finally {
            releaseLock(lockKey, lockToken);
        }
    }

    private long parseWaitDelayMs(Object rawDelayMs) {
        if (rawDelayMs == null) {
            return DEBOUNCE_MS;
        }

        try {
            return Math.max(1, Long.parseLong(String.valueOf(rawDelayMs)));
        } catch (NumberFormatException e) {
            return DEBOUNCE_MS;
        }
    }

    private void releaseLock(String lockKey, String lockToken) {
        try {
            redisTemplate.execute(
                    new DefaultRedisScript<>(RELEASE_LOCK_LUA, Long.class),
                    List.of(lockKey),
                    lockToken
            );
        } catch (Exception e) {
            log.warn("Failed to release live chat debounce lock {} errorType={}", lockKey, e.getClass().getSimpleName());
        }
    }

    private void submitAiInference(
            UUID sellerId,
            String phone,
            String combinedContent,
            UUID conversationId,
            String messageId
    ) {
        try {
            CompletableFuture.runAsync(
                    () -> triggerAiInference(sellerId, phone, combinedContent, conversationId, messageId),
                    aiCallExecutor
            );
        } catch (RejectedExecutionException e) {
            log.error("AI executor rejected debounced inference for sellerId={} phone={} errorType={}",
                    sellerId, LogSanitizer.sanitize(phone), e.getClass().getSimpleName());
        }
    }

    private record FlushResult(List<String> rawMessages, Long retryAfterMs) {
        private static FlushResult empty() {
            return new FlushResult(List.of(), null);
        }

        private static FlushResult flushed(List<String> rawMessages) {
            return new FlushResult(rawMessages, null);
        }

        private static FlushResult retryAfter(long retryAfterMs) {
            return new FlushResult(List.of(), retryAfterMs);
        }
    }

    private record DebounceKey(UUID sellerId, String phone) {
    }

    private void triggerAiInference(
            UUID sellerId,
            String phone,
            String message,
            UUID conversationId,
            String messageId
    ) {
        try {
            String sellerName = sellerRepository.findById(sellerId)
                    .map(s -> s.getName())
                    .orElse("المتجر");

            AiModels.ChatRequest aiRequest = new AiModels.ChatRequest(
                    sellerId,
                    phone,
                    message,
                    sellerName,
                    conversationId,
                    messageId
            );

            AiModels.ChatResponse aiResponse = aiServiceClient.chat(aiRequest);
            
            if (aiResponse != null && StringUtils.hasText(aiResponse.agentReply())) {
                log.info("🤖 AI response received for debounced messages, recording reply...");
                conversationService.recordAiReply(sellerId, phone, aiResponse.agentReply());
            }
        } catch (Exception e) {
            log.error("Failed to trigger AI inference for debounced messages errorType={}", e.getClass().getSimpleName());
        }
    }
}
