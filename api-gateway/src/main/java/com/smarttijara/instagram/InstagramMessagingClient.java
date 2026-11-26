package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.StringUtils;

@Slf4j(topic = "com.smarttijara.instagram.InstagramApiClient")
final class InstagramMessagingClient {
    private static final List<String> ELIGIBLE_ACCOUNT_TYPES = List.of("BUSINESS", "MEDIA_CREATOR", "CREATOR");

    private final InstagramProperties properties;
    private final InstagramGraphTransport transport;

    InstagramMessagingClient(InstagramProperties properties, InstagramGraphTransport transport) {
        this.properties = properties;
        this.transport = transport;
    }

    record AccountAccess(InstagramConnectionMode mode, String accountId, String accessToken) {
        @Override public String toString() { return "AccountAccess[mode=" + mode + ", accountId=" + accountId + "]"; }
    }

    record InstagramMessageCommand(
            InstagramConnectionMode mode,
            String accountId,
            String recipientId,
            Map<String, Object> message,
            String accessToken
    ) {
        @Override public String toString() { return "InstagramMessageCommand[mode=" + mode + "]"; }
    }

    record InstagramBusinessMetadata(
            InstagramConnectionMode mode,
            String accountId,
            String token,
            boolean stories,
            String after
    ) {
        @Override public String toString() { return "InstagramBusinessMetadata[mode=" + mode + "]"; }
    }

    private record CapabilityProbe(String stage, String path, String accessToken, Map<String, ?> params) {
        @Override public String toString() { return "CapabilityProbe[stage=" + stage + "]"; }
    }

    private record SendDiagnostics(InstagramApiException error, int fallbackStatus) {}

    List<InstagramApiClient.Profile> assignedAccounts(InstagramTokenClient.AccessToken accessToken) {
        var profiles = new LinkedHashMap<String, InstagramApiClient.Profile>();
        var request = new InstagramGraphTransport.GraphRequest(
                "me/assigned_instagram_accounts", accessToken.value(), Map.of("fields", "id,username", "limit", 100));
        for (var account : transport.unifiedCollection(request)) {
            var profile = new InstagramApiClient.Profile(
                    InstagramGraphTransport.requiredId(account, "id"),
                    InstagramGraphTransport.required(account, "username"),
                    "PROFESSIONAL");
            var previous = profiles.putIfAbsent(profile.accountId(), profile);
            if (previous != null && !previous.equals(profile)) {
                throw new InstagramApiClient.ConnectionFailure("account_resolution_incomplete");
            }
        }
        return List.copyOf(profiles.values());
    }

    InstagramApiClient.Profile unifiedProfile(AccountAccess access) {
        InstagramGraphTransport.requirePathId(access.accountId());
        JsonNode profile = transport.unifiedGet(new InstagramGraphTransport.GraphRequest(
                access.accountId(), access.accessToken(), Map.of("fields", "id,username")));
        String returnedId = InstagramGraphTransport.requiredId(profile, "id");
        if (!access.accountId().equals(returnedId)) {
            throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        }
        return new InstagramApiClient.Profile(returnedId, InstagramGraphTransport.required(profile, "username"), "PROFESSIONAL");
    }

    CustomerProfile fetchCustomerProfile(AccountAccess access) {
        if (!StringUtils.hasText(access.accountId()) || !StringUtils.hasText(access.accessToken())) {
            return CustomerProfile.EMPTY;
        }
        try {
            InstagramGraphTransport.requirePathId(access.accountId());
            var spec = new InstagramGraphTransport.EndpointSpec(
                    access.accountId(), Map.of("fields", "name,username,profile_pic"));
            URI uri = access.mode() == InstagramConnectionMode.UNIFIED_LOGIN
                    ? transport.unifiedGraph(spec)
                    : transport.graph(spec);
            return parseCustomerProfile(transport.getUriWithBearer(
                    new InstagramGraphTransport.BearerUri(uri, access.accessToken())));
        } catch (Exception e) {
            log.debug("event=instagram_customer_profile_fetch_failed mode={} igsid={} reason={}",
                    access.mode(), access.accountId(), e.getMessage());
            return CustomerProfile.EMPTY;
        }
    }

    private static CustomerProfile parseCustomerProfile(JsonNode result) {
        if (result == null || result.isMissingNode()) return CustomerProfile.EMPTY;
        return new CustomerProfile(trimmedTextOrNull(result, "name"),
                trimmedTextOrNull(result, "username"),
                trimmedTextOrNull(result, "profile_pic"));
    }

    private static String trimmedTextOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual()) return null;
        String trimmed = value.asText().trim();
        return StringUtils.hasText(trimmed) ? trimmed : null;
    }

    void verifyUnifiedCapabilities(AccountAccess access) {
        InstagramGraphTransport.requirePathId(access.accountId());
        InstagramApiClient.oauthStage("unified_basic_capability", () -> {
            InstagramGraphTransport.requireCollection(transport.unifiedGet(new InstagramGraphTransport.GraphRequest(
                    access.accountId() + "/media", access.accessToken(), Map.of("fields", "id", "limit", 1))));
            return null;
        });
        InstagramApiClient.oauthStage("unified_messaging_capability", () -> {
            InstagramGraphTransport.requireCollection(transport.unifiedGet(new InstagramGraphTransport.GraphRequest(
                    access.accountId() + "/conversations", access.accessToken(),
                    Map.of("platform", "instagram", "fields", "id", "limit", 1))));
            return null;
        });
    }

    void subscribeUnified(AccountAccess access) {
        InstagramGraphTransport.requirePathId(access.accountId());
        InstagramApiClient.oauthStage("unified_webhook_subscription", () -> {
            URI uri = transport.unifiedGraph(new InstagramGraphTransport.EndpointSpec(
                    access.accountId() + "/subscribed_apps", Map.of()));
            JsonNode result = transport.postFormWithBearer(
                    new InstagramGraphTransport.BearerUri(uri, access.accessToken()), subscriptionForm());
            if (!result.path("success").isBoolean() || !result.path("success").asBoolean()) {
                throw new InstagramApiClient.ConnectionFailure("subscription_failed");
            }
            verifyUnifiedWebhookSubscription(access);
            return null;
        });
    }

    private void verifyUnifiedWebhookSubscription(AccountAccess access) {
        List<JsonNode> subscriptions = readSubscriptionsBestEffort(access);
        if (subscriptions == null || subscriptions.isEmpty()) {
            log.info("event=instagram_webhook_subscription_unverified provider=INSTAGRAM stage=unified_webhook_subscription reason=empty_or_unsupported_get");
            return;
        }
        JsonNode matchedApp = findMatchingSubscription(subscriptions);
        if (matchedApp == null) {
            log.warn("event=instagram_webhook_subscription_unverified provider=INSTAGRAM stage=unified_webhook_subscription reason=app_not_in_subscriptions returned_count={}",
                    subscriptions.size());
            return;
        }
        assertMessagesFieldSubscribed(matchedApp.path("subscribed_fields"));
    }

    private List<JsonNode> readSubscriptionsBestEffort(AccountAccess access) {
        try {
            return transport.unifiedCollection(new InstagramGraphTransport.GraphRequest(
                    access.accountId() + "/subscribed_apps", access.accessToken(),
                    Map.of("fields", "id,subscribed_fields")));
        } catch (Exception e) {
            log.info("event=instagram_webhook_subscription_unverified provider=INSTAGRAM stage=unified_webhook_subscription reason=get_failed error={}",
                    e.getClass().getSimpleName());
            return null;
        }
    }

    private JsonNode findMatchingSubscription(List<JsonNode> subscriptions) {
        for (var subscription : subscriptions) {
            if (matchesConfiguredSubscription(subscription)) {
                return subscription;
            }
        }
        return null;
    }

    private boolean matchesConfiguredSubscription(JsonNode subscription) {
        String subId = subscription.path("id").asText("");
        String metaAppId = properties.getMetaAppId();
        String clientId = properties.getClientId();
        if (StringUtils.hasText(metaAppId) && metaAppId.equals(subId)) return true;
        return StringUtils.hasText(clientId) && clientId.equals(subId);
    }

    private static void assertMessagesFieldSubscribed(JsonNode fields) {
        if (!fields.isArray()) return;
        for (var field : fields) {
            if (field.isTextual() && "messages".equals(field.asText())) return;
        }
        log.warn("event=instagram_webhook_subscription_mismatch provider=INSTAGRAM stage=unified_webhook_subscription reason=missing_messages_field");
        throw new InstagramApiClient.ConnectionFailure("subscription_failed");
    }

    Set<String> unifiedParticipants(AccountAccess access) {
        InstagramGraphTransport.requirePathId(access.accountId());
        return participantIds(transport.unifiedCollection(new InstagramGraphTransport.GraphRequest(
                access.accountId() + "/conversations", access.accessToken(),
                Map.of("platform", "instagram", "fields", "participants{id}", "limit", 100))));
    }

    Set<String> legacyParticipants(AccountAccess access) {
        InstagramGraphTransport.requirePathId(access.accountId());
        return participantIds(transport.collection(new InstagramGraphTransport.CollectionQuery(
                InstagramConnectionMode.INSTAGRAM_LOGIN,
                access.accountId() + "/conversations", access.accessToken(),
                Map.of("platform", "instagram", "fields", "participants{id}", "limit", 100))));
    }

    private static Set<String> participantIds(List<JsonNode> conversations) {
        var ids = new LinkedHashSet<String>();
        for (var conversation : conversations) {
            JsonNode participants = conversation.path("participants");
            if (!participants.path("data").isArray()) {
                throw new InstagramApiClient.ConnectionFailure("identity_not_verified");
            }
            JsonNode next = participants.path("paging").path("next");
            if (next.isTextual() && !next.asText().isBlank()) {
                throw new InstagramApiClient.ConnectionFailure("identity_not_verified");
            }
            for (var participant : participants.path("data")) {
                ids.add(InstagramGraphTransport.requiredId(participant, "id"));
            }
        }
        return Set.copyOf(ids);
    }

    void verifyCapabilities(AccountAccess access) {
        InstagramApiClient.oauthStage("permission_check", () -> {
            probeCapability(new CapabilityProbe("basic_capability", access.accountId() + "/media",
                    access.accessToken(), Map.of("fields", "id", "limit", 1)));
            probeCapability(new CapabilityProbe("messaging_capability", access.accountId() + "/conversations",
                    access.accessToken(), Map.of("platform", "instagram", "fields", "id", "limit", 1)));
            return null;
        });
        // Stories are optional in V1; a failed read never turns successful required capabilities into denial.
        try {
            probeCapability(new CapabilityProbe("stories_capability", access.accountId() + "/stories",
                    access.accessToken(), Map.of("fields", "id", "limit", 1)));
        } catch (RuntimeException ignored) {
            /* The stage logger retains only a safe failure classification. */
        }
    }

    private void probeCapability(CapabilityProbe probe) {
        InstagramApiClient.oauthStage(probe.stage(), () -> {
            InstagramGraphTransport.requireCollection(transport.get(
                    new InstagramGraphTransport.GraphRequest(probe.path(), probe.accessToken(), probe.params())));
            return null;
        });
    }

    InstagramApiClient.Profile profile(InstagramTokenClient.AccessToken accessToken) {
        JsonNode node = InstagramGraphTransport.one(transport.get(new InstagramGraphTransport.GraphRequest(
                "me", accessToken.value(), Map.of("fields", "id,user_id,username,account_type"))));
        String type = node.path("account_type").asText("").toUpperCase(Locale.ROOT);
        if (!ELIGIBLE_ACCOUNT_TYPES.contains(type)) {
            throw new InstagramApiClient.ConnectionFailure("ineligible_account");
        }
        return new InstagramApiClient.Profile(
                InstagramGraphTransport.requiredId(node, "user_id"),
                InstagramGraphTransport.required(node, "username"),
                type);
    }

    void subscribe(AccountAccess access) {
        URI uri = transport.graph(new InstagramGraphTransport.EndpointSpec(
                access.accountId() + "/subscribed_apps", Map.of()));
        JsonNode result = transport.postFormWithBearer(
                new InstagramGraphTransport.BearerUri(uri, access.accessToken()), subscriptionForm());
        if (!result.path("success").asBoolean()) {
            throw new InstagramApiException(0, 0);
        }
    }

    String sendMessage(InstagramMessageCommand command) {
        if (command.mode() == InstagramConnectionMode.UNIFIED_LOGIN) {
            InstagramGraphTransport.requirePathId(command.accountId());
            InstagramGraphTransport.requirePathId(command.recipientId());
        }
        var responseStatus = new AtomicInteger();
        try {
            var spec = new InstagramGraphTransport.EndpointSpec(command.accountId() + "/messages", Map.of());
            URI uri = command.mode() == InstagramConnectionMode.UNIFIED_LOGIN
                    ? transport.unifiedGraph(spec)
                    : transport.graph(spec);
            var payload = Map.<String, Object>of(
                    "recipient", Map.of("id", command.recipientId()),
                    "message", command.message());
            JsonNode result = transport.postMessageJson(
                    new InstagramGraphTransport.BearerUri(uri, command.accessToken()), payload, responseStatus);
            String messageId = result.path("message_id").asText("");
            if (messageId.isBlank()) {
                throw new InstagramApiException(0, 0,
                        InstagramApiException.FailureCategory.MISSING_MESSAGE_ID, 0);
            }
            return messageId;
        } catch (InstagramApiException e) {
            logSendFailureDiagnostic(new SendDiagnostics(e, responseStatus.get()));
            throw e;
        }
    }

    private static void logSendFailureDiagnostic(SendDiagnostics diag) {
        InstagramApiException e = diag.error();
        int status = e.httpStatus() == 0 ? diag.fallbackStatus() : e.httpStatus();
        int boundedStatus = status >= 0 && status <= 599 ? status : 0;
        log.warn("event=instagram_send_diagnostic provider=INSTAGRAM result=FAILED category={} http_status={} meta_error_code={} meta_error_subcode={} transport_cause={}",
                e.category(), boundedStatus, Math.max(0, e.code()), Math.max(0, e.subcode()), e.transportCause());
    }

    JsonNode media(InstagramBusinessMetadata request) {
        String fields = "id,media_type,media_url,thumbnail_url,permalink,timestamp";
        // v26.0 feed reads support the optional product type; retain caption only when the provider returns it.
        if (!request.stories()) {
            fields += ",caption,media_product_type,children{id,media_type,media_url,thumbnail_url,permalink,timestamp}";
        }
        var params = new HashMap<String, Object>();
        params.put("fields", fields);
        params.put("limit", 50);
        if (request.after() != null) params.put("after", request.after());
        String edgePath = request.accountId() + (request.stories() ? "/stories" : "/media");
        var graphRequest = new InstagramGraphTransport.GraphRequest(edgePath, request.token(), params);
        if (request.mode() == InstagramConnectionMode.UNIFIED_LOGIN) {
            InstagramGraphTransport.requirePathId(request.accountId());
            return transport.unifiedGet(graphRequest);
        }
        return transport.get(graphRequest);
    }

    private static LinkedMultiValueMap<String, String> subscriptionForm() {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("subscribed_fields", "messages");
        return form;
    }
}
