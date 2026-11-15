package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;

@Slf4j(topic = "com.smarttijara.instagram.InstagramApiClient")
final class InstagramTokenClient {
    private static final URI INSTAGRAM_TOKEN_URI = URI.create("https://api.instagram.com/oauth/access_token");

    private final InstagramProperties properties;
    private final InstagramGraphTransport transport;

    InstagramTokenClient(InstagramProperties properties, InstagramGraphTransport transport) {
        this.properties = properties;
        this.transport = transport;
    }

    record OAuthState(String value) {}

    record AuthorizationCode(String value) {
        @Override public String toString() { return "AuthorizationCode[redacted]"; }
    }

    record AccessToken(String value) {
        @Override public String toString() { return "AccessToken[redacted]"; }
    }

    private record ExpirySeconds(long epochSeconds) {}

    String authorizationUrl(OAuthState state) {
        return UriComponentsBuilder.fromHttpUrl("https://www.instagram.com/oauth/authorize")
                .queryParam("client_id", properties.getClientId())
                .queryParam("redirect_uri", properties.getRedirectUri())
                .queryParam("response_type", "code")
                .queryParam("scope", String.join(",", InstagramApiClient.SCOPES))
                .queryParam("enable_fb_login", false)
                .queryParam("force_reauth", true)
                .queryParam("state", state.value())
                .build().encode().toUriString();
    }

    String unifiedAuthorizationUrl(OAuthState state) {
        if (!properties.isUnifiedEnabled()) {
            throw new InstagramApiClient.ConnectionFailure("unified_unavailable");
        }
        return InstagramGraphTransport.fixedUri(new InstagramGraphTransport.EndpointSpec(
                "https://www.facebook.com/dialog/oauth",
                Map.of(
                        "client_id", properties.getMetaAppId(),
                        "config_id", properties.getUnifiedConfigId(),
                        "redirect_uri", properties.getRedirectUri(),
                        "response_type", "code",
                        "display", "popup",
                        "prompt", "login",
                        "state", state.value()
                ))).toString();
    }

    InstagramApiClient.UnifiedToken exchangeUnifiedCode(AuthorizationCode code) {
        return InstagramApiClient.oauthStage("unified_code_exchange", () -> {
            URI uri = transport.unifiedGraph(new InstagramGraphTransport.EndpointSpec(
                    "oauth/access_token",
                    Map.of(
                            "client_id", properties.getMetaAppId(),
                            "client_secret", properties.getMetaAppSecret(),
                            "code", code.value(),
                            "redirect_uri", properties.getRedirectUri()
                    )));
            return unifiedTokenMetadata(new AccessToken(requiredToken(transport.getUri(uri))));
        });
    }

    InstagramApiClient.UnifiedToken unifiedTokenMetadata(AccessToken accessToken) {
        return InstagramApiClient.oauthStage("unified_token_validation", () -> {
            JsonNode result = fetchUnifiedDebugData(accessToken);
            verifyDebugAppTokenValid(result);
            List<String> scopes = extractUnifiedScopes(result);
            Instant effectiveExpiry = resolveEffectiveExpiry(result);
            JsonNode business = fetchBusinessIdentityNode(accessToken);
            String businessId = extractBusinessId(business, result);
            return new InstagramApiClient.UnifiedToken(
                    accessToken.value(), effectiveExpiry, effectiveExpiry == null, List.copyOf(scopes), businessId);
        });
    }

    InstagramApiClient.Token exchangeCode(AuthorizationCode code) {
        var shortToken = exchangeShortCode(code);
        var permissions = shortToken.permissions();
        log.info("event=instagram_oauth_permissions provider=INSTAGRAM metadata_type={} metadata_available={} declared_scopes={}",
                permissions.type(), permissions.available(), permissions.scopes());
        // Missing metadata is unknown, not a denial. Fresh capability reads are mandatory before persistence.
        if (permissions.available() && !permissions.scopes().containsAll(InstagramApiClient.SCOPES)) {
            InstagramApiClient.oauthStage("permission_check", () -> {
                throw new InstagramApiClient.ConnectionFailure("missing_permission");
            });
        }
        URI uri = UriComponentsBuilder.fromHttpUrl("https://graph.instagram.com/access_token")
                .queryParam("grant_type", "ig_exchange_token")
                .queryParam("client_secret", properties.getClientSecret())
                .queryParam("access_token", shortToken.value())
                .build().encode().toUri();
        return InstagramApiClient.oauthStage("long_lived_exchange",
                () -> token(transport.getUri(uri), permissions.scopes()));
    }

    InstagramApiClient.Token refresh(AccessToken accessToken, List<String> scopes) {
        URI uri = UriComponentsBuilder.fromHttpUrl("https://graph.instagram.com/refresh_access_token")
                .queryParam("grant_type", "ig_refresh_token")
                .queryParam("access_token", accessToken.value())
                .build().encode().toUri();
        return token(transport.getUri(uri), scopes);
    }

    private ShortToken exchangeShortCode(AuthorizationCode code) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", properties.getClientId());
        form.add("client_secret", properties.getClientSecret());
        form.add("grant_type", "authorization_code");
        form.add("redirect_uri", properties.getRedirectUri());
        form.add("code", code.value());
        return InstagramApiClient.oauthStage("code_exchange", () -> {
            JsonNode result = InstagramGraphTransport.one(transport.postForm(INSTAGRAM_TOKEN_URI, form));
            return new ShortToken(requiredToken(result), permissions(result.path("permissions")));
        });
    }

    private JsonNode fetchUnifiedDebugData(AccessToken accessToken) {
        URI uri = transport.unifiedGraph(new InstagramGraphTransport.EndpointSpec(
                "debug_token", Map.of("input_token", accessToken.value())));
        String appBearer = properties.getMetaAppId() + "|" + properties.getMetaAppSecret();
        return transport.getUriWithBearer(new InstagramGraphTransport.BearerUri(uri, appBearer)).path("data");
    }

    private void verifyDebugAppTokenValid(JsonNode result) {
        JsonNode isValid = result.path("is_valid");
        if (!isValid.isBoolean() || !isValid.asBoolean()) {
            throw new InstagramApiClient.ConnectionFailure("invalid_token");
        }
        if (!properties.getMetaAppId().equals(result.path("app_id").asText(""))) {
            throw new InstagramApiClient.ConnectionFailure("invalid_token");
        }
    }

    private static List<String> extractUnifiedScopes(JsonNode result) {
        var scopes = new ArrayList<String>();
        collectScopeNodes(result.path("scopes"), scopes);
        collectGranularScopeNodes(result.path("granular_scopes"), scopes);
        boolean hasBasic = scopes.stream().anyMatch(InstagramApiClient.UNIFIED_BASIC_SCOPES::contains);
        boolean hasMessaging = scopes.stream().anyMatch(InstagramApiClient.UNIFIED_MESSAGING_SCOPES::contains);
        if (!hasBasic || !hasMessaging) {
            throw new InstagramApiClient.ConnectionFailure("missing_permission");
        }
        return scopes;
    }

    private static void collectScopeNodes(JsonNode arrayNode, List<String> scopes) {
        if (!arrayNode.isArray()) return;
        for (var item : arrayNode) {
            appendValidUnifiedScope(item, scopes);
        }
    }

    private static void collectGranularScopeNodes(JsonNode arrayNode, List<String> scopes) {
        if (!arrayNode.isArray()) return;
        for (var item : arrayNode) {
            appendValidUnifiedScope(item.path("scope"), scopes);
        }
    }

    private static void appendValidUnifiedScope(JsonNode candidate, List<String> scopes) {
        if (!candidate.isTextual()) return;
        String scope = candidate.asText();
        if (InstagramApiClient.ALL_UNIFIED_SCOPES.contains(scope) && !scopes.contains(scope)) {
            scopes.add(scope);
        }
    }

    private Instant resolveEffectiveExpiry(JsonNode result) {
        long expiresAt = parseRequiredExpiry(result.path("expires_at"));
        if (expiresAt == 0 && !properties.isUnifiedNonExpiringTokens()) {
            throw new InstagramApiClient.ConnectionFailure("token_expiry_unknown");
        }
        var clamped = clampWithDataAccessExpiry(result.path("data_access_expires_at"), new ExpirySeconds(expiresAt));
        if (clamped.epochSeconds() <= 0) return null;
        return verifyFutureExpiry(clamped);
    }

    private static long parseRequiredExpiry(JsonNode expires) {
        if (!isValidNonNegativeLong(expires)) {
            throw new InstagramApiClient.ConnectionFailure("token_expiry_unknown");
        }
        return expires.asLong();
    }

    private static ExpirySeconds clampWithDataAccessExpiry(JsonNode dataExpires, ExpirySeconds current) {
        if (dataExpires.isMissingNode() || dataExpires.isNull()) return current;
        if (!isValidNonNegativeLong(dataExpires)) {
            throw new InstagramApiClient.ConnectionFailure("token_expiry_unknown");
        }
        long dataExpiresAt = dataExpires.asLong();
        if (dataExpiresAt <= 0) return current;
        long effective = (current.epochSeconds() == 0 || dataExpiresAt < current.epochSeconds())
                ? dataExpiresAt : current.epochSeconds();
        return new ExpirySeconds(effective);
    }

    private static boolean isValidNonNegativeLong(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() && node.asLong() >= 0;
    }

    private static Instant verifyFutureExpiry(ExpirySeconds expiry) {
        Instant effectiveExpiry;
        try {
            effectiveExpiry = Instant.ofEpochSecond(expiry.epochSeconds());
        } catch (DateTimeException e) {
            throw new InstagramApiClient.ConnectionFailure("token_expiry_unknown");
        }
        if (!effectiveExpiry.isAfter(Instant.now())) {
            throw new InstagramApiClient.ConnectionFailure("token_expired");
        }
        return effectiveExpiry;
    }

    private JsonNode fetchBusinessIdentityNode(AccessToken accessToken) {
        try {
            return transport.unifiedGet(new InstagramGraphTransport.GraphRequest(
                    "me", accessToken.value(), Map.of("fields", "client_business_id")));
        } catch (Exception e) {
            try {
                return transport.unifiedGet(new InstagramGraphTransport.GraphRequest(
                        "me", accessToken.value(), Map.of("fields", "id")));
            } catch (Exception ignored) {
                /* fallback to debug_token identifiers */
                return null;
            }
        }
    }

    static String extractBusinessId(JsonNode business, JsonNode debugData) {
        String[] candidates = {
                firstValidPath(business, "client_business_id"),
                firstValidPath(debugData, "profile_id"),
                firstGranularTargetId(debugData),
                firstValidPath(debugData, "business_id"),
                firstValidPath(business, "id"),
                firstValidPath(debugData, "user_id")
        };
        for (String candidate : candidates) {
            if (candidate != null) return candidate;
        }
        throw new InstagramApiClient.ConnectionFailure("account_resolution_incomplete");
    }

    private static String firstValidPath(JsonNode node, String field) {
        if (node == null) return null;
        String value = node.path(field).asText("").trim();
        return InstagramGraphTransport.isValidId(value) ? value : null;
    }

    private static String firstGranularTargetId(JsonNode debugData) {
        if (debugData == null || !debugData.path("granular_scopes").isArray()) return null;
        for (var gs : debugData.path("granular_scopes")) {
            String found = firstTargetIdInScope(gs);
            if (found != null) return found;
        }
        return null;
    }

    private static String firstTargetIdInScope(JsonNode granularScope) {
        if (!granularScope.path("target_ids").isArray()) return null;
        for (var tid : granularScope.path("target_ids")) {
            String targetId = tid.asText("").trim();
            if (InstagramGraphTransport.isValidId(targetId)) return targetId;
        }
        return null;
    }

    private static PermissionMetadata permissions(JsonNode node) {
        if (node.isTextual()) {
            return new PermissionMetadata("STRING", true, Arrays.stream(node.asText().split("[,\\s]+"))
                    .filter(InstagramApiClient.SCOPES::contains).distinct().toList());
        }
        if (node.isArray()) return parseArrayPermissions(node);
        String type = node.isMissingNode() ? "MISSING" : node.isNull() ? "NULL" : "UNRECOGNIZED";
        return new PermissionMetadata(type, false, List.of());
    }

    private static PermissionMetadata parseArrayPermissions(JsonNode node) {
        var values = new ArrayList<String>();
        for (var value : node) {
            if (!value.isTextual()) return new PermissionMetadata("UNRECOGNIZED_ARRAY", false, List.of());
            String scope = value.asText();
            if (InstagramApiClient.SCOPES.contains(scope) && !values.contains(scope)) {
                values.add(scope);
            }
        }
        return new PermissionMetadata("ARRAY", true, List.copyOf(values));
    }

    private static InstagramApiClient.Token token(JsonNode node, List<String> scopes) {
        node = InstagramGraphTransport.one(node);
        long seconds = node.path("expires_in").asLong();
        if (seconds <= 0 || seconds > Duration.ofDays(61).toSeconds()) {
            throw new InstagramApiException(0, 0);
        }
        return new InstagramApiClient.Token(requiredToken(node), seconds, scopes);
    }

    private static String requiredToken(JsonNode node) {
        if (!node.path("access_token").isTextual()) {
            throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                    InstagramApiException.TransportCause.NONE, "missing_access_token");
        }
        return InstagramGraphTransport.required(node, "access_token");
    }

    private record PermissionMetadata(String type, boolean available, List<String> scopes) {}

    private record ShortToken(String value, PermissionMetadata permissions) {
        @Override public String toString() { return "InstagramShortToken[redacted]"; }
    }
}
