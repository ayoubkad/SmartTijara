package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.util.UriComponentsBuilder;

/** Fixed official hosts only; never follow provider paging URLs that contain credentials. */
@Component
@Slf4j
public class InstagramApiClient {
    public static final List<String> SCOPES = List.of("instagram_business_basic", "instagram_business_manage_messages");
    static final Duration READ_TIMEOUT = Duration.ofSeconds(15);
    private final InstagramProperties properties;
    private final ObjectMapper mapper;
    private final RestClient client;

    @org.springframework.beans.factory.annotation.Autowired
    public InstagramApiClient(InstagramProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.client = RestClient.builder().requestFactory(requestFactory(READ_TIMEOUT)).build();
    }

    // The same bounded JDK transport is exercised against delayed synthetic providers in tests.
    static JdkClientHttpRequestFactory requestFactory(Duration readTimeout) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(readTimeout);
        return factory;
    }

    // Package-private injection for local HTTP contract tests; production endpoint hosts remain fixed.
    InstagramApiClient(InstagramProperties properties, ObjectMapper mapper, RestClient client) {
        this.properties = properties; this.mapper = mapper; this.client = client;
    }

    public String authorizationUrl(String state) {
        return UriComponentsBuilder.fromHttpUrl("https://www.instagram.com/oauth/authorize")
                .queryParam("client_id", properties.getClientId()).queryParam("redirect_uri", properties.getRedirectUri())
                .queryParam("response_type", "code").queryParam("scope", String.join(",", SCOPES))
                .queryParam("enable_fb_login", false).queryParam("force_reauth", true)
                .queryParam("state", state).build().encode().toUriString();
    }

    public Token exchangeCode(String code) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", properties.getClientId()); form.add("client_secret", properties.getClientSecret());
        form.add("grant_type", "authorization_code"); form.add("redirect_uri", properties.getRedirectUri());
        form.add("code", code);
        var shortToken = oauthStage("code_exchange", () -> {
            JsonNode result = one(request(() -> client.post().uri("https://api.instagram.com/oauth/access_token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(JsonNode.class)));
            return new ShortToken(requiredToken(result), permissions(result.path("permissions")));
        });
        var permissions = shortToken.permissions();
        log.info("event=instagram_oauth_permissions provider=INSTAGRAM metadata_type={} metadata_available={} declared_scopes={}",
                permissions.type(), permissions.available(), permissions.scopes());
        // Missing metadata is unknown, not a denial. Fresh capability reads are mandatory before persistence.
        if (permissions.available() && !permissions.scopes().containsAll(SCOPES))
            oauthStage("permission_check", () -> { throw new ConnectionFailure("missing_permission"); });
        URI uri = UriComponentsBuilder.fromHttpUrl("https://graph.instagram.com/access_token")
                .queryParam("grant_type", "ig_exchange_token").queryParam("client_secret", properties.getClientSecret())
                .queryParam("access_token", shortToken.value()).build().encode().toUri();
        return oauthStage("long_lived_exchange", () -> token(
                request(() -> client.get().uri(uri).retrieve().body(JsonNode.class)), permissions.scopes()));
    }

    /** Tests the newly exchanged credential, including when OAuth advertises both scopes. */
    public void verifyCapabilities(String accountId, String accessToken) {
        oauthStage("permission_check", () -> {
            oauthStage("basic_capability", () -> {
                requireCollection(get(accountId + "/media", accessToken, Map.of("fields", "id", "limit", 1)));
                return null;
            });
            oauthStage("messaging_capability", () -> {
                requireCollection(get(accountId + "/conversations", accessToken,
                        Map.of("platform", "instagram", "fields", "id", "limit", 1)));
                return null;
            });
            return null;
        });
        // Stories are optional in V1; a failed read never turns successful required capabilities into denial.
        try {
            oauthStage("stories_capability", () -> {
                requireCollection(get(accountId + "/stories", accessToken, Map.of("fields", "id", "limit", 1)));
                return null;
            });
        } catch (RuntimeException ignored) { /* The stage logger retains only a safe failure classification. */ }
    }

    public Token refresh(String accessToken, List<String> scopes) {
        URI uri = UriComponentsBuilder.fromHttpUrl("https://graph.instagram.com/refresh_access_token")
                .queryParam("grant_type", "ig_refresh_token").queryParam("access_token", accessToken).build().encode().toUri();
        return token(request(() -> client.get().uri(uri).retrieve().body(JsonNode.class)), scopes);
    }

    public Profile profile(String accessToken) {
        JsonNode node = one(get("me", accessToken, Map.of("fields", "id,user_id,username,account_type")));
        String type = node.path("account_type").asText("").toUpperCase(java.util.Locale.ROOT);
        if (!List.of("BUSINESS", "MEDIA_CREATOR", "CREATOR").contains(type)) throw new ConnectionFailure("ineligible_account");
        return new Profile(requiredId(node, "user_id"), required(node, "username"), type);
    }

    public void subscribe(String accountId, String accessToken) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("subscribed_fields", "messages");
        JsonNode result = request(() -> client.post().uri(graph(accountId + "/subscribed_apps", Map.of()))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form).retrieve().body(JsonNode.class));
        if (!result.path("success").asBoolean()) throw new InstagramApiException(0, 0);
    }

    public String sendText(String accountId, String recipientId, String text, String accessToken) {
        return sendMessage(accountId, recipientId, Map.of("text", text), accessToken);
    }

    public String sendImage(String accountId, String recipientId, String imageUrl, String accessToken) {
        return sendMessage(accountId, recipientId,
                Map.of("attachment", Map.of("type", "image", "payload", Map.of("url", imageUrl))), accessToken);
    }

    private String sendMessage(String accountId, String recipientId, Map<String, Object> message, String accessToken) {
        var responseStatus = new AtomicInteger();
        try {
            JsonNode result = request(() -> {
                var response = client.post().uri(graph(accountId + "/messages", Map.of()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("recipient", Map.of("id", recipientId), "message", message))
                        .retrieve().onStatus(status -> !status.isError(),
                                (request, httpResponse) -> responseStatus.set(httpResponse.getStatusCode().value()))
                        .toEntity(JsonNode.class);
                responseStatus.set(response.getStatusCode().value());
                return response.getBody();
            });
            String messageId = result.path("message_id").asText("");
            if (messageId.isBlank()) throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.MISSING_MESSAGE_ID, 0);
            return messageId;
        } catch (InstagramApiException e) {
            int status = e.httpStatus() == 0 ? responseStatus.get() : e.httpStatus();
            log.warn("event=instagram_send_diagnostic provider=INSTAGRAM result=FAILED category={} http_status={} meta_error_code={} meta_error_subcode={} transport_cause={}",
                    e.category(), status >= 0 && status <= 599 ? status : 0, Math.max(0, e.code()), Math.max(0, e.subcode()), e.transportCause());
            throw e;
        }
    }

    public JsonNode media(String accountId, String token, boolean stories, String after) {
        String fields = "id,media_type,media_url,thumbnail_url,permalink,timestamp";
        // v26.0 feed reads support the optional product type; retain caption only when the provider returns it.
        if (!stories) fields += ",caption,media_product_type,children{id,media_type,media_url,thumbnail_url,permalink,timestamp}";
        var params = new java.util.HashMap<String, Object>();
        params.put("fields", fields); params.put("limit", 50);
        if (after != null) params.put("after", after);
        return get(accountId + (stories ? "/stories" : "/media"), token, params);
    }

    private JsonNode get(String path, String token, Map<String, ?> params) {
        return request(() -> client.get().uri(graph(path, params)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve().body(JsonNode.class));
    }

    private URI graph(String path, Map<String, ?> params) {
        var builder = UriComponentsBuilder.fromHttpUrl("https://graph.instagram.com/" + properties.getApiVersion() + "/" + path);
        params.forEach(builder::queryParam);
        return builder.build().encode().toUri();
    }

    private JsonNode request(java.util.function.Supplier<JsonNode> action) {
        try {
            JsonNode node = action.get();
            if (node == null) throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.EMPTY_RESPONSE, 0);
            if (node.has("error")) throw providerError(node.path("error"));
            return node;
        } catch (RestClientResponseException e) {
            int code = 0, subcode = 0;
            try {
                JsonNode node = mapper.readTree(e.getResponseBodyAsByteArray());
                JsonNode error = node.has("error") ? node.path("error") : node;
                code = error.path("code").asInt(); subcode = error.path("error_subcode").asInt();
            } catch (Exception ignored) { /* Never preserve a provider body or request URL. */ }
            if (e.getStatusCode().value() == 429) throw new RateLimited(code, subcode, e.getStatusCode().value());
            throw new InstagramApiException(code, subcode,
                    InstagramApiException.FailureCategory.PROVIDER_ERROR, e.getStatusCode().value());
        } catch (InstagramApiException | ConnectionFailure e) { throw e; }
        catch (ResourceAccessException e) { throw new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.TRANSPORT_ERROR, 0, transportCause(e)); }
        catch (RuntimeException e) { throw new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.CLIENT_ERROR, 0); }
    }

    /** Fixed types only, bounded traversal; never preserve a cause, URL, class name or exception message. */
    static InstagramApiException.TransportCause transportCause(Throwable error) {
        boolean io = false;
        for (int depth = 0; error != null && depth < 8; depth++, error = error.getCause()) {
            if (error instanceof java.net.http.HttpConnectTimeoutException) return InstagramApiException.TransportCause.CONNECT_TIMEOUT;
            if (error instanceof java.net.http.HttpTimeoutException) return InstagramApiException.TransportCause.REQUEST_TIMEOUT;
            if (error instanceof java.net.SocketTimeoutException) return InstagramApiException.TransportCause.SOCKET_TIMEOUT;
            if (error instanceof java.net.ConnectException) return InstagramApiException.TransportCause.CONNECTION;
            if (error instanceof java.net.UnknownHostException) return InstagramApiException.TransportCause.DNS;
            if (error instanceof javax.net.ssl.SSLException) return InstagramApiException.TransportCause.TLS;
            if (error instanceof java.io.InterruptedIOException || error instanceof InterruptedException)
                return InstagramApiException.TransportCause.INTERRUPTED;
            if (error instanceof java.io.IOException) io = true;
        }
        return io ? InstagramApiException.TransportCause.IO : InstagramApiException.TransportCause.OTHER;
    }

    private static InstagramApiException providerError(JsonNode error) {
        return new InstagramApiException(error.path("code").asInt(), error.path("error_subcode").asInt(),
                InstagramApiException.FailureCategory.PROVIDER_ERROR, 0);
    }

    static <T> T oauthStage(String stage, java.util.function.Supplier<T> action) {
        try {
            T result = action.get();
            log.info("event=instagram_oauth_stage provider=INSTAGRAM stage={} status=PASS", stage);
            return result;
        } catch (InstagramApiException e) {
            log.warn("event=instagram_oauth_stage provider=INSTAGRAM stage={} status=FAIL meta_error_code={} meta_error_subcode={}",
                    stage, e.code(), e.subcode());
            throw e;
        } catch (ConnectionFailure e) {
            log.warn("event=instagram_oauth_stage provider=INSTAGRAM stage={} status=FAIL outcome={}", stage, e.outcome());
            throw e;
        } catch (RuntimeException e) {
            log.warn("event=instagram_oauth_stage provider=INSTAGRAM stage={} status=FAIL", stage);
            throw e;
        }
    }

    private static PermissionMetadata permissions(JsonNode node) {
        if (node.isTextual()) return new PermissionMetadata("STRING", true,
                Arrays.stream(node.asText().split("[,\\s]+")).filter(SCOPES::contains).distinct().toList());
        if (node.isArray()) {
            var values = new java.util.ArrayList<String>();
            for (var value : node) {
                if (!value.isTextual()) return new PermissionMetadata("UNRECOGNIZED_ARRAY", false, List.of());
                if (SCOPES.contains(value.asText()) && !values.contains(value.asText())) values.add(value.asText());
            }
            return new PermissionMetadata("ARRAY", true, List.copyOf(values));
        }
        return new PermissionMetadata(node.isMissingNode() ? "MISSING" : node.isNull() ? "NULL" : "UNRECOGNIZED", false, List.of());
    }

    private static void requireCollection(JsonNode node) {
        if (!node.path("data").isArray()) throw new InstagramApiException(0, 0);
    }

    static JsonNode one(JsonNode node) { return node.path("data").isArray() ? node.path("data").path(0) : node; }
    static String required(JsonNode node, String key) {
        String value = node.path(key).asText("");
        if (value.isBlank()) throw new InstagramApiException(0, 0);
        return value;
    }
    static String requiredId(JsonNode node, String key) {
        String value = required(node, key);
        if (!value.matches("[0-9]{1,80}")) throw new InstagramApiException(0, 0);
        return value;
    }
    private static Token token(JsonNode node, List<String> scopes) {
        node = one(node);
        long seconds = node.path("expires_in").asLong();
        if (seconds <= 0 || seconds > Duration.ofDays(61).toSeconds()) throw new InstagramApiException(0, 0);
        return new Token(requiredToken(node), seconds, scopes);
    }
    private static String requiredToken(JsonNode node) {
        if (!node.path("access_token").isTextual()) throw new InstagramApiException(0, 0);
        return required(node, "access_token");
    }
    public record Profile(String accountId, String username, String accountType) {}
    public record Token(String value, long expiresIn, List<String> scopes) {
        @Override public String toString() { return "InstagramToken[redacted]"; }
    }
    private record PermissionMetadata(String type, boolean available, List<String> scopes) {}
    private record ShortToken(String value, PermissionMetadata permissions) {
        @Override public String toString() { return "InstagramShortToken[redacted]"; }
    }
    public static class RateLimited extends InstagramApiException {
        public RateLimited() { this(0, 0); }
        public RateLimited(int code, int subcode) { this(code, subcode, 0); }
        private RateLimited(int code, int subcode, int httpStatus) {
            super(code, subcode, InstagramApiException.FailureCategory.PROVIDER_ERROR, httpStatus);
        }
    }
    public static class ConnectionFailure extends RuntimeException {
        private final String outcome;
        public ConnectionFailure(String outcome) { super("Instagram connection failed."); this.outcome = outcome; }
        public String outcome() { return outcome; }
    }
}
