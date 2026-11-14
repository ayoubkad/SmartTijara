package com.smarttijara.auth;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PromptResponse(
        @JsonInclude(JsonInclude.Include.ALWAYS) String customPrompt,
        Integer maxDiscountPercent,
        Map<String, Object> studioConfig,
        Instant updatedAt
) {
    public PromptResponse(String customPrompt) {
        this(customPrompt, null, null, null);
    }

    public PromptResponse(String customPrompt, Integer maxDiscountPercent) {
        this(customPrompt, maxDiscountPercent, null, null);
    }
}
