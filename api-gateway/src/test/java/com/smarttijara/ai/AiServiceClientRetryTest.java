package com.smarttijara.ai;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.retry.annotation.EnableRetry;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/** Exercises the real Spring Retry proxy, not a mocked retry/fallback method. */
@SpringJUnitConfig(AiServiceClientRetryTest.Config.class)
class AiServiceClientRetryTest {
    private static WireMockServer server;
    @Autowired AiServiceClient client;

    @BeforeAll static void start() {
        server = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        server.start();
    }
    @AfterAll static void stop() { if (server != null) server.stop(); }
    @BeforeEach void reset() { server.resetAll(); }

    @Test
    void exhaustedServerErrorRetainsOriginalHttpStatusAfterTwoAttempts() {
        server.stubFor(post(urlEqualTo("/ingest/batch")).willReturn(aResponse().withStatus(503)
                .withBody("{\"detail\":\"private synthetic provider diagnostic\"}")));
        assertThatThrownBy(() -> client.ingestProductBatch(request()))
                .isInstanceOf(HttpServerErrorException.class)
                .satisfies(error -> assertThat(((HttpServerErrorException) error).getStatusCode().value()).isEqualTo(503));
        server.verify(2, postRequestedFor(urlEqualTo("/ingest/batch")));
    }

    @Test
    void permanentValidationFailureIsNotRetriedOrWrappedAsRetryExhaustion() {
        server.stubFor(post(urlEqualTo("/ingest/batch")).willReturn(aResponse().withStatus(422)
                .withBody("{\"detail\":\"synthetic validation failure\"}")));
        assertThatThrownBy(() -> client.ingestProductBatch(request()))
                .isInstanceOf(AiServiceException.class)
                .satisfies(error -> assertThat(((AiServiceException) error).status().value()).isEqualTo(422));
        server.verify(1, postRequestedFor(urlEqualTo("/ingest/batch")));
    }

    @Test
    void timeoutRetainsTransportCauseAfterBoundedRetries() {
        server.stubFor(post(urlEqualTo("/ingest/batch")).willReturn(aResponse().withStatus(200)
                .withFixedDelay(1200).withHeader("Content-Type", "application/json")
                .withBody("{\"ingested\":1,\"skipped_unchanged\":0,\"failed_product_ids\":[]}")));
        assertThatThrownBy(() -> client.ingestProductBatch(request())).isInstanceOf(ResourceAccessException.class);
        server.verify(2, postRequestedFor(urlEqualTo("/ingest/batch")));
    }

    @Test
    void successfulBatchUsesSnakeCasePayloadAndAcknowledgesExactlyOnce() {
        server.stubFor(post(urlEqualTo("/ingest/batch")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"ingested\":1,\"skipped_unchanged\":0,\"failed_product_ids\":[]}")));
        var response = client.ingestProductBatch(request());
        assertThat(response.ingested()).isEqualTo(1);
        assertThat(response.failedProductIds()).isEmpty();
        server.verify(1, postRequestedFor(urlEqualTo("/ingest/batch"))
                .withRequestBody(matchingJsonPath("$.items[0].seller_id"))
                .withRequestBody(matchingJsonPath("$.items[0].product_id")));
    }

    @Test
    void http1FastApiEndpointReceivesTheBodyWithoutAnH2cUpgrade() {
        // Reproduced against Uvicorn: a cleartext h2c upgrade returns 422 body=missing.
        server.stubFor(post(urlEqualTo("/ingest/batch")).atPriority(1)
                .withHeader("Upgrade", containing("h2c"))
                .willReturn(aResponse().withStatus(422)
                        .withBody("{\"detail\":[{\"type\":\"missing\",\"loc\":[\"body\"]}]}")));
        server.stubFor(post(urlEqualTo("/ingest/batch")).atPriority(2)
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"ingested\":1,\"skipped_unchanged\":0,\"failed_product_ids\":[]}")));
        assertThat(client.ingestProductBatch(request()).ingested()).isEqualTo(1);
        server.verify(1, postRequestedFor(urlEqualTo("/ingest/batch"))
                .withHeader("Upgrade", absent()).withRequestBody(matchingJsonPath("$.items[0].product_id")));
    }

    private static AiModels.BatchIngestRequest request() {
        return new AiModels.BatchIngestRequest(List.of(new AiModels.IngestRequest(
                UUID.randomUUID(), UUID.randomUUID().toString(), "Synthetic catalogue fixture",
                Map.of("price", "12.50", "stock", 4))));
    }

    @Configuration
    @EnableRetry
    static class Config {
        @Bean AiServiceClient client() {
            return new AiServiceClient(new AiServiceProperties("http://localhost:" + server.port(),
                    Duration.ofSeconds(1), Duration.ofMillis(500), Duration.ofMillis(500)),
                    RestClient.builder(), new ObjectMapper(), new AiServiceRecoveryHandler());
        }
    }
}
