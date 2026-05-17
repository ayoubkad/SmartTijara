package com.smarttijara.auth;

import jakarta.validation.constraints.Size;

public record UpdatePromptRequest(
        @Size(max = 2000) String customPrompt
) {
}
