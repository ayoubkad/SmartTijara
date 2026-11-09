package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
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
    public static final List<String> UNIFIED_SCOPES = List.of("instagram_basic", "instagram_manage_messages");
    public static final List<String> UNIFIED_BASIC_SCOPES = List.of("instagram_basic", "instagram_business_basic");
    public static final List<String> UNIFIED_MESSAGING_SCOPES = List.of("instagram_manage_messages", "instagram_business_manage_messages");
    public static final List<String> ALL_UNIFIED_SCOPES = List.of(
            "instagram_basic", "instagram_business_basic",
            "instagram_manage_messages", "instagram_business_manage_messages");
    private static final int MAX_UNIFIED_PAGES = 20;
    private static final int MAX_UNIFIED_ITEMS = 2_000;
    static final Duration READ_TIMEOUT = Duration.ofSeconds(15);
    private final InstagramProperties properties;
    private final ObjectMapper mapper;
    private final RestClient client;

    @org.springframework.beans.factory.annotation.Autowired
    public InstagramApiClient(InstagramProperties properties, ObjectMapper mapper) {
        this(properties, mapper, configureBuilder(RestClient.builder(), mapper)
                .requestFactory(requestFactory(READ_TIMEOUT)).build());
    }

    public static RestClient.Builder configureBuilder(RestClient.Builder builder, ObjectMapper mapper) {
        var jackson = new MappingJackson2HttpMessageConverter(mapper);
        jackson.setSupportedMediaTypes(List.of(
                MediaType.APPLICATION_JSON,
                new MediaType("application", "*+json"),
                new MediaType("text", "javascript"),
                new MediaType("application", "javascript"),
                MediaType.TEXT_PLAIN
        ));
        return builder
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE + ", text/javascript, application/javascript, text/plain, */*")
                .messageConverters(converters -> {
                    converters.removeIf(c -> c instanceof MappingJackson2HttpMessageConverter);
                    converters.add(jackson);
                });
    }

    private JsonNode readJson(RestClient.ResponseSpec spec) {
        return parseJson(spec.body(byte[].class));
    }

    private JsonNode parseJson(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        try {
            return mapper.readTree(bytes);
        } catch (Exception e) {
            throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                    InstagramApiException.TransportCause.NONE, "malformed_json");
        }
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

    public String unifiedAuthorizationUrl(String state) {
        if (!properties.isUnifiedEnabled()) throw new ConnectionFailure("unified_unavailable");
        return fixedUri("https://www.facebook.com/dialog/oauth", Map.of(
                "client_id", properties.getMetaAppId(), "config_id", properties.getUnifiedConfigId(),
                "redirect_uri", properties.getRedirectUri(), "response_type", "code",
                "display", "popup", "prompt", "login", "state", state)).toString();
    }

    /** A BISU token is not exchanged for an Instagram 60-day token. Inspect it before it can be stored. */
    public UnifiedToken exchangeUnifiedCode(String code) {
        return oauthStage("unified_code_exchange", () -> {
            URI uri = unifiedGraph("oauth/access_token", Map.of("client_id", properties.getMetaAppId(),
                    "client_secret", properties.getMetaAppSecret(), "code", code,
                    "redirect_uri", properties.getRedirectUri()));
            JsonNode result = request(() -> readJson(client.get().uri(uri).retrieve()));
            return unifiedTokenMetadata(requiredToken(result));
        });
    }

    /** Provider-reported lifetime and explicit configuration govern eligibility; no guessed expiry. */
    public UnifiedToken unifiedTokenMetadata(String accessToken) {
        return oauthStage("unified_token_validation", () -> {
            JsonNode result = request(() -> readJson(client.get().uri(unifiedGraph("debug_token", Map.of("input_token", accessToken)))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getMetaAppId() + "|" + properties.getMetaAppSecret())
                    .retrieve())).path("data");
            if (!result.path("is_valid").isBoolean() || !result.path("is_valid").asBoolean()
                    || !properties.getMetaAppId().equals(result.path("app_id").asText("")))
                throw new ConnectionFailure("invalid_token");
            var scopes = new ArrayList<String>();
            if (result.path("scopes").isArray()) {
                for (var scope : result.path("scopes"))
                    if (scope.isTextual() && ALL_UNIFIED_SCOPES.contains(scope.asText()) && !scopes.contains(scope.asText()))
                        scopes.add(scope.asText());
            }
            if (result.path("granular_scopes").isArray()) {
                for (var item : result.path("granular_scopes")) {
                    JsonNode s = item.path("scope");
                    if (s.isTextual() && ALL_UNIFIED_SCOPES.contains(s.asText()) && !scopes.contains(s.asText())) {
                        scopes.add(s.asText());
                    }
                }
            }
            boolean hasBasic = scopes.stream().anyMatch(UNIFIED_BASIC_SCOPES::contains);
            boolean hasMessaging = scopes.stream().anyMatch(UNIFIED_MESSAGING_SCOPES::contains);
            if (!hasBasic || !hasMessaging) throw new ConnectionFailure("missing_permission");
            JsonNode expires = result.path("expires_at");
            if (!expires.isIntegralNumber() || !expires.canConvertToLong() || expires.asLong() < 0)
                throw new ConnectionFailure("token_expiry_unknown");
            long expiresAt = expires.asLong();
            if (expiresAt == 0 && !properties.isUnifiedNonExpiringTokens())
                throw new ConnectionFailure("token_expiry_unknown");
            JsonNode dataExpires = result.path("data_access_expires_at");
            if (!dataExpires.isMissingNode() && !dataExpires.isNull()) {
                if (!dataExpires.isIntegralNumber() || !dataExpires.canConvertToLong() || dataExpires.asLong() < 0)
                    throw new ConnectionFailure("token_expiry_unknown");
                if (dataExpires.asLong() > 0 && (expiresAt == 0 || dataExpires.asLong() < expiresAt))
                    expiresAt = dataExpires.asLong();
            }
            Instant effectiveExpiry = null;
            if (expiresAt > 0) {
                try { effectiveExpiry = Instant.ofEpochSecond(expiresAt); }
                catch (java.time.DateTimeException e) { throw new ConnectionFailure("token_expiry_unknown"); }
                if (!effectiveExpiry.isAfter(Instant.now())) throw new ConnectionFailure("token_expired");
            }
            JsonNode business = null;
            try {
                business = unifiedGet("me", accessToken, Map.of("fields", "client_business_id"));
            } catch (Exception e) {
                try {
                    business = unifiedGet("me", accessToken, Map.of("fields", "id"));
                } catch (Exception ignored) {
                    /* fallback to debug_token identifiers */
                }
            }
            String businessId = extractBusinessId(business, result);
            return new UnifiedToken(accessToken, effectiveExpiry, effectiveExpiry == null,
                    List.copyOf(scopes), businessId);
        });
    }

    public List<Profile> assignedAccounts(String accessToken) {
        var profiles = new LinkedHashMap<String, Profile>();
        for (var account : unifiedCollection("me/assigned_instagram_accounts", accessToken,
                Map.of("fields", "id,username", "limit", 100))) {
            var profile = new Profile(requiredId(account, "id"), required(account, "username"), "PROFESSIONAL");
            var previous = profiles.putIfAbsent(profile.accountId(), profile);
            if (previous != null && !previous.equals(profile)) throw new ConnectionFailure("account_resolution_incomplete");
        }
        return List.copyOf(profiles.values());
    }

    public Profile unifiedProfile(String accountId, String accessToken) {
        requirePathId(accountId);
        JsonNode profile = unifiedGet(accountId, accessToken, Map.of("fields", "id,username"));
        String returnedId = requiredId(profile, "id");
        if (!accountId.equals(returnedId)) throw new ConnectionFailure("account_mismatch");
        return new Profile(returnedId, required(profile, "username"), "PROFESSIONAL");
    }

    public CustomerProfile fetchCustomerProfile(InstagramConnectionMode mode, String igsid, String accessToken) {
        if (!org.springframework.util.StringUtils.hasText(igsid) || !org.springframework.util.StringUtils.hasText(accessToken)) {
            return CustomerProfile.EMPTY;
        }
        try {
            requirePathId(igsid);
            URI uri = mode == InstagramConnectionMode.UNIFIED_LOGIN
                    ? unifiedGraph(igsid, Map.of("fields", "name,username,profile_pic"))
                    : graph(igsid, Map.of("fields", "name,username,profile_pic"));
            JsonNode result = request(() -> readJson(client.get().uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()));
            if (result == null || result.isMissingNode()) {
                return CustomerProfile.EMPTY;
            }
            String name = result.path("name").isTextual() ? result.path("name").asText().trim() : null;
            String username = result.path("username").isTextual() ? result.path("username").asText().trim() : null;
            String profilePic = result.path("profile_pic").isTextual() ? result.path("profile_pic").asText().trim() : null;
            return new CustomerProfile(
                    org.springframework.util.StringUtils.hasText(name) ? name : null,
                    org.springframework.util.StringUtils.hasText(username) ? username : null,
                    org.springframework.util.StringUtils.hasText(profilePic) ? profilePic : null
            );
        } catch (Exception e) {
            log.debug("event=instagram_customer_profile_fetch_failed mode={} igsid={} reason={}", mode, igsid, e.getMessage());
            return CustomerProfile.EMPTY;
        }
    }

    public void verifyUnifiedCapabilities(String accountId, String accessToken) {
        requirePathId(accountId);
        oauthStage("unified_basic_capability", () -> {
            requireCollection(unifiedGet(accountId + "/media", accessToken, Map.of("fields", "id", "limit", 1)));
            return null;
        });
        oauthStage("unified_messaging_capability", () -> {
            requireCollection(unifiedGet(accountId + "/conversations", accessToken,
                    Map.of("platform", "instagram", "fields", "id", "limit", 1)));
            return null;
        });
    }

    public void subscribeUnified(String accountId, String accessToken) {
        requirePathId(accountId);
        oauthStage("unified_webhook_subscription", () -> {
            var form = new LinkedMultiValueMap<String, String>();
            form.add("subscribed_fields", "messages");
            JsonNode result = request(() -> readJson(client.post().uri(unifiedGraph(accountId + "/subscribed_apps", Map.of()))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve()));
            if (!result.path("success").isBoolean() || !result.path("success").asBoolean())
                throw new ConnectionFailure("subscription_failed");

            List<JsonNode> subscriptions = null;
            try {
                subscriptions = unifiedCollection(accountId + "/subscribed_apps", accessToken,
                        Map.of("fields", "id,subscribed_fields"));
            } catch (Exception e) {
                log.info("event=instagram_webhook_subscription_unverified provider=INSTAGRAM stage=unified_webhook_subscription reason=get_failed error={}",
                        e.getClass().getSimpleName());
            }

            if (subscriptions == null || subscriptions.isEmpty()) {
                log.info("event=instagram_webhook_subscription_unverified provider=INSTAGRAM stage=unified_webhook_subscription reason=empty_or_unsupported_get");
                return null;
            }

            String metaAppId = properties.getMetaAppId();
            String clientId = properties.getClientId();
            JsonNode matchedApp = null;
            for (var subscription : subscriptions) {
                String subId = subscription.path("id").asText("");
                if ((metaAppId != null && !metaAppId.isBlank() && metaAppId.equals(subId))
                        || (clientId != null && !clientId.isBlank() && clientId.equals(subId))) {
                    matchedApp = subscription;
                    break;
                }
            }

            if (matchedApp == null) {
                log.warn("event=instagram_webhook_subscription_unverified provider=INSTAGRAM stage=unified_webhook_subscription reason=app_not_in_subscriptions returned_count={}",
                        subscriptions.size());
                return null;
            }

            JsonNode fields = matchedApp.path("subscribed_fields");
            if (fields.isArray()) {
                boolean hasMessages = false;
                for (var field : fields) {
                    if (field.isTextual() && "messages".equals(field.asText())) {
                        hasMessages = true;
                        break;
                    }
                }
                if (!hasMessages) {
                    log.warn("event=instagram_webhook_subscription_mismatch provider=INSTAGRAM stage=unified_webhook_subscription reason=missing_messages_field");
                    throw new ConnectionFailure("subscription_failed");
                }
            }
            return null;
        });
    }

    /** Only exact provider IDs may prove existing customer identities; names are never compared. */
    public Set<String> unifiedParticipants(String accountId, String accessToken) {
        requirePathId(accountId);
        return participantIds(unifiedCollection(accountId + "/conversations", accessToken,
                Map.of("platform", "instagram", "fields", "participants{id}", "limit", 100)));
    }

    /** Rollback requires the same exact-ID proof under the retained Instagram Login credential. */
    public Set<String> legacyParticipants(String accountId, String accessToken) {
        requirePathId(accountId);
        return participantIds(collection(InstagramConnectionMode.INSTAGRAM_LOGIN, accountId + "/conversations", accessToken,
                Map.of("platform", "instagram", "fields", "participants{id}", "limit", 100)));
    }

    private static Set<String> participantIds(List<JsonNode> conversations) {
        var ids = new LinkedHashSet<String>();
        for (var conversation : conversations) {
            JsonNode participants = conversation.path("participants");
            if (!participants.path("data").isArray())
                throw new ConnectionFailure("identity_not_verified");
            JsonNode next = participants.path("paging").path("next");
            if (next.isTextual() && !next.asText().isBlank())
                throw new ConnectionFailure("identity_not_verified");
            for (var participant : participants.path("data")) ids.add(requiredId(participant, "id"));
        }
        return Set.copyOf(ids);
    }

    private List<JsonNode> unifiedCollection(String path, String accessToken, Map<String, ?> params) {
        return collection(InstagramConnectionMode.UNIFIED_LOGIN, path, accessToken, params);
    }

    private List<JsonNode> collection(InstagramConnectionMode mode, String path, String accessToken, Map<String, ?> params) {
        var items = new ArrayList<JsonNode>();
        var cursors = new HashSet<String>();
        String after = null;
        for (int page = 0; page < MAX_UNIFIED_PAGES; page++) {
            var pageParams = new HashMap<String, Object>(params);
            if (after != null) pageParams.put("after", after);
            JsonNode node = mode == InstagramConnectionMode.UNIFIED_LOGIN ? unifiedGet(path, accessToken, pageParams)
                    : request(() -> readJson(client.get().uri(fixedUri("https://graph.instagram.com/" + properties.getApiVersion() + "/" + path, pageParams))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).retrieve()));
            requireCollection(node);
            for (var item : node.path("data")) {
                if (items.size() >= MAX_UNIFIED_ITEMS) throw new ConnectionFailure("account_resolution_incomplete");
                items.add(item);
            }
            after = nextCursor(node);
            if (after == null) return List.copyOf(items);
            if (!cursors.add(after)) throw new ConnectionFailure("account_resolution_incomplete");
        }
        throw new ConnectionFailure("account_resolution_incomplete");
    }

    private static String nextCursor(JsonNode node) {
        JsonNode next = node.path("paging").path("next");
        if (next.isMissingNode() || next.isNull() || (next.isTextual() && next.asText().isBlank())) return null;
        JsonNode cursor = node.path("paging").path("cursors").path("after");
        if (!next.isTextual() || !cursor.isTextual() || cursor.asText().isBlank() || cursor.asText().length() > 4096)
            throw new ConnectionFailure("account_resolution_incomplete");
        return cursor.asText();
    }

    public Token exchangeCode(String code) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", properties.getClientId()); form.add("client_secret", properties.getClientSecret());
        form.add("grant_type", "authorization_code"); form.add("redirect_uri", properties.getRedirectUri());
        form.add("code", code);
        var shortToken = oauthStage("code_exchange", () -> {
            JsonNode result = one(request(() -> readJson(client.post().uri("https://api.instagram.com/oauth/access_token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve())));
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
                request(() -> readJson(client.get().uri(uri).retrieve())), permissions.scopes()));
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
        return token(request(() -> readJson(client.get().uri(uri).retrieve())), scopes);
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
        JsonNode result = request(() -> readJson(client.post().uri(graph(accountId + "/subscribed_apps", Map.of()))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form).retrieve()));
        if (!result.path("success").asBoolean()) throw new InstagramApiException(0, 0);
    }

    public String sendText(String accountId, String recipientId, String text, String accessToken) {
        return sendMessage(accountId, recipientId, Map.of("text", text), accessToken);
    }

    public String sendText(InstagramConnectionMode mode, String accountId, String recipientId, String text, String accessToken) {
        return sendMessage(mode, accountId, recipientId, Map.of("text", text), accessToken);
    }

    public String sendImage(String accountId, String recipientId, String imageUrl, String accessToken) {
        return sendMessage(accountId, recipientId,
                Map.of("attachment", Map.of("type", "image", "payload", Map.of("url", imageUrl))), accessToken);
    }

    public String sendImage(InstagramConnectionMode mode, String accountId, String recipientId, String imageUrl, String accessToken) {
        return sendMessage(mode, accountId, recipientId,
                Map.of("attachment", Map.of("type", "image", "payload", Map.of("url", imageUrl))), accessToken);
    }

    private String sendMessage(String accountId, String recipientId, Map<String, Object> message, String accessToken) {
        return sendMessage(InstagramConnectionMode.INSTAGRAM_LOGIN, accountId, recipientId, message, accessToken);
    }

    private String sendMessage(InstagramConnectionMode mode, String accountId, String recipientId,
                               Map<String, Object> message, String accessToken) {
        if (mode == InstagramConnectionMode.UNIFIED_LOGIN) {
            requirePathId(accountId);
            requirePathId(recipientId);
        }
        var responseStatus = new AtomicInteger();
        try {
            JsonNode result = request(() -> {
                var response = client.post().uri(mode == InstagramConnectionMode.UNIFIED_LOGIN
                                ? unifiedGraph(accountId + "/messages", Map.of()) : graph(accountId + "/messages", Map.of()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken).contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("recipient", Map.of("id", recipientId), "message", message))
                        .retrieve().onStatus(status -> !status.isError(),
                                (request, httpResponse) -> responseStatus.set(httpResponse.getStatusCode().value()))
                        .toEntity(byte[].class);
                responseStatus.set(response.getStatusCode().value());
                return parseJson(response.getBody());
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
        return media(InstagramConnectionMode.INSTAGRAM_LOGIN, accountId, token, stories, after);
    }

    public JsonNode media(InstagramConnectionMode mode, String accountId, String token, boolean stories, String after) {
        String fields = "id,media_type,media_url,thumbnail_url,permalink,timestamp";
        // v26.0 feed reads support the optional product type; retain caption only when the provider returns it.
        if (!stories) fields += ",caption,media_product_type,children{id,media_type,media_url,thumbnail_url,permalink,timestamp}";
        var params = new java.util.HashMap<String, Object>();
        params.put("fields", fields); params.put("limit", 50);
        if (after != null) params.put("after", after);
        if (mode == InstagramConnectionMode.UNIFIED_LOGIN) {
            requirePathId(accountId);
            return unifiedGet(accountId + (stories ? "/stories" : "/media"), token, params);
        }
        return get(accountId + (stories ? "/stories" : "/media"), token, params);
    }

    private JsonNode get(String path, String token, Map<String, ?> params) {
        return request(() -> readJson(client.get().uri(graph(path, params)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve()));
    }

    private URI graph(String path, Map<String, ?> params) {
        var builder = UriComponentsBuilder.fromHttpUrl("https://graph.instagram.com/" + properties.getApiVersion() + "/" + path);
        params.forEach(builder::queryParam);
        return builder.build().encode().toUri();
    }

    private JsonNode unifiedGet(String path, String token, Map<String, ?> params) {
        return request(() -> readJson(client.get().uri(unifiedGraph(path, params)).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve()));
    }

    private URI unifiedGraph(String path, Map<String, ?> params) {
        return fixedUri("https://graph.facebook.com/" + properties.getUnifiedApiVersion() + "/" + path, params);
    }

    /** URI variables escape reserved cursor/code characters such as '+' without changing their value. */
    private static URI fixedUri(String base, Map<String, ?> params) {
        var builder = UriComponentsBuilder.fromHttpUrl(base);
        var values = new HashMap<String, Object>();
        params.forEach((key, value) -> {
            String variable = "parameter" + values.size();
            builder.queryParam(key, "{" + variable + "}");
            values.put(variable, value);
        });
        return builder.encode().buildAndExpand(values).toUri();
    }

    private static void requirePathId(String accountId) {
        if (accountId == null || !accountId.matches("[0-9]{1,80}")) throw new ConnectionFailure("account_mismatch");
    }

    private JsonNode request(java.util.function.Supplier<JsonNode> action) {
        try {
            JsonNode node = action.get();
            if (node == null) throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.EMPTY_RESPONSE, 0,
                    InstagramApiException.TransportCause.NONE, "empty_response");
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
            String reason = code != 0 ? "api_error" : "http_" + e.getStatusCode().value();
            throw new InstagramApiException(code, subcode,
                    InstagramApiException.FailureCategory.PROVIDER_ERROR, e.getStatusCode().value(),
                    InstagramApiException.TransportCause.NONE, reason);
        } catch (InstagramApiException | ConnectionFailure e) { throw e; }
        catch (ResourceAccessException e) {
            var cause = transportCause(e);
            throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.TRANSPORT_ERROR, 0, cause, "transport_" + cause.name().toLowerCase());
        }
        catch (RuntimeException e) {
            throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                    InstagramApiException.TransportCause.NONE, e.getClass().getSimpleName());
        }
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
                InstagramApiException.FailureCategory.PROVIDER_ERROR, 0, InstagramApiException.TransportCause.NONE, "api_error");
    }

    static <T> T oauthStage(String stage, java.util.function.Supplier<T> action) {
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
        if (value.isBlank()) throw new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                InstagramApiException.TransportCause.NONE, "missing_" + key);
        return value;
    }
    static String requiredId(JsonNode node, String key) {
        String value = required(node, key);
        if (!value.matches("[0-9]{1,80}")) throw new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                InstagramApiException.TransportCause.NONE, "invalid_" + key);
        return value;
    }

    static String extractBusinessId(JsonNode business, JsonNode debugData) {
        if (business != null) {
            String clientBusinessId = business.path("client_business_id").asText("").trim();
            if (isValidId(clientBusinessId)) return clientBusinessId;
        }
        if (debugData != null) {
            String profileId = debugData.path("profile_id").asText("").trim();
            if (isValidId(profileId)) return profileId;

            if (debugData.path("granular_scopes").isArray()) {
                for (var gs : debugData.path("granular_scopes")) {
                    if (gs.path("target_ids").isArray()) {
                        for (var tid : gs.path("target_ids")) {
                            String targetId = tid.asText("").trim();
                            if (isValidId(targetId)) return targetId;
                        }
                    }
                }
            }
            String bizId = debugData.path("business_id").asText("").trim();
            if (isValidId(bizId)) return bizId;
        }
        if (business != null) {
            String meId = business.path("id").asText("").trim();
            if (isValidId(meId)) return meId;
        }
        if (debugData != null) {
            String userId = debugData.path("user_id").asText("").trim();
            if (isValidId(userId)) return userId;
        }
        throw new ConnectionFailure("account_resolution_incomplete");
    }

    private static boolean isValidId(String id) {
        return id != null && id.matches("[0-9]{1,80}");
    }

    private static Token token(JsonNode node, List<String> scopes) {
        node = one(node);
        long seconds = node.path("expires_in").asLong();
        if (seconds <= 0 || seconds > Duration.ofDays(61).toSeconds()) throw new InstagramApiException(0, 0);
        return new Token(requiredToken(node), seconds, scopes);
    }
    private static String requiredToken(JsonNode node) {
        if (!node.path("access_token").isTextual()) throw new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                InstagramApiException.TransportCause.NONE, "missing_access_token");
        return required(node, "access_token");
    }
    public record Profile(String accountId, String username, String accountType) {}
    public record Token(String value, long expiresIn, List<String> scopes) {
        @Override public String toString() { return "InstagramToken[redacted]"; }
    }
    public record UnifiedToken(String value, Instant expiresAt, boolean nonExpiring, List<String> scopes, String businessId) {
        @Override public String toString() { return "InstagramUnifiedToken[redacted]"; }
    }
    private record PermissionMetadata(String type, boolean available, List<String> scopes) {}
    private record ShortToken(String value, PermissionMetadata permissions) {
        @Override public String toString() { return "InstagramShortToken[redacted]"; }
    }
    public static class RateLimited extends InstagramApiException {
        public RateLimited() { this(0, 0); }
        public RateLimited(int code, int subcode) { this(code, subcode, 0); }
        private RateLimited(int code, int subcode, int httpStatus) {
            super(code, subcode, InstagramApiException.FailureCategory.PROVIDER_ERROR, httpStatus, TransportCause.NONE, "rate_limited");
        }
    }
    public static class ConnectionFailure extends RuntimeException {
        private final String outcome;
        public ConnectionFailure(String outcome) { super("Instagram connection failed."); this.outcome = outcome; }
        public String outcome() { return outcome; }
    }
}
