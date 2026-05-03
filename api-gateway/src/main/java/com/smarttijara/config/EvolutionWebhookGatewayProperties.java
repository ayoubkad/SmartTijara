package com.smarttijara.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "smarttijara.evolution.webhook-gateway")
public record EvolutionWebhookGatewayProperties(
        boolean autoRegisterOnInstanceProvision,
        @NotBlank String publicBaseUrl
) {
}
