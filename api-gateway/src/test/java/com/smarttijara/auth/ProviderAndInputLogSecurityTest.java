package com.smarttijara.auth;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.conversation.ConversationHistoryService;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.FailedAgentReply;
import com.smarttijara.conversation.FailedAgentReplyRepository;
import com.smarttijara.exception.ApiProblemFactory;
import com.smarttijara.exception.EvolutionApiException;
import com.smarttijara.exception.GlobalExceptionHandler;
import com.smarttijara.security.UrlSecurityValidator;
import com.smarttijara.testsupport.SafeLogCapture;
import com.smarttijara.webhook.EvolutionApiService;
import com.smarttijara.webhook.EvolutionWebhookController;
import com.smarttijara.webhook.EvolutionWebhookCredentialValidator;
import com.smarttijara.conversation.FailedAgentReplyService;
import com.smarttijara.webhook.InternalChatController;
import com.smarttijara.webhook.LiveChatDebouncer;
import com.smarttijara.webhook.MessageProcessingService;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.ObjectProvider;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.ResourceAccessException;

class ProviderAndInputLogSecurityTest {
    private static final String MARKER = "synthetic-private-credential-marker";
    private static final String INVALID_JSON = "{\"apikey\":\"" + MARKER + "\",BROKEN}";
    private static WireMockServer provider;

    @BeforeAll
    static void startProvider() {
        provider = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        provider.start();
    }

    @AfterAll
    static void stopProvider() {
        provider.stop();
    }

    @Test
    void upstreamBodyAndJsonParseErrorsStayOutOfRecoveryLogs() {
        provider.stubFor(post(urlEqualTo("/instance/create"))
                .willReturn(aResponse().withStatus(500).withBody(INVALID_JSON)));
        EvolutionOnboardingClient client = new EvolutionOnboardingClient(
                new EvolutionApiProperties(provider.baseUrl(), "synthetic-key", "synthetic-webhook",
                        Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(2)),
                new ObjectMapper(), mock(ApplicationEventPublisher.class));
        client.initRestClient();
        try (SafeLogCapture logs = new SafeLogCapture(EvolutionOnboardingClient.class)) {
            EvolutionApiException upstream = org.junit.jupiter.api.Assertions.assertThrows(
                    EvolutionApiException.class, () -> client.createInstance("synthetic-instance"));
            // The classifier retains the provider detail internally; logging must not.
            assertThat(upstream.getMessage()).contains(MARKER);
            assertThatThrownBy(() -> client.recoverCreateInstance(upstream, "synthetic-instance"))
                    .isInstanceOf(EvolutionApiException.class)
                    .hasMessage("WhatsApp connection service is temporarily unavailable. Please try again.");
            logs.assertSafe(MARKER);
        } finally {
            client.shutdownDeleteScheduler();
        }
    }

    @Test
    void transportAndUnexpectedRecoveryErrorsDoNotAttachRawCauses() {
        EvolutionOnboardingClient client = new EvolutionOnboardingClient(null, new ObjectMapper(), event -> {});
        try (SafeLogCapture logs = new SafeLogCapture(EvolutionOnboardingClient.class)) {
            assertThatThrownBy(() -> client.recoverCreateInstance(new ResourceAccessException(MARKER), "synthetic-instance"))
                    .isInstanceOf(EvolutionApiException.class);
            assertThatThrownBy(() -> client.recoverCreateInstance(new IllegalStateException(MARKER), "synthetic-instance"))
                    .isInstanceOf(EvolutionApiException.class);
            client.recoverDeleteInstance(new IllegalStateException(MARKER), "synthetic-instance");
            logs.assertSafe(MARKER);
        } finally {
            client.shutdownDeleteScheduler();
        }
    }

    @Test
    void provisioningFailureKeepsMerchantBehaviorAndRedactsProviderException() {
        UUID sellerId = UUID.randomUUID();
        String instance = "synthetic-instance";
        EvolutionOnboardingClient evolution = mock(EvolutionOnboardingClient.class);
        SellerRepository sellers = mock(SellerRepository.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        WhatsAppRedisStatePublisher state = mock(WhatsAppRedisStatePublisher.class);
        SellerPersistenceService persistence = mock(SellerPersistenceService.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(state.beginProvisioningUnlessReady(sellerId)).thenReturn(true);
        when(sellers.findById(sellerId)).thenReturn(Optional.empty());
        when(evolution.createInstance(instance)).thenThrow(new EvolutionApiException(HttpStatus.BAD_GATEWAY, MARKER));
        when(state.markFailedUnlessReady(eq(sellerId), anyString())).thenReturn(true);
        WhatsAppProvisioningService service = new WhatsAppProvisioningService(evolution,
                mock(EvolutionInstanceWebhookConfigurer.class), sellers, redis, state, persistence);
        try (SafeLogCapture logs = new SafeLogCapture(WhatsAppProvisioningService.class)) {
            service.provisionSellerInstance(sellerId, instance);
            verify(state).markFailedUnlessReady(sellerId, "We couldn't set up WhatsApp right now. Please try again.");
            verify(persistence).markOnboardingFailed(sellerId);
            logs.assertSafe(MARKER);
        }
    }

    @Test
    void malformedWebhookDoesNotLogCredentialBearingJsonExcerpt() {
        MessageProcessingService processing = mock(MessageProcessingService.class);
        EvolutionWebhookCredentialValidator credentials = mock(EvolutionWebhookCredentialValidator.class);
        EvolutionWebhookController controller = new EvolutionWebhookController(processing, credentials, new ObjectMapper());
        try (SafeLogCapture logs = new SafeLogCapture(EvolutionWebhookController.class)) {
            assertThat(controller.receiveWebhook(UUID.randomUUID(), INVALID_JSON, new MockHttpServletRequest())
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            verifyNoInteractions(processing, credentials);
            logs.assertSafe(MARKER);
        }
    }

    @Test
    void malformedInternalMediaDoesNotLogCredentialBearingJsonExcerpt() {
        EvolutionApiService evolution = mock(EvolutionApiService.class);
        InternalChatController controller = new InternalChatController(evolution, new ObjectMapper(),
                mock(SellerService.class), mock(ConversationService.class), mock(ConversationHistoryService.class),
                mock(FailedAgentReplyService.class), mock(LiveChatDebouncer.class), mock(StringRedisTemplate.class),
                mock(ThreadPoolTaskExecutor.class));
        try (SafeLogCapture logs = new SafeLogCapture(InternalChatController.class)) {
            assertThat(controller.getMedia(new InternalChatController.GetMediaRequest(UUID.randomUUID(), INVALID_JSON))
                    .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            verifyNoInteractions(evolution);
            logs.assertSafe(MARKER);
        }
    }

    @Test
    void rejectedMediaUrlDoesNotLogSignedQueryOrTransportExceptionText() {
        try (SafeLogCapture logs = new SafeLogCapture(UrlSecurityValidator.class)) {
            assertThat(UrlSecurityValidator.isSafePublicHttpsUrl("https://example.invalid/invalid path?signature=" + MARKER))
                    .isFalse();
            logs.assertSafe(MARKER);
        }
    }

    @Test
    void internalDeadLetterPersistenceFailureDoesNotLogPrivateDiagnostic() {
        FailedAgentReplyRepository replies = mock(FailedAgentReplyRepository.class);
        when(replies.save(any(FailedAgentReply.class))).thenThrow(new IllegalStateException(MARKER));
        @SuppressWarnings("unchecked") ObjectProvider<FailedAgentReplyService> self = mock(ObjectProvider.class);
        FailedAgentReplyService service = new FailedAgentReplyService(replies, mock(EvolutionApiService.class),
                mock(StringRedisTemplate.class), self);
        UUID sellerId = UUID.randomUUID();
        try (SafeLogCapture logs = new SafeLogCapture(FailedAgentReplyService.class)) {
            service.saveFailedReply(sellerId, "212600000000", "synthetic reply", MARKER);
            ArgumentCaptor<FailedAgentReply> attempted = ArgumentCaptor.forClass(FailedAgentReply.class);
            verify(replies).save(attempted.capture());
            assertThat(attempted.getValue().getErrorReason()).isEqualTo(MARKER);
            assertThat(attempted.getValue().getSellerId()).isEqualTo(sellerId);
            logs.assertSafe(MARKER);
        }
    }

    @Test
    void genericAuthJsonFailureKeepsSafeResponseAndDoesNotAttachParserCause() throws Exception {
        JsonProcessingException parserError = org.junit.jupiter.api.Assertions.assertThrows(
                JsonProcessingException.class, () -> new ObjectMapper().readTree(INVALID_JSON));
        assertThat(parserError.getMessage()).contains(MARKER);
        HttpMessageNotReadableException error = new HttpMessageNotReadableException(
                "Malformed request", parserError, new MockHttpInputMessage(new byte[0]));
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new ApiProblemFactory(Clock.systemUTC()));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/register");
        try (SafeLogCapture logs = new SafeLogCapture(GlobalExceptionHandler.class)) {
            var response = handler.handleException(error, request);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(((ProblemDetail) response.getBody()).getDetail()).isEqualTo("Internal server error.");
            logs.assertSafe(MARKER);
        }
    }
}
