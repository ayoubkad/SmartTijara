package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Fixed official hosts only; never follow provider paging URLs that contain credentials. */
@Component
@Slf4j
public class InstagramApiClient {
    public static final List<String> SCOPES = List.of("instagram_business_basic", "instagram_business_manage_messages");
    public static final List<String> UNIFIED_SCOPES = List.of("instagram_basic", "instagram_manage_messages");
    public static final List<String> UNIFIED_BASIC_SCOPES = List.of("instagram_basic", "instagram_business_basic");
    public static final List<String> UNIFIED_MESSAGING_SCOPES = List.of("instagram_manage_messages", "instagram_business_manage_messages");
    public static final List<String> ALL_UNIFIED_SCOPES = List.of(
            "instagram_basic", "instagram_business_basic",
            "instagram_manage_messages", "instagram_business_manage_messages");
    static final Duration READ_TIMEOUT = Duration.ofSeconds(15);

    private final InstagramTokenClient tokenClient;
    private final InstagramMessagingClient messagingClient;

    @Autowired
    public InstagramApiClient(InstagramProperties properties, ObjectMapper mapper) {
        this(properties, mapper, configureBuilder(RestClient.builder(), mapper)
                .requestFactory(requestFactory(READ_TIMEOUT)).build());
    }

    // Package-private injection for local HTTP contract tests; production endpoint hosts remain fixed.
    InstagramApiClient(InstagramProperties properties, ObjectMapper mapper, RestClient client) {
        var transport = new InstagramGraphTransport(properties, mapper, client);
        this.tokenClient = new InstagramTokenClient(properties, transport);
        this.messagingClient = new InstagramMessagingClient(properties, transport);
    }

    public static RestClient.Builder configureBuilder(RestClient.Builder builder, ObjectMapper mapper) {
        return InstagramGraphTransport.configureBuilder(builder, mapper);
    }

    // The same bounded JDK transport is exercised against delayed synthetic providers in tests.
    static JdkClientHttpRequestFactory requestFactory(Duration readTimeout) {
        return InstagramGraphTransport.requestFactory(readTimeout);
    }

    public String authorizationUrl(String state) {
        return tokenClient.authorizationUrl(new InstagramTokenClient.OAuthState(state));
    }

    public String unifiedAuthorizationUrl(String state) {
        return tokenClient.unifiedAuthorizationUrl(new InstagramTokenClient.OAuthState(state));
    }

    /** A BISU token is not exchanged for an Instagram 60-day token. Inspect it before it can be stored. */
    public UnifiedToken exchangeUnifiedCode(String code) {
        return tokenClient.exchangeUnifiedCode(new InstagramTokenClient.AuthorizationCode(code));
    }

    /** Provider-reported lifetime and explicit configuration govern eligibility; no guessed expiry. */
    public UnifiedToken unifiedTokenMetadata(String accessToken) {
        return tokenClient.unifiedTokenMetadata(new InstagramTokenClient.AccessToken(accessToken));
    }

    public List<Profile> assignedAccounts(String accessToken) {
        return messagingClient.assignedAccounts(new InstagramTokenClient.AccessToken(accessToken));
    }

    public Profile unifiedProfile(String accountId, String accessToken) {
        return messagingClient.unifiedProfile(new InstagramMessagingClient.AccountAccess(
                InstagramConnectionMode.UNIFIED_LOGIN, accountId, accessToken));
    }

    public CustomerProfile fetchCustomerProfile(InstagramConnectionMode mode, String igsid, String accessToken) {
        return messagingClient.fetchCustomerProfile(
                new InstagramMessagingClient.AccountAccess(mode, igsid, accessToken));
    }

    public void verifyUnifiedCapabilities(String accountId, String accessToken) {
        messagingClient.verifyUnifiedCapabilities(new InstagramMessagingClient.AccountAccess(
                InstagramConnectionMode.UNIFIED_LOGIN, accountId, accessToken));
    }

    public void subscribeUnified(String accountId, String accessToken) {
        messagingClient.subscribeUnified(new InstagramMessagingClient.AccountAccess(
                InstagramConnectionMode.UNIFIED_LOGIN, accountId, accessToken));
    }

    /** Only exact provider IDs may prove existing customer identities; names are never compared. */
    public Set<String> unifiedParticipants(String accountId, String accessToken) {
        return messagingClient.unifiedParticipants(new InstagramMessagingClient.AccountAccess(
                InstagramConnectionMode.UNIFIED_LOGIN, accountId, accessToken));
    }

    /** Rollback requires the same exact-ID proof under the retained Instagram Login credential. */
    public Set<String> legacyParticipants(String accountId, String accessToken) {
        return messagingClient.legacyParticipants(new InstagramMessagingClient.AccountAccess(
                InstagramConnectionMode.INSTAGRAM_LOGIN, accountId, accessToken));
    }

    public Token exchangeCode(String code) {
        return tokenClient.exchangeCode(new InstagramTokenClient.AuthorizationCode(code));
    }

    /** Tests the newly exchanged credential, including when OAuth advertises both scopes. */
    public void verifyCapabilities(String accountId, String accessToken) {
        messagingClient.verifyCapabilities(new InstagramMessagingClient.AccountAccess(
                InstagramConnectionMode.INSTAGRAM_LOGIN, accountId, accessToken));
    }

    public Token refresh(String accessToken, List<String> scopes) {
        return tokenClient.refresh(new InstagramTokenClient.AccessToken(accessToken), scopes);
    }

    public Profile profile(String accessToken) {
        return messagingClient.profile(new InstagramTokenClient.AccessToken(accessToken));
    }

    public void subscribe(String accountId, String accessToken) {
        messagingClient.subscribe(new InstagramMessagingClient.AccountAccess(
                InstagramConnectionMode.INSTAGRAM_LOGIN, accountId, accessToken));
    }

    public String sendText(String accountId, String recipientId, String text, String accessToken) {
        return sendText(InstagramConnectionMode.INSTAGRAM_LOGIN, accountId, recipientId, text, accessToken);
    }

    public String sendText(InstagramConnectionMode mode, String accountId, String recipientId, String text, String accessToken) {
        return messagingClient.sendMessage(new InstagramMessagingClient.InstagramMessageCommand(
                mode, accountId, recipientId, Map.of("text", text), accessToken));
    }

    public String sendImage(String accountId, String recipientId, String imageUrl, String accessToken) {
        return sendImage(InstagramConnectionMode.INSTAGRAM_LOGIN, accountId, recipientId, imageUrl, accessToken);
    }

    public String sendImage(InstagramConnectionMode mode, String accountId, String recipientId, String imageUrl, String accessToken) {
        return messagingClient.sendMessage(new InstagramMessagingClient.InstagramMessageCommand(
                mode, accountId, recipientId,
                Map.of("attachment", Map.of("type", "image", "payload", Map.of("url", imageUrl))), accessToken));
    }

    public String sendVideo(OutboundVideoRequest request) {
        return messagingClient.sendMessage(new InstagramMessagingClient.InstagramMessageCommand(
                request.mode(), request.accountId(), request.recipientId(),
                Map.of("attachment", Map.of("type", "video", "payload", Map.of("url", request.videoUrl()))),
                request.accessToken()));
    }

    public JsonNode media(String accountId, String token, boolean stories, String after) {
        return media(InstagramConnectionMode.INSTAGRAM_LOGIN, accountId, token, stories, after);
    }

    public JsonNode media(InstagramConnectionMode mode, String accountId, String token, boolean stories, String after) {
        return messagingClient.media(new InstagramMessagingClient.InstagramBusinessMetadata(
                mode, accountId, token, stories, after));
    }

    /** Fixed types only, bounded traversal; never preserve a cause, URL, class name or exception message. */
    static InstagramApiException.TransportCause transportCause(Throwable error) {
        return InstagramGraphTransport.transportCause(error);
    }

    static <T> T oauthStage(String stage, Supplier<T> action) {
        try {
            T result = action.get();
            log.info("event=instagram_oauth_stage provider=INSTAGRAM stage={} status=PASS", stage);
            return result;
        } catch (InstagramApiException e) {
            log.warn("event=instagram_oauth_stage provider=INSTAGRAM stage={} status=FAIL outcome={} meta_error_code={} meta_error_subcode={} category={} http_status={} transport_cause={}",
                    stage, e.reason(), e.code(), e.subcode(), e.category(), e.httpStatus(), e.transportCause());
            throw e;
        } catch (ConnectionFailure e) {
            log.warn("event=instagram_oauth_stage provider=INSTAGRAM stage={} status=FAIL outcome={} meta_error_code=0 meta_error_subcode=0 category=CLIENT_ERROR http_status=0 transport_cause=NONE",
                    stage, e.outcome());
            throw e;
        } catch (RuntimeException e) {
            log.warn("event=instagram_oauth_stage provider=INSTAGRAM stage={} status=FAIL outcome=unexpected_error meta_error_code=0 meta_error_subcode=0 category=CLIENT_ERROR http_status=0 transport_cause=NONE exception={}",
                    stage, e.getClass().getSimpleName());
            throw e;
        }
    }

    static JsonNode one(JsonNode node) {
        return InstagramGraphTransport.one(node);
    }

    static String required(JsonNode node, String key) {
        return InstagramGraphTransport.required(node, key);
    }

    static String requiredId(JsonNode node, String key) {
        return InstagramGraphTransport.requiredId(node, key);
    }

    static String extractBusinessId(JsonNode business, JsonNode debugData) {
        return InstagramTokenClient.extractBusinessId(business, debugData);
    }

    public record OutboundVideoRequest(
            InstagramConnectionMode mode,
            String accountId,
            String recipientId,
            String videoUrl,
            String accessToken) {}

    public record Profile(String accountId, String username, String accountType) {}

    public record Token(String value, long expiresIn, List<String> scopes) {
        @Override public String toString() { return "InstagramToken[redacted]"; }
    }

    public record UnifiedToken(String value, Instant expiresAt, boolean nonExpiring, List<String> scopes, String businessId) {
        @Override public String toString() { return "InstagramUnifiedToken[redacted]"; }
    }

    public static class RateLimited extends InstagramApiException {
        public RateLimited() { this(0, 0); }
        public RateLimited(int code, int subcode) { this(code, subcode, 0); }
        RateLimited(int code, int subcode, int httpStatus) {
            super(code, subcode, InstagramApiException.FailureCategory.PROVIDER_ERROR, httpStatus, TransportCause.NONE, "rate_limited");
        }
    }

    public static class ConnectionFailure extends RuntimeException {
        private final String outcome;
        public ConnectionFailure(String outcome) { super("Instagram connection failed."); this.outcome = outcome; }
        public String outcome() { return outcome; }
    }
}
