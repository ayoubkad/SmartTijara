package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;
import org.slf4j.LoggerFactory;

class InstagramApiClientTest {
    private MockRestServiceServer server;
    private InstagramApiClient client;

    @BeforeEach
    void setup() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new InstagramApiClient(InstagramSecurityTest.properties(), new ObjectMapper(), builder.build());
    }

    @Test
    void authorizationUsesInstagramProductIdStateAndOnlyTwoV1Scopes() {
        URI uri = URI.create(client.authorizationUrl("browser-state"));
        String query = URLDecoder.decode(uri.getRawQuery(), StandardCharsets.UTF_8);
        assertThat(uri.getHost()).isEqualTo("www.instagram.com");
        assertThat(uri.getPath()).isEqualTo("/oauth/authorize");
        assertThat(query).contains("client_id=1077109891836051", "state=browser-state",
                "scope=instagram_business_basic,instagram_business_manage_messages", "enable_fb_login=false");
        assertThat(query).doesNotContain("manage_comments", "content_publish", "manage_insights", "test-oauth-secret");
    }

    @Test
    void currentDataArrayCodeResponseExchangesOnBackendAndPreservesGrantedScopes() {
        exchangeResponse("{\"data\":[{\"access_token\":\"short-test-token\",\"user_id\":\"app-scoped-id\",\"permissions\":\"instagram_business_basic,instagram_business_manage_messages,instagram_business_manage_comments\"}]}");
        expectLongToken("{\"access_token\":\"long-test-token\",\"expires_in\":5184000}");
        var token = client.exchangeCode("test-authorization-code");
        assertThat(token.value()).isEqualTo("long-test-token");
        assertThat(token.scopes()).containsExactlyElementsOf(InstagramApiClient.SCOPES);
        assertThat(token.toString()).doesNotContain(token.value());
        server.verify();
    }

    @Test
    void topLevelCompatibilityResponseIsAcceptedButMissingPermissionNeverConnects() {
        exchangeResponse("{\"access_token\":\"short-test-token\",\"permissions\":\"instagram_business_basic\"}");
        assertThatThrownBy(() -> client.exchangeCode("test-authorization-code"))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,
                        error -> assertThat(error.outcome()).isEqualTo("missing_permission"));
        server.verify();
    }

    @Test
    void topLevelCodeResponseAndArrayLongTokenBothWork() {
        exchangeResponse("{\"access_token\":\"short-test-token\",\"permissions\":\"instagram_business_basic instagram_business_manage_messages\"}");
        expectLongToken("{\"data\":[{\"access_token\":\"long-test-token\",\"expires_in\":5180000}]}");
        assertThat(client.exchangeCode("test-authorization-code").expiresIn()).isEqualTo(5180000);
        server.verify();
    }

    @Test
    void arrayPermissionsAreAcceptedWithoutTreatingJacksonAsTextAsDenial() {
        exchangeResponse("{\"data\":[{\"access_token\":\"short-test-token\",\"permissions\":[\"instagram_business_manage_messages\",\"instagram_business_basic\"]}]}");
        expectLongToken("{\"access_token\":\"long-test-token\",\"expires_in\":5184000}");
        assertThat(client.exchangeCode("test-authorization-code").scopes()).containsExactlyInAnyOrderElementsOf(InstagramApiClient.SCOPES);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"permissions\":null", ",\"permissions\":{\"unexpected\":true}", ",\"permissions\":[false]"})
    void unavailablePermissionMetadataIsUnknownAndAllowsFreshCapabilityVerification(String metadata) {
        exchangeResponse("{\"access_token\":\"short-test-token\"" + metadata + "}");
        expectLongToken("{\"access_token\":\"long-test-token\",\"expires_in\":5184000}");
        assertThat(client.exchangeCode("test-authorization-code").scopes()).isEmpty();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "[]", "[\"instagram_business_basic\"]", "\"instagram_business_basic\""})
    void recognizedEmptyOrPartialPermissionsFailBeforeLongLivedExchange(String permissions) {
        exchangeResponse("{\"access_token\":\"short-test-token\",\"permissions\":" + permissions + "}");
        assertThatThrownBy(() -> client.exchangeCode("test-authorization-code"))
                .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,
                        failure -> assertThat(failure.outcome()).isEqualTo("missing_permission"));
        server.verify();
    }

    @Test
    void malformedShortCredentialIsAnExchangeErrorRatherThanPermissionDenial() {
        exchangeResponse("{\"permissions\":null}");
        assertThatThrownBy(() -> client.exchangeCode("test-authorization-code")).isInstanceOf(InstagramApiException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "12345", "{}", "\" \""})
    void nonTextOrBlankShortCredentialNeverReachesLongLivedExchange(String credential) {
        exchangeResponse("{\"access_token\":" + credential + "}");
        assertThatThrownBy(() -> client.exchangeCode("test-authorization-code")).isInstanceOf(InstagramApiException.class);
        server.verify();
    }

    @Test
    void freshTokenProbesUseProfessionalIdReadOnlyCollectionsAndNoPermissionIntrospection() {
        expectProbe("media", "fresh-token", "{\"data\":[]}");
        expectProbe("conversations", "fresh-token", "{\"data\":[]}");
        expectProbe("stories", "fresh-token", "{\"data\":[]}");
        client.verifyCapabilities("17841401", "fresh-token");
        server.verify();
    }

    @Test
    void messagingDenialStopsRequiredCapabilityValidationAndPreservesSafeMetaCode() {
        expectProbe("media", "fresh-token", "{\"data\":[]}");
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/conversations"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer fresh-token"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"message\":\"private provider message\",\"code\":200,\"error_subcode\":2018336}}"));
        assertThatThrownBy(() -> client.verifyCapabilities("17841401", "fresh-token"))
                .isInstanceOfSatisfying(InstagramApiException.class, error -> {
                    assertThat(error.code()).isEqualTo(200);
                    assertThat(error.subcode()).isEqualTo(2018336);
                });
        server.verify();
    }

    @Test
    void optionalStoriesFailureDoesNotRejectRequiredCapabilities() {
        expectProbe("media", "fresh-token", "{\"data\":[]}");
        expectProbe("conversations", "fresh-token", "{\"data\":[]}");
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/stories"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":100}}"));
        client.verifyCapabilities("17841401", "fresh-token");
        server.verify();
    }

    @Test
    void malformedSuccessfulCollectionIsNotEvidenceOfCapability() {
        expectProbe("media", "fresh-token", "{\"unexpected\":true}");
        assertThatThrownBy(() -> client.verifyCapabilities("17841401", "fresh-token")).isInstanceOf(InstagramApiException.class);
        server.verify();
    }

    @Test
    void successfulHttpErrorPayloadRetainsOnlyNumericDiagnosticsAndNeverProviderSecrets() {
        Logger logger = (Logger) LoggerFactory.getLogger(InstagramApiClient.class);
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        try {
            exchangeResponse("{\"error\":{\"message\":\"test-authorization-code short-test-token test-oauth-secret https://secret.example/\",\"code\":190,\"error_subcode\":463}}");
            assertThatThrownBy(() -> client.exchangeCode("test-authorization-code"))
                    .isInstanceOfSatisfying(InstagramApiException.class, error -> {
                        assertThat(error.code()).isEqualTo(190);
                        assertThat(error.subcode()).isEqualTo(463);
                        assertThat(error.getMessage()).isEqualTo("Instagram request failed.");
                        assertThat(error.getCause()).isNull();
                    });
            String logs = captured.list.stream().map(ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining("\n"));
            assertThat(logs).contains("stage=code_exchange status=FAIL", "meta_error_code=190", "meta_error_subcode=463")
                    .doesNotContain("test-authorization-code", "short-test-token", "test-oauth-secret", "https://secret.example/");
            server.verify();
        } finally {
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    void profileUsesProfessionalUserIdForWebhookRoutingAndRejectsPersonalAccounts() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.instagram.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/me");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-token"))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"111\",\"user_id\":\"17841401\",\"username\":\"creator\",\"account_type\":\"Media_Creator\"}]}", MediaType.APPLICATION_JSON));
        assertThat(client.profile("test-token")).isEqualTo(new InstagramApiClient.Profile("17841401", "creator", "MEDIA_CREATOR"));
        server.verify();
        server.reset();
        server.expect(anything()).andRespond(withSuccess("{\"id\":\"111\",\"user_id\":\"17841401\",\"username\":\"personal\",\"account_type\":\"PERSONAL\"}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.profile("test-token")).isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,
                e -> assertThat(e.outcome()).isEqualTo("ineligible_account"));
        server.verify();
    }

    @Test
    void mediaUsesFixedVersionedHostBearerTokenAndOpaqueCursor() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.instagram.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/media");
            String query = URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8);
            assertThat(query).contains("after=opaque-cursor", "caption", "media_product_type", "children{");
            assertThat(query).doesNotContain("access_token");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-token"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        assertThat(client.media("17841401", "test-token", false, "opaque-cursor").path("data")).isEmpty();
        server.verify();
    }

    @Test
    void storiesKeepTheVerifiedFieldContractWithoutFeedOnlyMetadata() {
        server.expect(request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/stories");
            String query = URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8);
            assertThat(query).contains("fields=id,media_type,media_url,thumbnail_url,permalink,timestamp", "limit=50");
            assertThat(query).doesNotContain("caption", "media_product_type", "children", "access_token");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-token"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        assertThat(client.media("17841401", "test-token", true, null).path("data")).isEmpty();
        server.verify();
    }

    @Test
    void providerErrorsDiscardRawMessagesUrlsAndTokensButRetainSafeStatusClassification() {
        server.expect(anything()).andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"message\":\"secret-test-token at request-url\",\"code\":190,\"error_subcode\":463}}"));
        assertThatThrownBy(() -> client.profile("test-token")).isInstanceOfSatisfying(InstagramApiException.class, error -> {
            assertThat(error.authorizationFailure()).isTrue();
            assertThat(error.connectionStatus()).isEqualTo("TOKEN_EXPIRED");
            assertThat(error.getMessage()).isEqualTo("Instagram request failed.");
            assertThat(error.getCause()).isNull();
        });
        server.verify();
    }

    @Test
    void sendProviderFailureRetainsOnlyFixedCategoryHttpStatusAndNumericMetaCodes() {
        assertSendFailure(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"message\":\"PRIVATE_BODY PRIVATE_TOKEN PRIVATE_TEXT PRIVATE_RECIPIENT https://private.example\",\"code\":190,\"error_subcode\":463}}"),
                InstagramApiException.class, "PROVIDER_ERROR", 400, 190, 463);
    }

    @Test
    void sendHttp200ErrorPayloadIsStillFailureWithoutExposingItsContent() {
        assertSendFailure(withSuccess("{\"error\":{\"message\":\"PRIVATE_BODY PRIVATE_TOKEN PRIVATE_TEXT PRIVATE_RECIPIENT\",\"code\":10,\"error_subcode\":2018336}}", MediaType.APPLICATION_JSON),
                InstagramApiException.class, "PROVIDER_ERROR", 200, 10, 2018336);
    }

    @Test
    void sendRateLimitPreservesRateLimitedExceptionAndDoesNotRepeatTheRequest() {
        assertSendFailure(withStatus(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"message\":\"PRIVATE_BODY\",\"code\":4,\"error_subcode\":0}}"),
                InstagramApiClient.RateLimited.class, "PROVIDER_ERROR", 429, 4, 0);
    }

    @Test
    void sendTimeoutRecordsTransportFailureWithoutPreservingExceptionMessageOrCause() {
        assertSendFailure(withException(new SocketTimeoutException("PRIVATE_BODY PRIVATE_TOKEN PRIVATE_TEXT PRIVATE_RECIPIENT https://private.example")),
                InstagramApiException.class, "TRANSPORT_ERROR", 0, 0, 0, "SOCKET_TIMEOUT");
    }

    @ParameterizedTest
    @MethodSource("transportFailures")
    void transportDiagnosticsExposeOnlyFixedCauseTaxonomy(Throwable failure, String cause) {
        assertSendFailure(withException(new java.io.IOException("PRIVATE_BODY PRIVATE_TOKEN https://private.example", failure)),
                InstagramApiException.class, "TRANSPORT_ERROR", 0, 0, 0, cause);
    }

    private static Stream<Arguments> transportFailures() {
        String privateDetails = "PRIVATE_BODY PRIVATE_TOKEN PRIVATE_TEXT PRIVATE_RECIPIENT https://private.example";
        return Stream.of(
                Arguments.of(new java.net.http.HttpConnectTimeoutException(privateDetails), "CONNECT_TIMEOUT"),
                Arguments.of(new java.net.http.HttpTimeoutException(privateDetails), "REQUEST_TIMEOUT"),
                Arguments.of(new SocketTimeoutException(privateDetails), "SOCKET_TIMEOUT"),
                Arguments.of(new java.net.ConnectException(privateDetails), "CONNECTION"),
                Arguments.of(new java.net.UnknownHostException(privateDetails), "DNS"),
                Arguments.of(new javax.net.ssl.SSLHandshakeException(privateDetails), "TLS"),
                Arguments.of(new java.io.InterruptedIOException(privateDetails), "INTERRUPTED"),
                Arguments.of(new InterruptedException(privateDetails), "INTERRUPTED"),
                Arguments.of(new java.io.IOException(privateDetails), "IO"));
    }

    @Test
    void transportCauseTraversalIsBoundedAndUnknownTypesStayOther() {
        var unknown = new IllegalArgumentException("PRIVATE_BODY");
        assertThat(InstagramApiClient.transportCause(unknown)).isEqualTo(InstagramApiException.TransportCause.OTHER);
        Throwable wrapped = new SocketTimeoutException("PRIVATE_BODY");
        for (int i = 0; i < 8; i++) wrapped = new IllegalStateException("PRIVATE_BODY", wrapped);
        assertThat(InstagramApiClient.transportCause(wrapped)).isEqualTo(InstagramApiException.TransportCause.OTHER);
        var cyclic = new IllegalStateException("PRIVATE_BODY");
        var other = new IllegalArgumentException("PRIVATE_BODY", cyclic);
        cyclic.initCause(other);
        assertThat(InstagramApiClient.transportCause(cyclic)).isEqualTo(InstagramApiException.TransportCause.OTHER);
    }

    @Test
    void unclassifiedTransportFailureDoesNotExposeItsMessageOrInventTimeout() {
        assertSendFailure(request -> { throw new org.springframework.web.client.ResourceAccessException(
                "PRIVATE_BODY PRIVATE_TOKEN PRIVATE_TEXT PRIVATE_RECIPIENT https://private.example"); },
                InstagramApiException.class, "TRANSPORT_ERROR", 0, 0, 0, "OTHER");
    }

    @Test
    void delayedSyntheticProviderIsRejectedAtOldDeadlineAndAcceptedWithinBoundedNewDeadline() throws Exception {
        var provider = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            provider.setExecutor(executor);
            provider.createContext("/synthetic/messages", exchange -> {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                try {
                    Thread.sleep(11_000);
                    byte[] body = "{\"message_id\":\"synthetic-delayed-message\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (java.io.IOException ignored) { /* The old deadline closes its connection. */ }
                finally { exchange.close(); }
            });
            provider.start();
            URI local = URI.create("http://127.0.0.1:" + provider.getAddress().getPort() + "/synthetic/messages");
            var baseline = delayedProviderClient(local, Duration.ofSeconds(10));
            long started = System.nanoTime();
            assertThatThrownBy(() -> baseline.sendText("17841401", "synthetic-recipient", "synthetic-text", "synthetic-token"))
                    .isInstanceOfSatisfying(InstagramApiException.class, error -> {
                        assertThat(error.category()).isEqualTo(InstagramApiException.FailureCategory.TRANSPORT_ERROR);
                        // The JDK and Spring deadline can race: either retains the typed
                        // timeout or exposes only IOException. Never inspect its message.
                        assertThat(error.transportCause()).isIn(InstagramApiException.TransportCause.IO,
                                InstagramApiException.TransportCause.REQUEST_TIMEOUT);
                    });
            assertThat(Duration.ofNanos(System.nanoTime() - started).toMillis()).isBetween(9_000L, 12_500L);
            assertThat(InstagramApiClient.READ_TIMEOUT).isEqualTo(Duration.ofSeconds(15));
            var bounded = delayedProviderClient(local, InstagramApiClient.READ_TIMEOUT);
            assertThat(bounded.sendText("17841401", "synthetic-recipient", "synthetic-text", "synthetic-token"))
                    .isEqualTo("synthetic-delayed-message");
            assertThat(requests.get()).isEqualTo(2); // One attempt per scenario; never a retry.
        } finally { provider.stop(0); }
    }

    private static InstagramApiClient delayedProviderClient(URI local, Duration readTimeout) {
        RestClient transport = RestClient.builder().requestFactory(InstagramApiClient.requestFactory(readTimeout))
                .requestInterceptor((request, body, execution) -> execution.execute(
                        new org.springframework.http.client.support.HttpRequestWrapper(request) {
                            @Override public URI getURI() { return local; }
                        }, body)).build();
        return new InstagramApiClient(InstagramSecurityTest.properties(), new ObjectMapper(), transport);
    }

    @Test
    void sendEmptyResponseRemainsFailedAndDistinctFromTransportOrProviderErrors() {
        assertSendFailure(withSuccess(), InstagramApiException.class, "EMPTY_RESPONSE", 200, 0, 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"message_id\":null}", "{\"message_id\":\" \"}"})
    void sendMissingMessageIdentifierIsNeverReportedAsAccepted(String body) {
        assertSendFailure(withSuccess(body, MediaType.APPLICATION_JSON), InstagramApiException.class,
                "MISSING_MESSAGE_ID", 200, 0, 0);
    }

    @Test
    void sendMalformedBodyRecordsClientBoundaryWithoutLeakingConverterError() {
        assertSendFailure(withSuccess("PRIVATE_BODY PRIVATE_TOKEN PRIVATE_TEXT PRIVATE_RECIPIENT https://private.example", MediaType.APPLICATION_JSON),
                InstagramApiException.class, "CLIENT_ERROR", 200, 0, 0);
    }

    @Test
    void sendDiagnosticNumbersAreNonnegativeEvenWhenProviderCodesAreMalformed() {
        assertSendFailure(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"message\":\"PRIVATE_BODY\",\"code\":-190,\"error_subcode\":-463}}"),
                InstagramApiException.class, "PROVIDER_ERROR", 400, 0, 0);
    }

    @Test
    void successfulSendReturnsProviderIdentifierWithoutAddingFailureDiagnostics() {
        server.expect(requestTo("https://graph.instagram.com/v26.0/17841401/messages"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"message_id\":\"PRIVATE_PROVIDER_ID\"}", MediaType.APPLICATION_JSON));
        var captured = captureLogs();
        try {
            assertThat(client.sendText("17841401", "PRIVATE_RECIPIENT", "PRIVATE_TEXT", "PRIVATE_TOKEN"))
                    .isEqualTo("PRIVATE_PROVIDER_ID");
            assertThat(captured.list).isEmpty();
            server.verify();
        } finally {
            releaseLogs(captured);
        }
    }

    @Test
    void imageSendUsesSingularMetaAttachmentAndRequiresItsProviderIdentifier() {
        String imageUrl = "https://res.cloudinary.com/synthetic/image/upload/catalog.png";
        server.expect(requestTo("https://graph.instagram.com/v26.0/17841401/messages"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer PRIVATE_TOKEN"))
                .andExpect(content().json("""
                        {"recipient":{"id":"PRIVATE_RECIPIENT"},"message":{"attachment":{"type":"image",
                        "payload":{"url":"https://res.cloudinary.com/synthetic/image/upload/catalog.png"}}}}
                        """, true))
                .andRespond(withSuccess("{\"message_id\":\"synthetic-image-mid\"}", MediaType.APPLICATION_JSON));
        assertThat(client.sendImage("17841401", "PRIVATE_RECIPIENT", imageUrl, "PRIVATE_TOKEN"))
                .isEqualTo("synthetic-image-mid");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"message_id\":null}", "{\"message_id\":\" \"}"})
    void imageWithoutMessageIdentifierIsNeverReportedAsAccepted(String body) {
        server.expect(requestTo("https://graph.instagram.com/v26.0/17841401/messages"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.sendImage("17841401", "PRIVATE_RECIPIENT",
                "https://res.cloudinary.com/synthetic/image/upload/catalog.png", "PRIVATE_TOKEN"))
                .isInstanceOfSatisfying(InstagramApiException.class,
                        failure -> assertThat(failure.category()).isEqualTo(InstagramApiException.FailureCategory.MISSING_MESSAGE_ID));
        server.verify();
    }

    @Test
    void imageRejectionDoesNotRetryOrExposeImageLocatorAndCredentials() {
        String imageUrl = "https://res.cloudinary.com/synthetic/image/upload/catalog.png?private=PRIVATE_LOCATOR";
        server.expect(requestTo("https://graph.instagram.com/v26.0/17841401/messages"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":100,\"message\":\"PRIVATE_LOCATOR PRIVATE_TOKEN PRIVATE_RECIPIENT\"}}"));
        var captured = captureLogs();
        try {
            assertThatThrownBy(() -> client.sendImage("17841401", "PRIVATE_RECIPIENT", imageUrl, "PRIVATE_TOKEN"))
                    .isExactlyInstanceOf(InstagramApiException.class).hasMessage("Instagram request failed.").hasNoCause();
            assertThat(captured.list).hasSize(1);
            assertThat(captured.list.getFirst().getFormattedMessage()).contains("result=FAILED", "meta_error_code=100")
                    .doesNotContain(imageUrl, "PRIVATE_LOCATOR", "PRIVATE_TOKEN", "PRIVATE_RECIPIENT");
            server.verify();
        } finally {
            releaseLogs(captured);
        }
    }

    @Test
    void existingExceptionConstructorsAndNumericBoundsKeepTheirCompatibility() {
        var old = new InstagramApiException(190, 463);
        assertThat(old.authorizationFailure()).isTrue();
        assertThat(old.connectionStatus()).isEqualTo("TOKEN_EXPIRED");
        assertThat(old.httpStatus()).isZero();
        assertThat(new InstagramApiClient.RateLimited(4, 0).code()).isEqualTo(4);
        for (int status : List.of(-1, 600, Integer.MAX_VALUE)) {
            assertThat(new InstagramApiException(0, 0, null, status).httpStatus()).isZero();
        }
        assertThat(new InstagramApiException(0, 0, null, 599).category())
                .isEqualTo(InstagramApiException.FailureCategory.CLIENT_ERROR);
        assertThat(new InstagramApiException(0, 0, null, 599).httpStatus()).isEqualTo(599);
    }

    private void assertSendFailure(ResponseCreator response, Class<? extends InstagramApiException> expectedType,
                                   String category, int status, int code, int subcode) {
        assertSendFailure(response, expectedType, category, status, code, subcode, "NONE");
    }

    private void assertSendFailure(ResponseCreator response, Class<? extends InstagramApiException> expectedType,
                                   String category, int status, int code, int subcode, String transportCause) {
        server.expect(requestTo("https://graph.instagram.com/v26.0/17841401/messages"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer PRIVATE_TOKEN"))
                .andRespond(response);
        var captured = captureLogs();
        try {
            assertThatThrownBy(() -> client.sendText("17841401", "PRIVATE_RECIPIENT", "PRIVATE_TEXT", "PRIVATE_TOKEN"))
                    .isExactlyInstanceOf(expectedType)
                    .hasMessage("Instagram request failed.")
                    .hasNoCause();
            assertThat(captured.list).hasSize(1);
            assertThat(captured.list.getFirst().getThrowableProxy()).isNull();
            assertThat(captured.list.getFirst().getFormattedMessage())
                    .isEqualTo("event=instagram_send_diagnostic provider=INSTAGRAM result=FAILED category=" + category
                            + " http_status=" + status + " meta_error_code=" + code + " meta_error_subcode=" + subcode
                            + " transport_cause=" + transportCause)
                    .doesNotContain("PRIVATE_BODY", "PRIVATE_TOKEN", "PRIVATE_TEXT", "PRIVATE_RECIPIENT", "https://private.example");
            // The mock expects exactly one request; an implicit retry is an unexpected request.
            server.verify();
        } finally {
            releaseLogs(captured);
        }
    }

    @Test
    void fetchCustomerProfileUnifiedReturnsNameUsernameAndAvatar() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).endsWith("/987654321");
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
            String query = URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8);
            assertThat(query).contains("fields=name,username,profile_pic");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-unified-token"))
                .andRespond(withSuccess("{\"name\":\"Fatima Zahra\",\"username\":\"fatima_z\",\"profile_pic\":\"https://lookaside.fbsbx.com/ig_avatar.jpg\"}", MediaType.APPLICATION_JSON));

        CustomerProfile profile = client.fetchCustomerProfile(InstagramConnectionMode.UNIFIED_LOGIN, "987654321", "test-unified-token");

        assertThat(profile.name()).isEqualTo("Fatima Zahra");
        assertThat(profile.username()).isEqualTo("fatima_z");
        assertThat(profile.profilePicUrl()).isEqualTo("https://lookaside.fbsbx.com/ig_avatar.jpg");
        assertThat(profile.isEmpty()).isFalse();
        server.verify();
    }

    @Test
    void fetchCustomerProfileInstagramLoginReturnsProfile() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.instagram.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/123456789");
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
            String query = URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8);
            assertThat(query).contains("fields=name,username,profile_pic");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-legacy-token"))
                .andRespond(withSuccess("{\"username\":\"yassine_store\",\"profile_pic\":\"https://scontent.cdninstagram.com/pic.jpg\"}", MediaType.APPLICATION_JSON));

        CustomerProfile profile = client.fetchCustomerProfile(InstagramConnectionMode.INSTAGRAM_LOGIN, "123456789", "test-legacy-token");

        assertThat(profile.name()).isNull();
        assertThat(profile.username()).isEqualTo("yassine_store");
        assertThat(profile.profilePicUrl()).isEqualTo("https://scontent.cdninstagram.com/pic.jpg");
        assertThat(profile.isEmpty()).isFalse();
        server.verify();
    }

    @Test
    void fetchCustomerProfileGracefullyHandlesProviderErrorWithoutThrowing() {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.facebook.com");
            assertThat(request.getURI().getPath()).endsWith("/987654321");
        }).andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest()
                .body("{\"error\":{\"message\":\"Unsupported get request on object\",\"code\":100}}"));

        CustomerProfile profile = client.fetchCustomerProfile(InstagramConnectionMode.UNIFIED_LOGIN, "987654321", "test-unified-token");

        assertThat(profile).isEqualTo(CustomerProfile.EMPTY);
        assertThat(profile.isEmpty()).isTrue();
        server.verify();
    }

    private static ListAppender<ILoggingEvent> captureLogs() {
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        ((Logger) LoggerFactory.getLogger(InstagramApiClient.class)).addAppender(captured);
        return captured;
    }

    private static void releaseLogs(ListAppender<ILoggingEvent> captured) {
        ((Logger) LoggerFactory.getLogger(InstagramApiClient.class)).detachAppender(captured);
        captured.stop();
    }

    private void exchangeResponse(String response) {
        server.expect(requestTo("https://api.instagram.com/oauth/access_token"))
                .andExpect(method(HttpMethod.POST)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("redirect_uri=")))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }

    private void expectLongToken(String response) {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.instagram.com");
            assertThat(request.getURI().getPath()).isEqualTo("/access_token");
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
        }).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }

    private void expectProbe(String edge, String token, String response) {
        server.expect(request -> {
            assertThat(request.getURI().getHost()).isEqualTo("graph.instagram.com");
            assertThat(request.getURI().getPath()).isEqualTo("/v26.0/17841401/" + edge);
            assertThat(request.getMethod()).isEqualTo(HttpMethod.GET);
            String query = URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8);
            assertThat(query).contains("fields=id", "limit=1").doesNotContain("access_token");
            if (edge.equals("conversations")) assertThat(query).contains("platform=instagram");
        }).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }
}
