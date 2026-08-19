package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.config.EvolutionWebhookGatewayProperties;
import com.smarttijara.webhook.EvolutionWebhookCredentialValidator;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class EvolutionInstanceWebhookConfigurerTest {

    private static final String BASE_URL = "http://evolution:8080";
    private static final String API_KEY = "test-api-key";
    private static final String WEBHOOK_SECRET = "test-webhook-secret";
    private static final String GATEWAY_BASE_URL = "http://api-gateway:8080";

    private MockRestServiceServer mockServer;
    private EvolutionInstanceWebhookConfigurer configurer;
    private EvolutionApiProperties evolutionApiProperties;
    private EvolutionWebhookGatewayProperties webhookGatewayProperties;

    @BeforeEach
    void setUp() {
        evolutionApiProperties = new EvolutionApiProperties(
                BASE_URL,
                API_KEY,
                WEBHOOK_SECRET,
                Duration.ofSeconds(3),
                Duration.ofSeconds(10),
                Duration.ofSeconds(20)
        );
        webhookGatewayProperties = new EvolutionWebhookGatewayProperties(
                true,
                GATEWAY_BASE_URL
        );

        RestClient.Builder restClientBuilder = RestClient.builder();
        mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
        RestClient restClient = restClientBuilder
                .baseUrl(BASE_URL)
                .defaultHeader("apikey", API_KEY)
                .build();

        configurer = new EvolutionInstanceWebhookConfigurer(
                evolutionApiProperties,
                webhookGatewayProperties,
                Runnable::run,
                restClient
        );
    }

    @Test
    void synchronizeInstanceWebhookIncludesQrCodeEventsForProvisioning() {
        UUID sellerId = UUID.randomUUID();
        String instanceName = "smarttijara-" + sellerId;

        mockServer.expect(requestTo(BASE_URL + "/webhook/set/" + instanceName))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("apikey", API_KEY))
                .andExpect(jsonPath("$.webhook.enabled").value(true))
                .andExpect(jsonPath("$.webhook.url").value(GATEWAY_BASE_URL + "/api/chat/webhook/" + sellerId))
                .andExpect(jsonPath("$.webhook.headers." + EvolutionWebhookCredentialValidator.WEBHOOK_SECRET_HEADER).value(WEBHOOK_SECRET))
                .andExpect(jsonPath("$.webhook.events", hasItem("QRCODE_UPDATED")))
                .andExpect(jsonPath("$.webhook.events", containsInAnyOrder("MESSAGES_UPSERT", "CONNECTION_UPDATE", "QRCODE_UPDATED")))
                .andRespond(withSuccess("{\"status\":\"SUCCESS\"}", MediaType.APPLICATION_JSON));

        configurer.synchronizeInstanceWebhook(instanceName, sellerId, true);

        mockServer.verify();
    }

    @Test
    void configureForStableConnectionOmitsQrCodeEvents() {
        UUID sellerId = UUID.randomUUID();
        String instanceName = "smarttijara-" + sellerId;

        mockServer.expect(requestTo(BASE_URL + "/webhook/set/" + instanceName))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("apikey", API_KEY))
                .andExpect(jsonPath("$.webhook.enabled").value(true))
                .andExpect(jsonPath("$.webhook.url").value(GATEWAY_BASE_URL + "/api/chat/webhook/" + sellerId))
                .andExpect(jsonPath("$.webhook.headers." + EvolutionWebhookCredentialValidator.WEBHOOK_SECRET_HEADER).value(WEBHOOK_SECRET))
                .andExpect(jsonPath("$.webhook.events", not(hasItem("QRCODE_UPDATED"))))
                .andExpect(jsonPath("$.webhook.events", containsInAnyOrder("MESSAGES_UPSERT", "CONNECTION_UPDATE")))
                .andRespond(withSuccess("{\"status\":\"SUCCESS\"}", MediaType.APPLICATION_JSON));

        configurer.configureForStableConnection(instanceName, sellerId);

        mockServer.verify();
    }

    @Test
    void configureForProvisioningIncludesQrCodeEvents() {
        UUID sellerId = UUID.randomUUID();
        String instanceName = "smarttijara-" + sellerId;

        mockServer.expect(requestTo(BASE_URL + "/webhook/set/" + instanceName))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.webhook.events", hasItem("QRCODE_UPDATED")))
                .andRespond(withSuccess("{\"status\":\"SUCCESS\"}", MediaType.APPLICATION_JSON));

        configurer.configureForProvisioning(instanceName, sellerId);

        mockServer.verify();
    }

    @Test
    void defaultSynchronizeInstanceWebhookIncludesQrCodeEvents() {
        UUID sellerId = UUID.randomUUID();
        String instanceName = "smarttijara-" + sellerId;

        mockServer.expect(requestTo(BASE_URL + "/webhook/set/" + instanceName))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.webhook.events", hasItem("QRCODE_UPDATED")))
                .andRespond(withSuccess("{\"status\":\"SUCCESS\"}", MediaType.APPLICATION_JSON));

        configurer.synchronizeInstanceWebhook(instanceName, sellerId);

        mockServer.verify();
    }

    @Test
    void skipsWebhookCallWhenAutoRegisterDisabled() {
        EvolutionWebhookGatewayProperties disabledProps = new EvolutionWebhookGatewayProperties(
                false,
                GATEWAY_BASE_URL
        );
        EvolutionInstanceWebhookConfigurer disabledConfigurer = new EvolutionInstanceWebhookConfigurer(
                evolutionApiProperties,
                disabledProps
        );

        // Does not throw and does not make mockServer expectations fail
        disabledConfigurer.synchronizeInstanceWebhook("smarttijara-test", UUID.randomUUID(), false);
    }

    @Test
    void handlesServerErrorsGracefullyWithoutThrowing() {
        UUID sellerId = UUID.randomUUID();
        String instanceName = "smarttijara-" + sellerId;

        mockServer.expect(requestTo(BASE_URL + "/webhook/set/" + instanceName))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        configurer.configureForStableConnection(instanceName, sellerId);

        mockServer.verify();
    }

    @Test
    void synchronizeInstanceWebhookAsyncRunsAsynchronously() {
        UUID sellerId = UUID.randomUUID();
        String instanceName = "smarttijara-" + sellerId;

        mockServer.expect(requestTo(BASE_URL + "/webhook/set/" + instanceName))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.webhook.events", not(hasItem("QRCODE_UPDATED"))))
                .andRespond(withSuccess("{\"status\":\"SUCCESS\"}", MediaType.APPLICATION_JSON));

        CompletableFuture<Void> future = configurer.synchronizeInstanceWebhookAsync(instanceName, sellerId, false);
        future.join();

        mockServer.verify();
    }
}
