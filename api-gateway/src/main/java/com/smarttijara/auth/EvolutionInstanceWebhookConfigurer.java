package com.smarttijara.auth;

import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.config.EvolutionWebhookGatewayProperties;
import com.smarttijara.webhook.EvolutionWebhookCredentialValidator;
import jakarta.annotation.PostConstruct;
import java.net.http.HttpClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Pushes Evolution instance webhook URL + outbound auth header so delivery works even when query strings
 * on the webhook URL are not preserved. Supports dynamic event configuration to omit QR code updates
 * once WhatsApp connection is stable, optimizing network and processor load.
 */
@Slf4j
@Service
public class EvolutionInstanceWebhookConfigurer {

    public static final List<String> PROVISIONING_EVENTS = List.of(
            "MESSAGES_UPSERT",
            "CONNECTION_UPDATE",
            "QRCODE_UPDATED");

    public static final List<String> STABLE_EVENTS = List.of(
            "MESSAGES_UPSERT",
            "CONNECTION_UPDATE");

    public static final List<String> DEFAULT_EVENTS = PROVISIONING_EVENTS;

    private final EvolutionApiProperties evolutionApiProperties;
    private final EvolutionWebhookGatewayProperties webhookGatewayProperties;
    private final Executor asyncExecutor;

    private RestClient restClient;

    @Autowired
    public EvolutionInstanceWebhookConfigurer(
            EvolutionApiProperties evolutionApiProperties,
            EvolutionWebhookGatewayProperties webhookGatewayProperties,
            @Autowired(required = false) @Qualifier("virtualThreadExecutor") Executor asyncExecutor
    ) {
        this.evolutionApiProperties = evolutionApiProperties;
        this.webhookGatewayProperties = webhookGatewayProperties;
        this.asyncExecutor = asyncExecutor;
    }

    public EvolutionInstanceWebhookConfigurer(
            EvolutionApiProperties evolutionApiProperties,
            EvolutionWebhookGatewayProperties webhookGatewayProperties
    ) {
        this(evolutionApiProperties, webhookGatewayProperties, null);
    }

    public EvolutionInstanceWebhookConfigurer(
            EvolutionApiProperties evolutionApiProperties,
            EvolutionWebhookGatewayProperties webhookGatewayProperties,
            Executor asyncExecutor,
            RestClient restClient
    ) {
        this.evolutionApiProperties = evolutionApiProperties;
        this.webhookGatewayProperties = webhookGatewayProperties;
        this.asyncExecutor = asyncExecutor;
        this.restClient = restClient;
    }

    @PostConstruct
    void initRestClient() {
        if (this.restClient != null) {
            return;
        }
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(evolutionApiProperties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(evolutionApiProperties.readTimeout());
        restClient = RestClient.builder()
                .baseUrl(evolutionApiProperties.baseUrl())
                .defaultHeader("apikey", evolutionApiProperties.apiKey())
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * Configures Evolution to POST webhooks to the gateway with all default provisioning events (including QR codes).
     */
    public void synchronizeInstanceWebhook(String instanceName, UUID sellerId) {
        synchronizeInstanceWebhook(instanceName, sellerId, true);
    }

    /**
     * Shorthand to configure Evolution webhook for a stable, active connection (omits QR code events).
     */
    public void configureForStableConnection(String instanceName, UUID sellerId) {
        synchronizeInstanceWebhook(instanceName, sellerId, false);
    }

    /**
     * Shorthand to configure Evolution webhook for provisioning / reconnection (includes QR code events).
     */
    public void configureForProvisioning(String instanceName, UUID sellerId) {
        synchronizeInstanceWebhook(instanceName, sellerId, true);
    }

    /**
     * Configures Evolution to POST webhooks to the gateway with {@link EvolutionWebhookCredentialValidator#WEBHOOK_SECRET_HEADER}.
     * When {@code includeQrCode} is false, {@code QRCODE_UPDATED} is omitted from the registered events list.
     */
    public void synchronizeInstanceWebhook(String instanceName, UUID sellerId, boolean includeQrCode) {
        if (!webhookGatewayProperties.autoRegisterOnInstanceProvision()) {
            return;
        }
        if (!StringUtils.hasText(instanceName) || sellerId == null) {
            log.warn("Skipping Evolution webhook synchronization due to missing instanceName or sellerId. instance={} sellerId={}",
                    instanceName, sellerId);
            return;
        }
        String publicBaseUrl = stripTrailingSlashes(webhookGatewayProperties.publicBaseUrl().strip());
        String webhookUrl = publicBaseUrl + "/api/chat/webhook/" + sellerId;
        String secretHeaderValue = evolutionApiProperties.webhookSecret().strip();
        List<String> events = includeQrCode ? PROVISIONING_EVENTS : STABLE_EVENTS;

        Map<String, Object> webhook = new LinkedHashMap<>();
        webhook.put("enabled", true);
        webhook.put("url", webhookUrl);
        webhook.put("byEvents", false);
        webhook.put("base64", true);
        webhook.put("events", events);
        webhook.put("headers",
                Map.of(EvolutionWebhookCredentialValidator.WEBHOOK_SECRET_HEADER, secretHeaderValue));

        Map<String, Object> body = Map.of("webhook", webhook);

        try {
            restClient.post()
                    .uri("/webhook/set/{instance}", instanceName)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();

            log.info("Evolution instance webhook synchronized instance={} sellerId={} includeQrCode={} events={} url={}",
                    instanceName, sellerId, includeQrCode, events, webhookUrl);
        } catch (RestClientResponseException exception) {
            log.warn(
                    "Evolution webhook/set rejected — instance={} sellerId={} httpStatus={}",
                    instanceName,
                    sellerId,
                    exception.getStatusCode().value());
        } catch (Exception exception) {
            log.warn(
                    "Evolution webhook/set failed instance={} sellerId={} errorType={}",
                    instanceName,
                    sellerId,
                    exception.getClass().getSimpleName());
        }
    }

    /**
     * Asynchronously executes {@link #synchronizeInstanceWebhook(String, UUID, boolean)}.
     */
    public CompletableFuture<Void> synchronizeInstanceWebhookAsync(String instanceName, UUID sellerId, boolean includeQrCode) {
        if (asyncExecutor != null) {
            return CompletableFuture.runAsync(
                    () -> synchronizeInstanceWebhook(instanceName, sellerId, includeQrCode),
                    asyncExecutor
            );
        }
        return CompletableFuture.runAsync(
                () -> synchronizeInstanceWebhook(instanceName, sellerId, includeQrCode)
        );
    }

    private static String stripTrailingSlashes(String value) {
        String trimmed = value;
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
