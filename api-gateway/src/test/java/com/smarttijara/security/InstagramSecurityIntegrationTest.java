package com.smarttijara.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.Seller;
import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.instagram.*;
import com.smarttijara.conversation.ConversationAiTurnService;
import com.smarttijara.conversation.ConversationAiTurnController;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** Uses the production security chain; only external I/O is replaced. */
@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = InstagramSecurityIntegrationTest.Config.class)
class InstagramSecurityIntegrationTest {
    @Autowired WebApplicationContext context;
    @Autowired JwtUtils jwt;
    @Autowired com.smarttijara.auth.SellerRepository sellers;
    @Autowired InstagramIntegrationService integrations;
    @Autowired InstagramOAuthStateStore states;
    @Autowired InstagramWebhookSignature signature;
    @Autowired InstagramWebhookInbox inbox;
    @Autowired SellerIntegrationStore store;
    @Autowired ConversationAiTurnService aiTurns;
    private MockMvc mvc;
    private final UUID sellerId = UUID.randomUUID();

    @Test void providerAiClaimAndFailureRequireInternalServiceAuthentication() throws Exception {
        reset(aiTurns);
        String request = "{\"sellerId\":\"" + sellerId + "\",\"conversationId\":\"" + UUID.randomUUID()
                + "\",\"sourceMessageId\":\"test-source\",\"classification\":\"AI_HANDLING\"}";
        mvc.perform(post("/api/internal/conversations/ai-turn/claim")
                .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/internal/conversations/ai-turn/fail")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/internal/conversations/ai-turn/complete")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(aiTurns);
    }

    @Test void providerAiClaimUsesExistingInternalSecretWithoutMerchantJwt() throws Exception {
        reset(aiTurns);
        var properties = context.getBean(GatewaySecurityProperties.class).internalApi();
        when(aiTurns.claim(any())).thenReturn(new ConversationAiTurnService.ClaimResponse(
                "SKIPPED", "SOURCE_NOT_FOUND", null, null, java.util.List.of(), null));
        String request = "{\"sellerId\":\"" + sellerId + "\",\"conversationId\":\"" + UUID.randomUUID()
                + "\",\"sourceMessageId\":\"test-source\",\"classification\":\"AI_HANDLING\"}";
        mvc.perform(post("/api/internal/conversations/ai-turn/claim")
                .header(properties.headerName(), properties.secret())
                .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("SKIPPED"));
        verify(aiTurns).claim(any());
    }

    @Test void batchClaimAndAdmissionRequireTheExistingInternalSecret() throws Exception {
        reset(aiTurns);
        mvc.perform(post("/api/internal/conversations/ai-turn/claim-batch")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/internal/conversations/ai-turn/admit")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(aiTurns);
    }

    @Test void authenticatedBatchContractAndBoundedSourcesAreValidated() throws Exception {
        reset(aiTurns);
        var properties = context.getBean(GatewaySecurityProperties.class).internalApi();
        when(aiTurns.claimBatch(any())).thenReturn(new ConversationAiTurnService.BatchClaimResponse(
                "SKIPPED", "SOURCE_ALREADY_CLAIMED", null, null, java.util.List.of(), java.util.List.of(), null));
        String prefix = "{\"sellerId\":\"" + sellerId + "\",\"conversationId\":\"" + UUID.randomUUID()
                + "\",\"classification\":\"AI_HANDLING\",\"sourceMessageIds\":";
        mvc.perform(post("/api/internal/conversations/ai-turn/claim-batch").header(properties.headerName(), properties.secret())
                .contentType(MediaType.APPLICATION_JSON).content(prefix + "[\"synthetic-a\",\"synthetic-b\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("SKIPPED"));
        mvc.perform(post("/api/internal/conversations/ai-turn/claim-batch").header(properties.headerName(), properties.secret())
                .contentType(MediaType.APPLICATION_JSON).content(prefix + "[]}"))
                .andExpect(status().isBadRequest());
        verify(aiTurns, times(1)).claimBatch(any());
    }

    @Test void authenticatedReadmissionRequiresExplicitIntegrationAndOriginalRequestId() throws Exception {
        reset(aiTurns);
        var properties = context.getBean(GatewaySecurityProperties.class).internalApi();
        when(aiTurns.admit(any())).thenReturn(new ConversationAiTurnService.AdmissionResponse(false, "SOURCE_ALREADY_HANDLED_OR_STALE"));
        String prefix = "{\"sellerId\":\"" + sellerId + "\",\"conversationId\":\"" + UUID.randomUUID()
                + "\",\"sourceMessageId\":\"synthetic-source\",\"requestId\":\"" + UUID.randomUUID() + "\"";
        mvc.perform(post("/api/internal/conversations/ai-turn/admit").header(properties.headerName(), properties.secret())
                .contentType(MediaType.APPLICATION_JSON).content(prefix + "}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/internal/conversations/ai-turn/admit").header(properties.headerName(), properties.secret())
                .contentType(MediaType.APPLICATION_JSON).content(prefix + ",\"integrationId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eligible").value(false));
        verify(aiTurns, times(1)).admit(any());
    }

    @Test void authenticatedNonSemanticCompletionRequiresCanonicalSourceAndFixedReason() throws Exception {
        reset(aiTurns);
        var properties = context.getBean(GatewaySecurityProperties.class).internalApi();
        String prefix = "{\"sellerId\":\"" + sellerId + "\",\"conversationId\":\"" + UUID.randomUUID()
                + "\",\"sourceMessageId\":\"synthetic-source\",\"requestId\":\"" + UUID.randomUUID() + "\"";
        mvc.perform(post("/api/internal/conversations/ai-turn/complete").header(properties.headerName(), properties.secret())
                .contentType(MediaType.APPLICATION_JSON).content(prefix + "}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/internal/conversations/ai-turn/complete").header(properties.headerName(), properties.secret())
                .contentType(MediaType.APPLICATION_JSON).content(prefix + ",\"reason\":\"NON_SEMANTIC_ONLY\"}"))
                .andExpect(status().isOk());
        verify(aiTurns, times(1)).complete(any());
    }

    @BeforeEach void setup() {
        reset(jwt, sellers, integrations, states, signature, inbox, store);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        Seller seller = new Seller(); seller.setId(sellerId); seller.setPersonalPhone("+212612345678");
        when(sellers.findById(sellerId)).thenReturn(Optional.of(seller));
        when(jwt.decode("test-session")).thenReturn(new AuthenticatedSeller(sellerId, "merchant@test.local", Set.of("SELLER")));
        when(store.seller(sellerId)).thenReturn(Optional.empty());
    }
    @Test void integrationApisRequireJwtAndMutationsRequireCsrf() throws Exception {
        mvc.perform(get("/api/integrations/instagram")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/integrations/instagram/connect").cookie(new Cookie("jwt", "test-session"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/integrations/instagram/disconnect").cookie(new Cookie("jwt", "test-session"))).andExpect(status().isForbidden());
        for (String action : new String[]{"connect/unified","migration/activate","migration/rollback"}) {
            mvc.perform(post("/api/integrations/instagram/"+action).with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())).andExpect(status().isUnauthorized());
            mvc.perform(post("/api/integrations/instagram/"+action).cookie(new Cookie("jwt","test-session"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(integrations, states);
    }
    @Test void authenticatedReadUsesSellerFromJwtAndRejectsCrossTenantHeader() throws Exception {
        mvc.perform(get("/api/integrations/instagram").cookie(new Cookie("jwt", "test-session"))).andExpect(status().isOk());
        verify(integrations).view(sellerId);
        mvc.perform(get("/api/integrations/instagram").cookie(new Cookie("jwt", "test-session"))
                .header("X-Seller-Id", UUID.randomUUID())).andExpect(status().isForbidden());
        verify(integrations, times(1)).view(any());
    }
    @Test void publicCallbackConsumesStateAndRedirectsOnlySafeOutcome() throws Exception {
        when(states.consume(any(), any())).thenThrow(new InstagramApiClient.ConnectionFailure("invalid_state"));
        mvc.perform(get("/api/integrations/instagram/callback").param("state", "bad").param("code", "sensitive-code")
                .cookie(new Cookie("smarttijara_ig_state", "cookie")))
                .andExpect(status().isSeeOther()).andExpect(redirectedUrl("http://localhost:3000/dashboard/settings?instagram=invalid_state"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        verify(integrations, never()).connect(any(), any());
    }
    @Test void unifiedCallbackStagesWithoutActivationAndDenialStillConsumesBoundState() throws Exception {
        var binding=new InstagramOAuthStateStore.Binding(sellerId,-1,InstagramConnectionMode.UNIFIED_LOGIN);
        when(states.consume("private-unified-state","private-cookie")).thenReturn(binding);
        mvc.perform(get("/api/integrations/instagram/callback").param("state","private-unified-state").param("code","private-code")
                .cookie(new Cookie("smarttijara_ig_state","private-cookie")))
                .andExpect(status().isSeeOther()).andExpect(redirectedUrl("http://localhost:3000/dashboard/settings?instagram=unified_pending"));
        verify(integrations).connect(binding,"private-code");
        verify(integrations,never()).activateUnified(any());
        reset(integrations);
        mvc.perform(get("/api/integrations/instagram/callback").param("state","private-unified-state").param("error","access_denied")
                .cookie(new Cookie("smarttijara_ig_state","private-cookie")))
                .andExpect(status().isSeeOther()).andExpect(redirectedUrl("http://localhost:3000/dashboard/settings?instagram=denied"));
        verify(states,times(2)).consume("private-unified-state","private-cookie");
        verify(integrations,never()).connect(any(),any());
    }
    @Test void callbackPermissionFailureLogsSafeOutcomeWithoutCodeStateOrCookie() throws Exception {
        var binding = new InstagramOAuthStateStore.Binding(sellerId, -1);
        when(states.consume("private-browser-state", "private-browser-cookie")).thenReturn(binding);
        doThrow(new InstagramApiClient.ConnectionFailure("missing_permission")).when(integrations).connect(binding, "private-authorization-code");
        Logger logger = (Logger) LoggerFactory.getLogger(InstagramIntegrationController.class);
        var captured = new ListAppender<ILoggingEvent>();
        captured.start(); logger.addAppender(captured);
        try {
            mvc.perform(get("/api/integrations/instagram/callback").param("state", "private-browser-state")
                    .param("code", "private-authorization-code").cookie(new Cookie("smarttijara_ig_state", "private-browser-cookie")))
                    .andExpect(status().isSeeOther()).andExpect(redirectedUrl("http://localhost:3000/dashboard/settings?instagram=missing_permission"));
            String logs = captured.list.stream().map(ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining("\n"));
            assertThat(logs).contains("event=oauth_callback provider=INSTAGRAM", "outcome=missing_permission")
                    .doesNotContain("private-browser-state", "private-browser-cookie", "private-authorization-code");
        } finally {
            logger.detachAppender(captured); captured.stop();
        }
    }
    @Test void webhookIsPublicAndCsrfExemptButAuthenticityIsRequired() throws Exception {
        mvc.perform(post("/api/integrations/instagram/webhook").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(inbox);
        when(signature.valid(any(), any())).thenReturn(true);
        mvc.perform(post("/api/integrations/instagram/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("X-Hub-Signature-256", "signed").content("{\"object\":\"instagram\",\"entry\":[]}"))
                .andExpect(status().isOk());
        verify(inbox).accept(any());
    }
    @Test void unifiedWebhookIsPublicAndCsrfExemptButRequiresItsSourceSpecificSignature() throws Exception {
        mvc.perform(post("/api/integrations/instagram/webhook/unified").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(inbox);
        when(signature.valid(any(), any(), eq(com.smarttijara.instagram.InstagramConnectionMode.UNIFIED_LOGIN))).thenReturn(true);
        mvc.perform(post("/api/integrations/instagram/webhook/unified").contentType(MediaType.APPLICATION_JSON)
                .header("X-Hub-Signature-256", "signed").content("{\"object\":\"instagram\",\"entry\":[]}"))
                .andExpect(status().isOk());
        verify(inbox).accept(any(), eq(com.smarttijara.instagram.InstagramConnectionMode.UNIFIED_LOGIN));
    }
    @Test void webhookEntryLogsGeneratedMetadataBeforeChecksAndReturnsExactVerificationChallenge() throws Exception {
        var properties = context.getBean(InstagramProperties.class);
        boolean previousEnabled = properties.isEnabled();
        String previousToken = properties.getWebhookVerifyToken();
        Logger logger = (Logger) LoggerFactory.getLogger(InstagramWebhookController.class);
        var captured = new ListAppender<ILoggingEvent>();
        captured.start(); logger.addAppender(captured);
        try {
            properties.setEnabled(true);
            properties.setWebhookVerifyToken("private-verification-token");
            mvc.perform(get("/api/integrations/instagram/webhook").param("hub.mode", "subscribe")
                    .param("hub.verify_token", "private-verification-token").param("hub.challenge", "01234567890123456789"))
                    .andExpect(status().isOk()).andExpect(content().string("01234567890123456789"))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN));
            mvc.perform(post("/api/integrations/instagram/webhook").contentType(MediaType.APPLICATION_JSON)
                    .header("X-Hub-Signature-256", "private-signature").param("ignored", "private-query")
                    .content("{\"message\":\"private-message\",\"sender\":\"private-sender\"}"))
                    .andExpect(status().isForbidden());
            verifyNoInteractions(inbox);
            var logs = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(logs).hasSize(5);
            var entries = logs.stream().filter(value -> value.startsWith("INSTAGRAM_WEBHOOK_REQUEST_RECEIVED")).toList();
            assertThat(entries).hasSize(2);
            assertThat(entries.get(0)).startsWith("INSTAGRAM_WEBHOOK_REQUEST_RECEIVED method=GET timestamp=");
            assertThat(entries.get(1)).startsWith("INSTAGRAM_WEBHOOK_REQUEST_RECEIVED method=POST timestamp=");
            var requestIds = new java.util.HashSet<java.util.UUID>();
            for (String log : entries) {
                String[] fields = log.split(" ");
                assertThat(fields).hasSize(4);
                java.time.Instant.parse(fields[2].substring("timestamp=".length()));
                requestIds.add(java.util.UUID.fromString(fields[3].substring("request_id=".length())));
            }
            String postRequestId = entries.get(1).split("request_id=")[1];
            assertThat(logs.get(2)).startsWith("INSTAGRAM_WEBHOOK_SIGNATURE_DIAGNOSTICS method=POST request_id=" + postRequestId)
                    .contains("signature_header_present=true", "signature_scheme=UNRECOGNIZED", "signature_length=17",
                            "configured_secret_hmac_matches=false", "oauth_product_secret_hmac_matches=false");
            assertThat(logs.get(3)).isEqualTo("INSTAGRAM_WEBHOOK_SIGNATURE_VERDICT method=POST request_id=" + postRequestId + " verdict=REJECTED");
            assertThat(logs.get(4)).isEqualTo("INSTAGRAM_WEBHOOK_REQUEST_COMPLETED method=POST request_id=" + postRequestId + " status=403 outcome=SIGNATURE_REJECTED");
            for (String log : logs) {
                assertThat(log).doesNotContain("private-verification-token", "01234567890123456789", "private-signature",
                        "private-query", "private-message", "private-sender", "/api/integrations/instagram/webhook");
            }
            assertThat(requestIds).hasSize(2);
        } finally {
            logger.detachAppender(captured); captured.stop();
            properties.setEnabled(previousEnabled); properties.setWebhookVerifyToken(previousToken);
        }
    }
    @Test void authenticatedWebhookLogsCorrelatedAcceptedVerdictAndAckWithoutRequestData() throws Exception {
        when(signature.valid(any(), any())).thenReturn(true);
        Logger logger = (Logger) LoggerFactory.getLogger(InstagramWebhookController.class);
        var captured = new ListAppender<ILoggingEvent>();
        captured.start(); logger.addAppender(captured);
        try {
            mvc.perform(post("/api/integrations/instagram/webhook").contentType(MediaType.APPLICATION_JSON)
                    .header("X-Hub-Signature-256", "private-accepted-signature").param("ignored", "private-accepted-query")
                    .content("{\"object\":\"instagram\",\"entry\":[],\"message\":\"private-accepted-message\",\"sender\":\"private-accepted-sender\"}"))
                    .andExpect(status().isOk()).andExpect(content().string(""));
            verify(inbox).accept(any());
            var logs = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(logs).hasSize(4);
            String requestId = logs.get(0).split("request_id=")[1];
            java.util.UUID.fromString(requestId);
            assertThat(logs.get(1)).startsWith("INSTAGRAM_WEBHOOK_SIGNATURE_DIAGNOSTICS method=POST request_id=" + requestId);
            assertThat(logs.get(2)).isEqualTo("INSTAGRAM_WEBHOOK_SIGNATURE_VERDICT method=POST request_id=" + requestId + " verdict=ACCEPTED");
            assertThat(logs.get(3)).isEqualTo("INSTAGRAM_WEBHOOK_REQUEST_COMPLETED method=POST request_id=" + requestId + " status=200 outcome=ACKNOWLEDGED");
            for (String log : logs) assertThat(log).doesNotContain("private-accepted-signature", "private-accepted-query",
                    "private-accepted-message", "private-accepted-sender", "/api/integrations/instagram/webhook");
        } finally {
            logger.detachAppender(captured); captured.stop();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import(GoogleOAuthSecurityIntegrationTest.TestConfiguration.class)
    static class Config {
        @Bean @Primary GatewaySecurityProperties instagramSecurityProperties() {
            var old = new GoogleOAuthSecurityIntegrationTest.TestConfiguration().securityProperties();
            var routes = new ArrayList<>(old.publicRoutes());
            routes.add("GET:/api/integrations/instagram/callback"); routes.add("GET:/api/integrations/instagram/webhook"); routes.add("POST:/api/integrations/instagram/webhook");
            routes.add("GET:/api/integrations/instagram/webhook/unified"); routes.add("POST:/api/integrations/instagram/webhook/unified");
            routes.add("POST:/api/internal/conversations/ai-turn/claim");
            routes.add("POST:/api/internal/conversations/ai-turn/claim-batch");
            routes.add("POST:/api/internal/conversations/ai-turn/admit");
            routes.add("POST:/api/internal/conversations/ai-turn/fail");
            routes.add("POST:/api/internal/conversations/ai-turn/complete");
            return new GatewaySecurityProperties(routes, old.tenantHeaderName(), old.sellerHeaderName(), old.requestIdHeaderName(), old.internalApi(), old.jwt(), old.cors());
        }
        @Bean @Primary InternalServiceAuthenticationFilter instagramInternalSecurity(
                GatewaySecurityProperties properties, ApiProblemResponseWriter writer) {
            return new InternalServiceAuthenticationFilter(properties, writer);
        }
        @Bean InstagramProperties instagramProperties() { return new InstagramProperties(); }
        @Bean InstagramIntegrationService integrationService() { return mock(InstagramIntegrationService.class); }
        @Bean InstagramOAuthStateStore stateStore() { return mock(InstagramOAuthStateStore.class); }
        @Bean SellerIntegrationStore integrationStore() { return mock(SellerIntegrationStore.class); }
        @Bean InstagramApiClient instagramApi() { return mock(InstagramApiClient.class); }
        @Bean InstagramWebhookSignature signature() { return mock(InstagramWebhookSignature.class); }
        @Bean InstagramWebhookInbox inbox() { return mock(InstagramWebhookInbox.class); }
        @Bean ConversationAiTurnService aiTurns() { return mock(ConversationAiTurnService.class); }
        @Bean ConversationAiTurnController aiTurnController(ConversationAiTurnService turns) {
            return new ConversationAiTurnController(turns);
        }
        @Bean InstagramIntegrationController instagramController(InstagramIntegrationService service, InstagramOAuthStateStore states,
                SellerIntegrationStore store, InstagramApiClient api, InstagramProperties properties) {
            return new InstagramIntegrationController(service, states, store, api, properties);
        }
        @Bean InstagramWebhookController webhookController(InstagramProperties props, InstagramWebhookSignature sig, InstagramWebhookInbox inbox, ObjectMapper mapper) {
            return new InstagramWebhookController(props, sig, inbox, mapper);
        }
    }
}
