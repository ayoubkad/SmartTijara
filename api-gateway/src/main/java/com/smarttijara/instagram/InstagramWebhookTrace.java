package com.smarttijara.instagram;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;

/** Temporary diagnostics only: fixed classifications, generated IDs and timestamps, never provider data. */
@Slf4j
public final class InstagramWebhookTrace {
    private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();

    private InstagramWebhookTrace() {}

    public enum Stage {
        WEBHOOK_AUTHENTICATED, WEBHOOK_PAYLOAD_PARSED, WEBHOOK_EVENT_CLASSIFIED,
        ACCOUNT_RESOLUTION, SELLER_RESOLUTION, WEBHOOK_EVENT_SKIPPED, INBOX_PERSISTENCE
    }

    public enum Result {
        ACCEPTED, PARSED, INVALID, EMPTY_ENVELOPE, MESSAGE_EVENT, SELF_MESSAGE_EVENT, ECHO_MESSAGE_EVENT, DELETED_MESSAGE_EVENT,
        NON_MESSAGE_MESSAGING_EVENT, CHANGES_MESSAGES_EVENT, CHANGES_OTHER_EVENT, NO_EVENTS,
        FOUND, NOT_FOUND, INELIGIBLE, SKIPPED, SAVED, DUPLICATE, FAILED
    }

    public enum Reason {
        NONE, INVALID_ENVELOPE, UNKNOWN_ACCOUNT, DISCONNECTED_INTEGRATION, EXPIRED_TOKEN,
        NO_MESSAGING_EVENTS, NO_MESSAGE, ECHO, DELETED, SELF, INVALID_ADDRESSING,
        INVALID_MESSAGE_ID, EMPTY_CONTENT, INVALID_TIMESTAMP, PERSISTENCE_ERROR, INACTIVE_SOURCE
    }

    public record Context(UUID requestId, Instant authenticatedAt, long startedNanos) {
        public Context { Objects.requireNonNull(requestId); Objects.requireNonNull(authenticatedAt); }
    }

    public static Scope start(UUID requestId) {
        return resume(new Context(requestId, Instant.now(), System.nanoTime()));
    }

    public static Scope resume(Context context) {
        Context previous = CURRENT.get();
        CURRENT.set(context);
        return new Scope(previous);
    }

    public static Context current() { return CURRENT.get(); }

    public static void step(Stage stage, Result result) { step(stage, result, Reason.NONE); }

    public static void step(Stage stage, Result result, Reason reason) {
        Context context = CURRENT.get();
        if (context == null) return;
        long elapsedMs = Math.max(0, (System.nanoTime() - context.startedNanos()) / 1_000_000);
        log.info("INSTAGRAM_{} request_id={} timestamp={} elapsed_ms={} {}={} reason={}", stage.name(),
                context.requestId(), Instant.now(), elapsedMs,
                stage == Stage.WEBHOOK_EVENT_CLASSIFIED ? "event_type" : "result", result.name(), reason.name());
    }

    public static final class Scope implements AutoCloseable {
        private final Context previous;
        private Scope(Context previous) { this.previous = previous; }
        @Override public void close() {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
