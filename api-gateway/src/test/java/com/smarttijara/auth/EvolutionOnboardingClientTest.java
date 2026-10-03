package com.smarttijara.auth;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.exception.EvolutionApiException;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.retry.annotation.EnableRetry;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * Tests for {@link EvolutionOnboardingClient}:
 * - Spring Retry and @Recover execution (preventing ExhaustedRetryException)
 * - Outbound apikey header presence on all HTTP requests
 * - Connection state and instance existence checks
 */
@SpringJUnitConfig(EvolutionOnboardingClientTest.TestConfig.class)
class EvolutionOnboardingClientTest {

    private static WireMockServer wireMockServer;

    @Configuration
    @EnableRetry
    static class TestConfig {
        @Bean
        public EvolutionApiProperties evolutionApiProperties() {
            return new EvolutionApiProperties(
                    "http://localhost:" + wireMockServer.port(),
                    "test-global-api-key",
                    "test-webhook-secret",
                    Duration.ofSeconds(2),
                    Duration.ofSeconds(2),
                    Duration.ofSeconds(2)
            );
        }

        @Bean
        public ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        public ApplicationEventPublisher applicationEventPublisher() {
            return event -> {};
        }

        @Bean
        public EvolutionOnboardingClient evolutionOnboardingClient(
                EvolutionApiProperties properties,
                ObjectMapper objectMapper,
                ApplicationEventPublisher eventPublisher
        ) {
            EvolutionOnboardingClient client = new EvolutionOnboardingClient(properties, objectMapper, eventPublisher);
            client.initRestClient();
            return client;
        }
    }

    @BeforeAll
    static void startWireMock() {
        wireMockServer = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMockServer.start();
    }

    @AfterAll
    static void stopWireMock() {
        if (wireMockServer != null) {
            wireMockServer.stop();
        }
    }

    @BeforeEach
    void resetWireMock() {
        wireMockServer.resetAll();
    }

    @Autowired
    private EvolutionOnboardingClient client;

    @Test
    void logoutDoesNotDeleteInstanceAndAcceptsMissingInstance() {
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.delete(urlEqualTo("/instance/logout/test-instance"))
                .withHeader("apikey", equalTo("test-global-api-key"))
                .willReturn(aResponse().withStatus(200)));
        assertThat(client.logoutInstance("test-instance")).isTrue();
        wireMockServer.verify(com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor(
                urlEqualTo("/instance/logout/test-instance")));
        wireMockServer.verify(0, com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor(
                urlEqualTo("/instance/delete/test-instance")));
        wireMockServer.resetAll();
        assertThat(client.logoutInstance("missing-instance")).isTrue();
    }

    @Test
    void failedLogoutHasSafeBooleanContract() {
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.delete(urlEqualTo("/instance/logout/test-instance"))
                .willReturn(aResponse().withStatus(503).withBody("private-provider-diagnostic")));
        assertThat(client.logoutInstance("test-instance")).isFalse();
    }

    @Test
    void createInstancePassesApiKeyHeaderAndRecoversOnException() {
        wireMockServer.stubFor(post(urlEqualTo("/instance/create"))
                .willReturn(aResponse()
                        .withStatus(500)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"message\": \"Internal Server Error\"}")));

        assertThatThrownBy(() -> client.createInstance("test-instance"))
                .isInstanceOf(EvolutionApiException.class)
                .hasMessageContaining("WhatsApp connection service is temporarily unavailable");

        wireMockServer.verify(3, postRequestedFor(urlEqualTo("/instance/create"))
                .withHeader("apikey", equalTo("test-global-api-key")));
    }

    @Test
    void doesInstanceExistReturnsTrueForConnectedAndDisconnected() {
        wireMockServer.stubFor(get(urlEqualTo("/instance/connectionState/test-disconnected-instance"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"instance\": {\"state\": \"close\"}}")));

        boolean exists = client.doesInstanceExist("test-disconnected-instance");
        assertThat(exists).isTrue();

        wireMockServer.verify(getRequestedFor(urlEqualTo("/instance/connectionState/test-disconnected-instance"))
                .withHeader("apikey", equalTo("test-global-api-key")));
    }

    @Test
    void doesInstanceExistReturnsFalseForNotFound() {
        wireMockServer.stubFor(get(urlEqualTo("/instance/connectionState/non-existent-instance"))
                .willReturn(aResponse()
                        .withStatus(404)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"message\": \"Instance not found\"}")));

        boolean exists = client.doesInstanceExist("non-existent-instance");
        assertThat(exists).isFalse();

        wireMockServer.verify(getRequestedFor(urlEqualTo("/instance/connectionState/non-existent-instance"))
                .withHeader("apikey", equalTo("test-global-api-key")));
    }
}
