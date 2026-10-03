package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class ConversationSseBrokerTest {
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final RedisMessageListenerContainer listeners = mock(RedisMessageListenerContainer.class);
    private final List<Callbacks> callbacks = new ArrayList<>();
    private ConversationSseBroker broker;

    @BeforeEach
    void setup() {
        broker = new ConversationSseBroker(mock(StringRedisTemplate.class), listeners, new ObjectMapper(), meters);
    }

    @AfterEach
    void cleanup() { meters.close(); }

    @Test
    void connectionsShareListenerAndEachCloseIsCountedOnce() {
        UUID sellerId = UUID.randomUUID();
        try (var emitters = mockConstruction(SseEmitter.class, (emitter, context) -> captureCallbacks(emitter))) {
            broker.register(sellerId);
            broker.register(sellerId);
            assertThat(active()).isEqualTo(2);
            assertThat(meters.get("gateway.sse.opened").counter().count()).isEqualTo(2);
            verify(listeners).addMessageListener(any(MessageListener.class),
                    eq(new ChannelTopic(ConversationStreamConstants.PUB_CHANNEL_PREFIX + sellerId)));

            callbacks.getFirst().completion.run();
            callbacks.getFirst().error.accept(new IOException("late completion error"));
            callbacks.getFirst().timeout.run();
            assertThat(active()).isEqualTo(1);
            verify(listeners, times(0)).removeMessageListener(any(MessageListener.class));
            callbacks.getLast().completion.run();
            assertThat(active()).isZero();
            assertThat(closed("completion")).isEqualTo(2);
            assertThat(closed("error")).isZero();
            assertThat(closed("timeout")).isZero();
            verify(listeners).removeMessageListener(any(MessageListener.class));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"timeout", "error"})
    void callbackClosesHaveBoundedReasonsAndAllowReconnect(String reason) {
        UUID sellerId = UUID.randomUUID();
        try (var emitters = mockConstruction(SseEmitter.class, (emitter, context) -> captureCallbacks(emitter))) {
            broker.register(sellerId);
            if ("timeout".equals(reason)) callbacks.getFirst().timeout.run();
            else callbacks.getFirst().error.accept(new IOException("connection reset"));
            assertThat(active()).isZero();
            assertThat(closed(reason)).isEqualTo(1);
            broker.register(sellerId);
            assertThat(active()).isEqualTo(1);
            verify(listeners, times(2)).addMessageListener(any(MessageListener.class), any(ChannelTopic.class));
            assertThat(meters.getMeters()).allSatisfy(meter ->
                    assertThat(meter.getId().getTags()).allSatisfy(tag -> assertThat(tag.getKey()).isEqualTo("reason")));
        }
    }

    @Test
    void failedInitialSendRemovesConnectionAndListener() {
        try (var emitters = mockConstruction(SseEmitter.class, (emitter, context) -> {
            captureCallbacks(emitter);
            doAnswer(invocation -> { throw new IOException("connection reset"); })
                    .when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        })) {
            broker.register(UUID.randomUUID());
            assertThat(active()).isZero();
            assertThat(closed("send_failure")).isEqualTo(1);
            callbacks.getFirst().completion.run();
            assertThat(closed("completion")).isZero();
            verify(listeners).removeMessageListener(any(MessageListener.class));
        }
    }

    private void captureCallbacks(SseEmitter emitter) {
        Callbacks captured = new Callbacks();
        callbacks.add(captured);
        doAnswer(invocation -> { captured.completion = invocation.getArgument(0); return null; })
                .when(emitter).onCompletion(any(Runnable.class));
        doAnswer(invocation -> { captured.timeout = invocation.getArgument(0); return null; })
                .when(emitter).onTimeout(any(Runnable.class));
        doAnswer(invocation -> { captured.error = invocation.getArgument(0); return null; })
                .when(emitter).onError(any(Consumer.class));
    }

    private double active() { return meters.get("gateway.sse.active").gauge().value(); }
    private double closed(String reason) { return meters.get("gateway.sse.closed").tag("reason", reason).counter().count(); }

    private static final class Callbacks {
        private Runnable completion;
        private Runnable timeout;
        private Consumer<Throwable> error;
    }
}
