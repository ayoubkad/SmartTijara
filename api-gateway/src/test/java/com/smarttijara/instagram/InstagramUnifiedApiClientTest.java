package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** All credentials and provider responses are synthetic; no Meta requests are made. */
class InstagramUnifiedApiClientTest {
    private InstagramProperties properties;
    private MockRestServiceServer server;
    private InstagramApiClient client;

    @BeforeEach
    void setup() {
        properties = InstagramSecurityTest.properties();
        properties.setUnifiedEnabled(true);
        properties.setMetaAppId("900001");
        properties.setMetaAppSecret("meta-secret-test");
        properties.setUnifiedConfigId("900002");
        properties.setUnifiedApiVersion("v26.0");
        var mapper = new ObjectMapper();
        var builder = InstagramApiClient.configureBuilder(RestClient.builder(), mapper);
        server = MockRestServiceServer.bindTo(builder).build();
        client = new InstagramApiClient(properties, mapper, builder.build());
    }

    @Test
    void unifiedAuthorizationUsesMetaConfigurationAndCodeGrantWithoutLegacyScopesOrSecrets() {
        URI uri = URI.create(client.unifiedAuthorizationUrl("secure-state"));
        assertThat(uri.getHost()).isEqualTo("www.facebook.com");
        assertThat(uri.getPath()).isEqualTo("/dialog/oauth");
        assertThat(query(uri)).contains("client_id=900001", "config_id=900002", "state=secure-state",
                "response_type=code", "prompt=login", "redirect_uri=" + properties.getRedirectUri())
                .doesNotContain("scope=", "instagram_business", "meta-secret-test", properties.getClientSecret());
    }

    @Test
    void exchangeUsesMetaCredentialsAndValidatesTokenBeforeReturningServerOnlyMetadata() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/oauth/access_token");
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
            assertThat(query(request.getURI())).contains("client_id=900001", "client_secret=meta-secret-test", "code=code-test")
                    .doesNotContain(properties.getClientId(), properties.getClientSecret());
        }).andRespond(withSuccess("{\"access_token\":\"unified-token-test\",\"token_type\":\"bearer\"}", MediaType.APPLICATION_JSON));
        expectDebug("{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                + "\"scopes\":[\"instagram_basic\",\"instagram_manage_messages\"]}");
        expectBusiness();
        var token = client.exchangeUnifiedCode("code-test");
        assertThat(token.value()).isEqualTo("unified-token-test");
        assertThat(token.expiresAt()).isEqualTo(Instant.parse("2100-01-01T00:00:00Z"));
        assertThat(token.nonExpiring()).isFalse();
        assertThat(token.businessId()).isEqualTo("800001");
        assertThat(token.scopes()).containsExactly("instagram_basic", "instagram_manage_messages");
        assertThat(token.toString()).doesNotContain("unified-token-test", "meta-secret-test");
        server.verify();
    }

    @Test
    void explicitConfigurationIsRequiredBeforeZeroExpiryIsAccepted() {
        properties.setUnifiedNonExpiringTokens(true);
        expectDebug(validDebug("0"));
        expectBusiness();
        var token = client.unifiedTokenMetadata("unified-token-test");
        assertThat(token.nonExpiring()).isTrue();
        assertThat(token.expiresAt()).isNull();
        server.verify();
    }

    @Test
    void positiveDataAccessExpiryBoundsNonExpiringConfiguration() {
        properties.setUnifiedNonExpiringTokens(true);
        expectDebug(validDebug("0").replace("\"scopes\"", "\"data_access_expires_at\":4102444800,\"scopes\""));
        expectBusiness();
        var token = client.unifiedTokenMetadata("unified-token-test");
        assertThat(token.nonExpiring()).isFalse();
        assertThat(token.expiresAt()).isEqualTo(Instant.parse("2100-01-01T00:00:00Z"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1", "null", "\"4102444800\""})
    void unknownUnapprovedOrExpiredLifetimeNeverBecomesSixtyDays(String expiry) {
        expectDebug(validDebug(expiry));
        assertThatThrownBy(() -> client.unifiedTokenMetadata("unified-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @Test
    void absentExpiryFailsEvenWhenConfigurationIsDeclaredNonExpiring() {
        properties.setUnifiedNonExpiringTokens(true);
        expectDebug(validDebug("0").replace("\"expires_at\":0,", ""));
        assertThatThrownBy(() -> client.unifiedTokenMetadata("unified-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"app_id\":\"other-app\",\"is_valid\":true,\"expires_at\":4102444800,\"scopes\":[\"instagram_basic\",\"instagram_manage_messages\"]}",
            "{\"app_id\":\"900001\",\"is_valid\":false,\"expires_at\":4102444800,\"scopes\":[\"instagram_basic\",\"instagram_manage_messages\"]}",
            "{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,\"scopes\":[\"instagram_basic\"]}",
            "{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,\"scopes\":[\"instagram_business_basic\"]}",
            "{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,\"scopes\":[\"instagram_manage_messages\"]}",
            "{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,\"scopes\":[\"instagram_business_manage_messages\"]}",
            "{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,\"scopes\":[]}"
    })
    void wrongAppRevocationOrDeniedPermissionStopsConnection(String metadata) {
        expectDebug(metadata);
        assertThatThrownBy(() -> client.unifiedTokenMetadata("unified-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @Test
    void businessScopeVariantsSucceedInUnifiedTokenMetadata() {
        expectDebug("{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                + "\"scopes\":[\"instagram_business_basic\",\"instagram_business_manage_messages\"]}");
        expectBusiness();
        var token = client.unifiedTokenMetadata("unified-token-test");
        assertThat(token.scopes()).containsExactly("instagram_business_basic", "instagram_business_manage_messages");
        server.verify();
    }

    @Test
    void mixedScopeVariantsSucceedInUnifiedTokenMetadata() {
        expectDebug("{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                + "\"scopes\":[\"instagram_basic\",\"instagram_business_manage_messages\"]}");
        expectBusiness();
        var token = client.unifiedTokenMetadata("unified-token-test");
        assertThat(token.scopes()).containsExactly("instagram_basic", "instagram_business_manage_messages");
        server.verify();
    }

    @Test
    void exchangeCodeWithBusinessScopesSucceeds() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/oauth/access_token");
        }).andRespond(withSuccess("{\"access_token\":\"unified-token-test\",\"token_type\":\"bearer\"}", MediaType.APPLICATION_JSON));
        expectDebug("{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                + "\"scopes\":[\"instagram_business_basic\",\"instagram_business_manage_messages\"]}");
        expectBusiness();
        var token = client.exchangeUnifiedCode("code-test");
        assertThat(token.value()).isEqualTo("unified-token-test");
        assertThat(token.scopes()).containsExactly("instagram_business_basic", "instagram_business_manage_messages");
        server.verify();
    }

    @Test
    void oauthStageLogsInternalFailureOutcomeWhenConnectionFailureOccurs() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(InstagramApiClient.class);
        var captured = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        try {
            expectDebug("{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,\"scopes\":[\"instagram_basic\"]}");
            assertThatThrownBy(() -> client.unifiedTokenMetadata("unified-token-test"))
                    .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
            String logs = captured.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                    .collect(java.util.stream.Collectors.joining("\n"));
            assertThat(logs).contains("stage=unified_token_validation status=FAIL outcome=missing_permission meta_error_code=0 meta_error_subcode=0");
            server.verify();
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    void oauthStageLogsOutcomeWhenInstagramApiExceptionHasCodeZero() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(InstagramApiClient.class);
        var captured = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        try {
            server.expect(anything()).andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                    .body("{\"message\":\"bad request without code\"}"));
            assertThatThrownBy(() -> client.unifiedTokenMetadata("unified-token-test"))
                    .isInstanceOf(InstagramApiException.class);
            String logs = captured.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                    .collect(java.util.stream.Collectors.joining("\n"));
            assertThat(logs).contains("stage=unified_token_validation status=FAIL outcome=http_400 meta_error_code=0 meta_error_subcode=0");
            server.verify();
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    void unifiedTokenMetadataFallsBackToIdWhenClientBusinessIdIsMissingOnMe() {
        expectDebug("{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                + "\"scopes\":[\"instagram_business_basic\",\"instagram_business_manage_messages\"],"
                + "\"user_id\":\"555001\"}");
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me");
            assertThat(query(request.getURI())).isEqualTo("fields=client_business_id");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("{\"id\":\"600001\"}", MediaType.APPLICATION_JSON));
        var token = client.unifiedTokenMetadata("unified-token-test");
        assertThat(token.businessId()).isEqualTo("600001");
        server.verify();
    }

    @Test
    void unifiedTokenMetadataFallsBackToDebugTokenUserIdWhenMeCallFails() {
        expectDebug("{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                + "\"scopes\":[\"instagram_basic\",\"instagram_manage_messages\"],"
                + "\"user_id\":\"555002\"}");
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me");
            assertThat(query(request.getURI())).isEqualTo("fields=client_business_id");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":100,\"message\":\"Tried accessing nonexisting field\"}}"));
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me");
            assertThat(query(request.getURI())).isEqualTo("fields=id");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":100,\"message\":\"Tried accessing nonexisting field\"}}"));
        var token = client.unifiedTokenMetadata("unified-token-test");
        assertThat(token.businessId()).isEqualTo("555002");
        server.verify();
    }

    @Test
    void unifiedTokenMetadataAcceptsScopesFromGranularScopes() {
        expectDebug("{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                + "\"granular_scopes\":[{\"scope\":\"instagram_business_basic\",\"target_ids\":[\"17841401\"]},"
                + "{\"scope\":\"instagram_business_manage_messages\",\"target_ids\":[\"17841401\"]}],"
                + "\"profile_id\":\"17841401\"}");
        expectBusiness();
        var token = client.unifiedTokenMetadata("unified-token-test");
        assertThat(token.scopes()).containsExactly("instagram_business_basic", "instagram_business_manage_messages");
        assertThat(token.businessId()).isEqualTo("800001");
        server.verify();
    }

    @Test
    void extractBusinessIdFollowsPriorityOrder() throws Exception {
        var mapper = new ObjectMapper();
        var bizWithClient = mapper.readTree("{\"client_business_id\":\"111\",\"id\":\"222\"}");
        var debugData = mapper.readTree("{\"profile_id\":\"333\",\"granular_scopes\":[{\"target_ids\":[\"444\"]}],\"business_id\":\"555\",\"user_id\":\"666\"}");
        assertThat(InstagramApiClient.extractBusinessId(bizWithClient, debugData)).isEqualTo("111");

        var bizWithoutClient = mapper.readTree("{\"id\":\"222\"}");
        assertThat(InstagramApiClient.extractBusinessId(bizWithoutClient, debugData)).isEqualTo("333");

        var debugWithoutProfile = mapper.readTree("{\"granular_scopes\":[{\"target_ids\":[\"444\"]}],\"business_id\":\"555\",\"user_id\":\"666\"}");
        assertThat(InstagramApiClient.extractBusinessId(bizWithoutClient, debugWithoutProfile)).isEqualTo("444");

        var debugWithoutGranular = mapper.readTree("{\"business_id\":\"555\",\"user_id\":\"666\"}");
        assertThat(InstagramApiClient.extractBusinessId(bizWithoutClient, debugWithoutGranular)).isEqualTo("555");

        var debugWithoutBiz = mapper.readTree("{\"user_id\":\"666\"}");
        assertThat(InstagramApiClient.extractBusinessId(bizWithoutClient, debugWithoutBiz)).isEqualTo("222");

        assertThat(InstagramApiClient.extractBusinessId(null, debugWithoutBiz)).isEqualTo("666");

        var emptyBiz = mapper.readTree("{}");
        var emptyDebug = mapper.readTree("{}");
        assertThatThrownBy(() -> InstagramApiClient.extractBusinessId(emptyBiz, emptyDebug))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
    }

    @Test
    void tokenExchangeProviderErrorsExposeOnlySafeNumericDiagnostics() {
        server.expect(anything()).andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"code\":190,\"message\":\"code-test meta-secret-test PRIVATE\"}}"));
        assertThatThrownBy(() -> client.exchangeUnifiedCode("code-test"))
                .isInstanceOfSatisfying(InstagramApiException.class, error -> {
                    assertThat(error.code()).isEqualTo(190);
                    assertThat(error.getMessage()).doesNotContain("code-test", "meta-secret-test", "PRIVATE");
                    assertThat(error.getCause()).isNull();
                });
        server.verify();
    }

    @Test
    void accountDiscoveryPreservesEveryAccountAndPagesOnlyUsingFixedHostAndOpaqueCursor() {
        expectGet("me/assigned_instagram_accounts", "{\"data\":[{\"id\":\"17841401\",\"username\":\"first\"}],"
                + "\"paging\":{\"next\":\"https://attacker.example/?access_token=PRIVATE\",\"cursors\":{\"after\":\"opaque+cursor\"}}}");
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me/assigned_instagram_accounts");
            assertThat(query(request.getURI())).contains("after=opaque+cursor", "fields=id,username").doesNotContain("access_token");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"17841402\",\"username\":\"second\"}]}", MediaType.APPLICATION_JSON));
        assertThat(client.assignedAccounts("unified-token-test")).extracting(InstagramApiClient.Profile::accountId)
                .containsExactly("17841401", "17841402");
        server.verify();
    }

    @Test
    void emptyAssignedAccountListIsReturnedExplicitly() {
        expectGet("me/assigned_instagram_accounts", "{\"data\":[]}");
        assertThat(client.assignedAccounts("unified-token-test")).isEmpty();
        server.verify();
    }

    @Test
    void repeatedPagingCursorCannotAuthorizeAnIncompleteAccountList() {
        expectGet("me/assigned_instagram_accounts", "{\"data\":[],\"paging\":{\"next\":\"ignored\",\"cursors\":{\"after\":\"same\"}}}");
        expectGet("me/assigned_instagram_accounts", "{\"data\":[],\"paging\":{\"next\":\"ignored\",\"cursors\":{\"after\":\"same\"}}}");
        assertThatThrownBy(() -> client.assignedAccounts("unified-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @Test
    void unifiedProfileNeverUsesMeAndRejectsDifferentProviderAccount() {
        expectGet("17841401", "{\"id\":\"17841402\",\"username\":\"same-name\"}");
        assertThatThrownBy(() -> client.unifiedProfile("17841401", "unified-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @Test
    void readOnlyCapabilitiesUseExplicitInstagramIdAndRequiredPermissions() {
        expectGet("17841401/media", "{\"data\":[]}");
        expectGet("17841401/conversations", "{\"data\":[]}");
        client.verifyUnifiedCapabilities("17841401", "unified-token-test");
        server.verify();
    }

    @Test
    void subscriptionMustBeCreatedAndThenVerifiedForTheMetaAppAndMessagesField() {
        expectSubscription();
        expectGet("17841401/subscribed_apps", "{\"data\":[{\"id\":\"900001\",\"subscribed_fields\":[\"messages\"]}]}");
        client.subscribeUnified("17841401", "unified-token-test");
        server.verify();
    }

    @Test
    void acceptedSubscriptionWriteWithMissingMessagesFieldCannotVerifyConnection() {
        expectSubscription();
        expectGet("17841401/subscribed_apps", "{\"data\":[{\"id\":\"900001\",\"subscribed_fields\":[\"comments\"]}]}");
        assertThatThrownBy(() -> client.subscribeUnified("17841401", "unified-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @Test
    void subscriptionSucceedsWhenGetSubscribedAppsReturnsUnrecognizedAppIds() {
        expectSubscription();
        expectGet("17841401/subscribed_apps", "{\"data\":[{\"id\":\"different\",\"subscribed_fields\":[\"messages\"]}]}");
        client.subscribeUnified("17841401", "unified-token-test");
        server.verify();
    }

    @Test
    void subscriptionSucceedsWhenGetSubscribedAppsReturnsEmptyList() {
        expectSubscription();
        expectGet("17841401/subscribed_apps", "{\"data\":[]}");
        client.subscribeUnified("17841401", "unified-token-test");
        server.verify();
    }

    @Test
    void subscriptionSucceedsWhenGetSubscribedAppsFails() {
        expectSubscription();
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/subscribed_apps");
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withBadRequest());
        client.subscribeUnified("17841401", "unified-token-test");
        server.verify();
    }

    @Test
    void subscriptionSucceedsWhenGetSubscribedAppsMatchesClientId() {
        expectSubscription();
        expectGet("17841401/subscribed_apps", "{\"data\":[{\"id\":\"1077109891836051\",\"subscribed_fields\":[\"messages\"]}]}");
        client.subscribeUnified("17841401", "unified-token-test");
        server.verify();
    }

    @Test
    void subscriptionSucceedsWhenGetSubscribedAppsMatchesMetaAppIdWithoutSubscribedFieldsArray() {
        expectSubscription();
        expectGet("17841401/subscribed_apps", "{\"data\":[{\"id\":\"900001\"}]}");
        client.subscribeUnified("17841401", "unified-token-test");
        server.verify();
    }

    @Test
    void subscriptionFailsWhenPostReturnsSuccessFalse() {
        server.expect(requestTo("https://graph.facebook.com/v26.0/17841401/subscribed_apps"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andExpect(content().string("subscribed_fields=messages"))
                .andRespond(withSuccess("{\"success\":false}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.subscribeUnified("17841401", "unified-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @Test
    void participantsAreProviderIdsForHistoryProofWithoutUsernameMatching() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/conversations");
            assertThat(query(request.getURI())).contains("participants{id}").doesNotContain("username", "access_token");
        }).andRespond(withSuccess("{\"data\":[{\"id\":\"new-conversation-format\",\"participants\":{\"data\":[{\"id\":\"17841401\"},{\"id\":\"500001\"}]}}]}", MediaType.APPLICATION_JSON));
        assertThat(client.unifiedParticipants("17841401", "unified-token-test")).contains("17841401", "500001");
        server.verify();
    }

    @Test
    void missingParticipantCollectionCannotProveHistoricalIdentity() {
        expectGet("17841401/conversations", "{\"data\":[{\"id\":\"thread\"}]}");
        assertThatThrownBy(() -> client.unifiedParticipants("17841401", "unified-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @Test
    void rollbackIdentityProofReadsExactLegacyParticipantIdsWithBoundedFixedHostPaging() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.instagram.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/conversations");
            assertThat(query(request.getURI())).contains("participants{id}", "platform=instagram")
                    .doesNotContain("access_token", "username");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer legacy-token-test"))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"legacy-thread-1\",\"participants\":{\"data\":[{\"id\":\"17841401\"},{\"id\":\"500001\"}]}}],"
                        + "\"paging\":{\"next\":\"https://attacker.example/?access_token=PRIVATE\",\"cursors\":{\"after\":\"opaque+cursor\"}}}", MediaType.APPLICATION_JSON));
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.instagram.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/conversations");
            assertThat(query(request.getURI())).contains("after=opaque+cursor").doesNotContain("access_token");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer legacy-token-test"))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"legacy-thread-2\",\"participants\":{\"data\":[{\"id\":\"17841401\"},{\"id\":\"500002\"}]}}]}", MediaType.APPLICATION_JSON));
        assertThat(client.legacyParticipants("17841401", "legacy-token-test")).containsExactlyInAnyOrder("17841401", "500001", "500002");
        server.verify();
    }

    @Test
    void rollbackProofRejectsIncompleteParticipantCollections() {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith("https://graph.instagram.com/v26.0/17841401/conversations?")))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"legacy-thread\",\"participants\":{\"data\":[{\"id\":\"17841401\"}],"
                        + "\"paging\":{\"next\":\"ignored\",\"cursors\":{\"after\":\"more\"}}}}]}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.legacyParticipants("17841401", "legacy-token-test"))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        server.verify();
    }

    @Test
    void rollbackProofReturnsEmptyRatherThanInventingAnIdentityWhenProviderHasNoThreads() {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith("https://graph.instagram.com/v26.0/17841401/conversations?")))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        assertThat(client.legacyParticipants("17841401", "legacy-token-test")).isEmpty();
        server.verify();
    }

    @Test
    void unifiedTextAndImageSendsKeepRecipientPayloadAndUseNewHostAndToken() {
        server.expect(requestTo("https://graph.facebook.com/v26.0/17841401/messages"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andExpect(content().json("{\"recipient\":{\"id\":\"500001\"},\"message\":{\"text\":\"hello\"}}"))
                .andRespond(withSuccess("{\"recipient_id\":\"500001\",\"message_id\":\"new-mid-1\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://graph.facebook.com/v26.0/17841401/messages"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andExpect(content().json("{\"recipient\":{\"id\":\"500001\"},\"message\":{\"attachment\":{\"type\":\"image\",\"payload\":{\"url\":\"https://cdn.example/image.jpg\"}}}}"))
                .andRespond(withSuccess("{\"message_id\":\"new-mid-2\"}", MediaType.APPLICATION_JSON));
        assertThat(client.sendText(InstagramConnectionMode.UNIFIED_LOGIN, "17841401", "500001", "hello", "unified-token-test"))
                .isEqualTo("new-mid-1");
        assertThat(client.sendImage(InstagramConnectionMode.UNIFIED_LOGIN, "17841401", "500001", "https://cdn.example/image.jpg", "unified-token-test"))
                .isEqualTo("new-mid-2");
        server.verify();
    }

    @Test
    void unifiedMediaRetainsExistingInternalMediaContract() {
        expectGet("17841401/media", "{\"data\":[{\"id\":\"700001\",\"media_type\":\"IMAGE\",\"media_url\":\"https://cdn.example/media.jpg\"}]}");
        var media = client.media(InstagramConnectionMode.UNIFIED_LOGIN, "17841401", "unified-token-test", false, null);
        assertThat(media.path("data").get(0).path("media_url").asText()).isEqualTo("https://cdn.example/media.jpg");
        server.verify();
    }

    @Test
    void exchangeUnifiedCodeWithTextJavascriptContentTypeSucceeds() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/oauth/access_token");
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
            assertThat(request.getHeaders().getAccept()).isNotEmpty();
        }).andRespond(withSuccess("{\"access_token\":\"unified-token-test\",\"token_type\":\"bearer\"}",
                MediaType.parseMediaType("text/javascript; charset=UTF-8")));
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/debug_token");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer 900001|meta-secret-test"))
                .andRespond(withSuccess("{\"data\":{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                        + "\"scopes\":[\"instagram_business_basic\",\"instagram_business_manage_messages\"]}}",
                        MediaType.parseMediaType("text/javascript; charset=UTF-8")));
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("{\"id\":\"600001\",\"client_business_id\":\"800001\"}",
                        MediaType.parseMediaType("text/javascript; charset=UTF-8")));

        var token = client.exchangeUnifiedCode("code-test");
        assertThat(token.value()).isEqualTo("unified-token-test");
        assertThat(token.businessId()).isEqualTo("800001");
        assertThat(token.scopes()).containsExactly("instagram_business_basic", "instagram_business_manage_messages");
        server.verify();
    }

    @Test
    void unifiedTokenMetadataWithTextPlainContentTypeSucceeds() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/debug_token");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer 900001|meta-secret-test"))
                .andRespond(withSuccess("{\"data\":{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                        + "\"scopes\":[\"instagram_basic\",\"instagram_manage_messages\"]}}",
                        MediaType.parseMediaType("text/plain; charset=UTF-8")));
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("{\"id\":\"600001\",\"client_business_id\":\"800001\"}",
                        MediaType.parseMediaType("text/plain; charset=UTF-8")));

        var token = client.unifiedTokenMetadata("unified-token-test");
        assertThat(token.value()).isEqualTo("unified-token-test");
        assertThat(token.businessId()).isEqualTo("800001");
        assertThat(token.scopes()).containsExactly("instagram_basic", "instagram_manage_messages");
        server.verify();
    }

    @Test
    void assignedAccountsWithTextJavascriptAndTextPlainSucceeds() {
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me/assigned_instagram_accounts");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"17841401\",\"username\":\"store_official\"}]}",
                        MediaType.parseMediaType("text/javascript; charset=UTF-8")));

        var accounts = client.assignedAccounts("unified-token-test");
        assertThat(accounts).hasSize(1);
        assertThat(accounts.get(0).accountId()).isEqualTo("17841401");
        assertThat(accounts.get(0).username()).isEqualTo("store_official");
        server.verify();
    }

    @Test
    void unconfiguredRestClientHandlesTextJavascriptWithoutUnknownContentTypeException() {
        var rawBuilder = RestClient.builder();
        var rawServer = MockRestServiceServer.bindTo(rawBuilder).build();
        var rawClient = new InstagramApiClient(properties, new ObjectMapper(), rawBuilder.build());

        rawServer.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/debug_token");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer 900001|meta-secret-test"))
                .andRespond(withSuccess("{\"data\":{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":4102444800,"
                        + "\"scopes\":[\"instagram_basic\",\"instagram_manage_messages\"]}}",
                        MediaType.parseMediaType("text/javascript; charset=UTF-8")));
        rawServer.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("{\"id\":\"600001\",\"client_business_id\":\"800001\"}",
                        MediaType.parseMediaType("text/javascript; charset=UTF-8")));

        var token = rawClient.unifiedTokenMetadata("unified-token-test");
        assertThat(token.value()).isEqualTo("unified-token-test");
        assertThat(token.businessId()).isEqualTo("800001");
        rawServer.verify();
    }

    @Test
    void unifiedParticipantsWithCursorsOnlySucceedsWithoutPagingNext() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/conversations");
            assertThat(query(request.getURI())).contains("platform=instagram", "fields=participants{id}", "limit=100");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("""
                        {
                          "data": [
                            {
                              "id": "t_1001",
                              "participants": {
                                "data": [
                                  {"id": "17841401"},
                                  {"id": "99999"}
                                ],
                                "paging": {
                                  "cursors": {
                                    "before": "curs_before",
                                    "after": "curs_after"
                                  }
                                }
                              }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        var participants = client.unifiedParticipants("17841401", "unified-token-test");
        assertThat(participants).containsExactlyInAnyOrder("17841401", "99999");
        server.verify();
    }

    @Test
    void unifiedParticipantsWithPagingNextRejectsIdentity() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/conversations");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("""
                        {
                          "data": [
                            {
                              "id": "t_1001",
                              "participants": {
                                "data": [
                                  {"id": "17841401"},
                                  {"id": "99999"}
                                ],
                                "paging": {
                                  "cursors": {
                                    "after": "curs_after"
                                  },
                                  "next": "https://graph.facebook.com/v26.0/t_1001/participants?after=curs_after"
                                }
                              }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.unifiedParticipants("17841401", "unified-token-test"))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,
                        e -> assertThat(e.outcome()).isEqualTo("identity_not_verified"));
        server.verify();
    }

    private void expectDebug(String data) {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/debug_token");
            assertThat(query(request.getURI())).isEqualTo("input_token=unified-token-test");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer 900001|meta-secret-test"))
                .andRespond(withSuccess("{\"data\":" + data + "}", MediaType.APPLICATION_JSON));
    }

    private void expectBusiness() {
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me");
            assertThat(query(request.getURI())).isEqualTo("fields=client_business_id");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess("{\"id\":\"600001\",\"client_business_id\":\"800001\"}", MediaType.APPLICATION_JSON));
    }

    private void expectGet(String path, String response) {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/" + path);
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }

    private void expectSubscription() {
        server.expect(requestTo("https://graph.facebook.com/v26.0/17841401/subscribed_apps"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer unified-token-test"))
                .andExpect(content().string("subscribed_fields=messages"))
                .andRespond(withSuccess("{\"success\":true}", MediaType.APPLICATION_JSON));
    }

    private static String validDebug(String expiry) {
        return "{\"app_id\":\"900001\",\"is_valid\":true,\"expires_at\":" + expiry
                + ",\"scopes\":[\"instagram_basic\",\"instagram_manage_messages\"]}";
    }

    private static String query(URI uri) {
        return URLDecoder.decode(uri.getRawQuery(), StandardCharsets.UTF_8);
    }
}
