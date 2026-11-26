package com.smarttijara.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record UpdatePromptRequest(
        @Size(max = 2000) String customPrompt,
        @Min(0) @Max(20) Integer maxDiscountPercent,
        Map<String, Object> studioConfig
) {
    public UpdatePromptRequest(String customPrompt) {
        this(customPrompt, null, null);
    }
}
