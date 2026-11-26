package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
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

    @Test
    void malformedPubSubDoesNotLogPrivatePayloadOrParserException() {
        Logger logger = (Logger) LoggerFactory.getLogger(ConversationSseBroker.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        logger.addAppender(captured);
        try (var emitters = mockConstruction(SseEmitter.class, (emitter, context) -> captureCallbacks(emitter))) {
            broker.register(UUID.randomUUID());
            ArgumentCaptor<MessageListener> subscriber = ArgumentCaptor.forClass(MessageListener.class);
            verify(listeners).addMessageListener(subscriber.capture(), any(ChannelTopic.class));
            Message malformed = mock(Message.class);
            when(malformed.getBody()).thenReturn("{\"payload\":syntheticPrivateCustomerMarker}".getBytes(StandardCharsets.UTF_8));
            subscriber.getValue().onMessage(malformed, null);

            assertThat(captured.list).hasSize(1);
            assertThat(captured.list.getFirst().getFormattedMessage())
                    .contains("errorType=JsonParseException")
                    .doesNotContain("syntheticPrivateCustomerMarker", "payload");
            assertThat(captured.list.getFirst().getThrowableProxy()).isNull();
            assertThat(active()).isEqualTo(1); // Invalid input does not drop a healthy subscriber.
        } finally {
            logger.detachAppender(captured);
            captured.stop();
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

    static final class Callbacks {
        private Runnable completion;
        private Runnable timeout;
        private Consumer<Throwable> error;
    }
}
