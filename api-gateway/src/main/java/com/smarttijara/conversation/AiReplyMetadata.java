package com.smarttijara.conversation;

import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Safe generation classification, distinct from provider delivery status. */
public record AiReplyMetadata(String generationOutcome, String failureCategory) {
    private static final Set<String> SAFE_DEGRADED = Set.of("QUOTA_OR_RATE_LIMIT", "TEMPORARY_PROVIDER_ERROR",
            "TIMEOUT", "INVALID_RESPONSE");
    public static final AiReplyMetadata LEGACY = new AiReplyMetadata(null, null);

    public static AiReplyMetadata from(String outcome, String category) {
        if (outcome == null && category == null) return LEGACY;
        if ("SUCCESS".equals(outcome) && category == null) return new AiReplyMetadata(outcome, null);
        if ("DEGRADED".equals(outcome) && category != null && SAFE_DEGRADED.contains(category))
            return new AiReplyMetadata(outcome, category);
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_AI_GENERATION_METADATA");
    }

    public boolean degraded() { return "DEGRADED".equals(generationOutcome); }
    public boolean legacy() { return generationOutcome == null; }
}
