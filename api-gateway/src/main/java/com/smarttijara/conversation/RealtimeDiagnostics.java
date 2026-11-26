package com.smarttijara.conversation;

import com.smarttijara.common.LogSanitizer;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Opt-in development timing. Never records content, credentials, phones or URLs. */
public final class RealtimeDiagnostics {

    private static final Logger LOG = LoggerFactory.getLogger(RealtimeDiagnostics.class);
    public static final String RECEIVED_AT_ATTRIBUTE = RealtimeDiagnostics.class.getName() + ".receivedAt";

    private RealtimeDiagnostics() {
    }

    public static boolean enabled() {
        return Boolean.getBoolean("smarttijara.realtime.diagnostics")
                || "true".equalsIgnoreCase(System.getenv("SMARTTIJARA_REALTIME_DIAGNOSTICS"));
    }

    public static void mark(String stage, UUID sellerId, String messageId) {
        mark(stage, sellerId, messageId, System.currentTimeMillis());
    }

    public static void mark(String stage, UUID sellerId, String messageId, long epochMillis) {
        if (enabled() && sellerId != null && messageId != null && !messageId.isBlank()) {
            LOG.info("realtime_timing stage={} sellerId={} messageId={} epochMillis={}",
                    stage, sellerId, LogSanitizer.sanitize(messageId), epochMillis);
        }
    }
}
