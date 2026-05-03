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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Pushes Evolution instance webhook URL + outbound auth header so delivery works even when query strings
 * on the webhook URL are not preserved.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvolutionInstanceWebhookConfigurer {

    private static final List<String> DEFAULT_EVENTS = List.of(
            "MESSAGES_UPSERT",
            "CONNECTION_UPDATE",
            "QRCODE_UPDATED");

    private final EvolutionApiProperties evolutionApiProperties;
    private final EvolutionWebhookGatewayProperties webhookGatewayProperties;

    private RestClient restClient;

    @PostConstruct
    void initRestClient() {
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
     * Configures Evolution to POST webhooks to the gateway with {@link EvolutionWebhookCredentialValidator#WEBHOOK_SECRET_HEADER}.
     */
    public void synchronizeInstanceWebhook(String instanceName, UUID sellerId) {
        if (!webhookGatewayProperties.autoRegisterOnInstanceProvision()) {
            return;
        }
        String publicBaseUrl = stripTrailingSlashes(webhookGatewayProperties.publicBaseUrl().strip());
        String webhookUrl = publicBaseUrl + "/api/chat/webhook/" + sellerId;
        String secretHeaderValue = evolutionApiProperties.webhookSecret().strip();

        Map<String, Object> webhook = new LinkedHashMap<>();
        webhook.put("enabled", true);
        webhook.put("url", webhookUrl);
        webhook.put("byEvents", false);
        webhook.put("base64", false);
        webhook.put("events", DEFAULT_EVENTS);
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

            log.info("Evolution instance webhook synchronized instance={} sellerId={} url={}",
                    instanceName, sellerId, webhookUrl);
        } catch (RestClientResponseException exception) {
            log.warn(
                    "Evolution webhook/set rejected — instance={} sellerId={} httpStatus={}",
                    instanceName,
                    sellerId,
                    exception.getStatusCode().value());
        } catch (Exception exception) {
            log.warn(
                    "Evolution webhook/set failed instance={} sellerId={}",
                    instanceName,
                    sellerId,
                    exception);
        }
    }

    private static String stripTrailingSlashes(String value) {
        String trimmed = value;
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
