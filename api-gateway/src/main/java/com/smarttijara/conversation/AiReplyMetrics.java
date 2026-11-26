package com.smarttijara.conversation;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Transport acceptance counters on the existing gateway registry, never queue acknowledgments. */
@Component
@RequiredArgsConstructor
public class AiReplyMetrics {
    private final MeterRegistry registry;

    public void sent(String channel, AiReplyMetadata metadata) {
        if (metadata.degraded()) registry.counter("smarttijara.ai.fallback.sent", "channel", channel,
                "failure_category", metadata.failureCategory()).increment();
    }

    public void failed(String channel, AiReplyMetadata metadata) {
        if (metadata.degraded()) registry.counter("smarttijara.ai.fallback.send.failed", "channel", channel,
                "failure_category", metadata.failureCategory()).increment();
    }
}
