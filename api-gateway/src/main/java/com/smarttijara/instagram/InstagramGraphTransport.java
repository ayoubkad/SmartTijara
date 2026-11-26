package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.net.ssl.SSLException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

final class InstagramGraphTransport {
    private static final int MAX_UNIFIED_PAGES = 20;
    private static final int MAX_UNIFIED_ITEMS = 2_000;
    private static final List<Map.Entry<Class<? extends Throwable>, InstagramApiException.TransportCause>> CAUSE_MAP = List.of(
            Map.entry(HttpConnectTimeoutException.class, InstagramApiException.TransportCause.CONNECT_TIMEOUT),
            Map.entry(HttpTimeoutException.class, InstagramApiException.TransportCause.REQUEST_TIMEOUT),
            Map.entry(SocketTimeoutException.class, InstagramApiException.TransportCause.SOCKET_TIMEOUT),
            Map.entry(ConnectException.class, InstagramApiException.TransportCause.CONNECTION),
            Map.entry(UnknownHostException.class, InstagramApiException.TransportCause.DNS),
            Map.entry(SSLException.class, InstagramApiException.TransportCause.TLS),
            Map.entry(InterruptedIOException.class, InstagramApiException.TransportCause.INTERRUPTED),
            Map.entry(InterruptedException.class, InstagramApiException.TransportCause.INTERRUPTED)
    );

    private final InstagramProperties properties;
    private final ObjectMapper mapper;
    private final RestClient client;

    InstagramGraphTransport(InstagramProperties properties, ObjectMapper mapper, RestClient client) {
        this.properties = properties;
        this.mapper = mapper;
        this.client = client;
    }

    record EndpointSpec(String pathOrBase, Map<String, ?> params) {}

    record BearerUri(URI uri, String token) {
        @Override public String toString() { return "BearerUri[uri=" + uri + "]"; }
    }

    record GraphRequest(String path, String token, Map<String, ?> params) {
        @Override public String toString() { return "GraphRequest[path=" + path + "]"; }
    }

    record CollectionQuery(InstagramConnectionMode mode, String path, String accessToken, Map<String, ?> params) {
        @Override public String toString() { return "CollectionQuery[mode=" + mode + ", path=" + path + "]"; }
    }

    private record CursorToken(String after) {}

    static RestClient.Builder configureBuilder(RestClient.Builder builder, ObjectMapper mapper) {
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

    static JdkClientHttpRequestFactory requestFactory(Duration readTimeout) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(readTimeout);
        return factory;
    }

    JsonNode get(GraphRequest req) {
        return getUriWithBearer(new BearerUri(graph(new EndpointSpec(req.path(), req.params())), req.token()));
    }

    JsonNode unifiedGet(GraphRequest req) {
        return getUriWithBearer(new BearerUri(unifiedGraph(new EndpointSpec(req.path(), req.params())), req.token()));
    }

    JsonNode getUri(URI uri) {
        return request(() -> parseJson(client.get().uri(uri).retrieve().body(byte[].class)));
    }

    JsonNode getUriWithBearer(BearerUri target) {
        return request(() -> parseJson(client.get().uri(target.uri())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.token()).retrieve().body(byte[].class)));
    }

    JsonNode postForm(URI uri, MultiValueMap<String, String> form) {
        return request(() -> parseJson(client.post().uri(uri)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(byte[].class)));
    }

    JsonNode postFormWithBearer(BearerUri target, MultiValueMap<String, String> form) {
        return request(() -> parseJson(client.post().uri(target.uri())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.token())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(byte[].class)));
    }

    JsonNode postMessageJson(BearerUri target, Map<String, Object> body, AtomicInteger responseStatus) {
        return request(() -> {
            var response = client.post().uri(target.uri())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + target.token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .onStatus(status -> !status.isError(),
                            (req, httpResponse) -> responseStatus.set(httpResponse.getStatusCode().value()))
                    .toEntity(byte[].class);
            responseStatus.set(response.getStatusCode().value());
            return parseJson(response.getBody());
        });
    }

    URI graph(EndpointSpec spec) {
        var builder = UriComponentsBuilder.fromHttpUrl(
                "https://graph.instagram.com/" + properties.getApiVersion() + "/" + spec.pathOrBase());
        spec.params().forEach(builder::queryParam);
        return builder.build().encode().toUri();
    }

    URI unifiedGraph(EndpointSpec spec) {
        return fixedUri(new EndpointSpec(
                "https://graph.facebook.com/" + properties.getUnifiedApiVersion() + "/" + spec.pathOrBase(),
                spec.params()));
    }

    /** URI variables escape reserved cursor/code characters such as '+' without changing their value. */
    static URI fixedUri(EndpointSpec spec) {
        var builder = UriComponentsBuilder.fromHttpUrl(spec.pathOrBase());
        var values = new HashMap<String, Object>();
        spec.params().forEach((key, value) -> {
            String variable = "parameter" + values.size();
            builder.queryParam(key, "{" + variable + "}");
            values.put(variable, value);
        });
        return builder.encode().buildAndExpand(values).toUri();
    }

    List<JsonNode> unifiedCollection(GraphRequest req) {
        return collection(new CollectionQuery(
                InstagramConnectionMode.UNIFIED_LOGIN, req.path(), req.token(), req.params()));
    }

    List<JsonNode> collection(CollectionQuery query) {
        var items = new ArrayList<JsonNode>();
        var cursors = new HashSet<String>();
        var cursor = new CursorToken(null);
        for (int page = 0; page < MAX_UNIFIED_PAGES; page++) {
            JsonNode node = fetchCollectionPage(query, cursor);
            appendPageItems(node, items);
            String after = nextCursor(node);
            if (after == null) return List.copyOf(items);
            if (!cursors.add(after)) throw new InstagramApiClient.ConnectionFailure("account_resolution_incomplete");
            cursor = new CursorToken(after);
        }
        throw new InstagramApiClient.ConnectionFailure("account_resolution_incomplete");
    }

    private JsonNode fetchCollectionPage(CollectionQuery query, CursorToken cursor) {
        var pageParams = new HashMap<String, Object>(query.params());
        if (cursor.after() != null) pageParams.put("after", cursor.after());
        if (query.mode() == InstagramConnectionMode.UNIFIED_LOGIN) {
            return unifiedGet(new GraphRequest(query.path(), query.accessToken(), pageParams));
        }
        URI uri = fixedUri(new EndpointSpec(
                "https://graph.instagram.com/" + properties.getApiVersion() + "/" + query.path(), pageParams));
        return getUriWithBearer(new BearerUri(uri, query.accessToken()));
    }

    private static void appendPageItems(JsonNode node, List<JsonNode> items) {
        requireCollection(node);
        for (var item : node.path("data")) {
            if (items.size() >= MAX_UNIFIED_ITEMS) {
                throw new InstagramApiClient.ConnectionFailure("account_resolution_incomplete");
            }
            items.add(item);
        }
    }

    private static String nextCursor(JsonNode node) {
        JsonNode next = node.path("paging").path("next");
        if (isAbsentCursor(next)) return null;
        JsonNode cursor = node.path("paging").path("cursors").path("after");
        if (!isValidCursorText(next) || !isValidCursorText(cursor)) {
            throw new InstagramApiClient.ConnectionFailure("account_resolution_incomplete");
        }
        if (cursor.asText().length() > 4096) {
            throw new InstagramApiClient.ConnectionFailure("account_resolution_incomplete");
        }
        return cursor.asText();
    }

    private static boolean isAbsentCursor(JsonNode next) {
        if (next.isMissingNode() || next.isNull()) return true;
        return next.isTextual() && next.asText().isBlank();
    }

    private static boolean isValidCursorText(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank();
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

    private JsonNode request(Supplier<JsonNode> action) {
        try {
            return executeCheckedRequest(action);
        } catch (RestClientResponseException e) {
            throw mapHttpResponseError(e);
        } catch (ResourceAccessException e) {
            throw mapTransportError(e);
        }
    }

    private static JsonNode executeCheckedRequest(Supplier<JsonNode> action) {
        try {
            return validateResponseNode(action.get());
        } catch (InstagramApiException | InstagramApiClient.ConnectionFailure e) {
            throw e;
        } catch (RestClientResponseException | ResourceAccessException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                    InstagramApiException.TransportCause.NONE, e.getClass().getSimpleName());
        }
    }

    private static JsonNode validateResponseNode(JsonNode node) {
        if (node == null) {
            throw new InstagramApiException(0, 0,
                    InstagramApiException.FailureCategory.EMPTY_RESPONSE, 0,
                    InstagramApiException.TransportCause.NONE, "empty_response");
        }
        if (node.has("error")) throw providerError(node.path("error"));
        return node;
    }

    private static InstagramApiException mapTransportError(ResourceAccessException e) {
        var cause = transportCause(e);
        return new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.TRANSPORT_ERROR, 0, cause, "transport_" + cause.name().toLowerCase());
    }

    private InstagramApiException mapHttpResponseError(RestClientResponseException e) {
        int[] ids = parseApiErrorIds(e);
        int code = ids[0];
        int subcode = ids[1];
        if (e.getStatusCode().value() == 429) {
            return new InstagramApiClient.RateLimited(code, subcode, e.getStatusCode().value());
        }
        String reason = code != 0 ? "api_error" : "http_" + e.getStatusCode().value();
        return new InstagramApiException(code, subcode,
                InstagramApiException.FailureCategory.PROVIDER_ERROR, e.getStatusCode().value(),
                InstagramApiException.TransportCause.NONE, reason);
    }

    private int[] parseApiErrorIds(RestClientResponseException e) {
        try {
            JsonNode node = mapper.readTree(e.getResponseBodyAsByteArray());
            JsonNode error = node.has("error") ? node.path("error") : node;
            return new int[]{error.path("code").asInt(), error.path("error_subcode").asInt()};
        } catch (Exception ignored) {
            /* Never preserve a provider body or request URL. */
            return new int[]{0, 0};
        }
    }

    static InstagramApiException.TransportCause transportCause(Throwable error) {
        boolean io = false;
        for (int depth = 0; error != null && depth < 8; depth++, error = error.getCause()) {
            var mapped = matchCauseType(error);
            if (mapped != null) return mapped;
            if (error instanceof IOException) io = true;
        }
        return io ? InstagramApiException.TransportCause.IO : InstagramApiException.TransportCause.OTHER;
    }

    private static InstagramApiException.TransportCause matchCauseType(Throwable error) {
        for (var entry : CAUSE_MAP) {
            if (entry.getKey().isInstance(error)) return entry.getValue();
        }
        return null;
    }

    private static InstagramApiException providerError(JsonNode error) {
        return new InstagramApiException(error.path("code").asInt(), error.path("error_subcode").asInt(),
                InstagramApiException.FailureCategory.PROVIDER_ERROR, 0, InstagramApiException.TransportCause.NONE, "api_error");
    }

    static void requirePathId(String accountId) {
        if (accountId == null || !accountId.matches("[0-9]{1,80}")) {
            throw new InstagramApiClient.ConnectionFailure("account_mismatch");
        }
    }

    static void requireCollection(JsonNode node) {
        if (!node.path("data").isArray()) throw new InstagramApiException(0, 0);
    }

    static JsonNode one(JsonNode node) {
        return node.path("data").isArray() ? node.path("data").path(0) : node;
    }

    static String required(JsonNode node, String key) {
        String value = node.path(key).asText("");
        if (value.isBlank()) throw new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                InstagramApiException.TransportCause.NONE, "missing_" + key);
        return value;
    }

    static String requiredId(JsonNode node, String key) {
        String value = required(node, key);
        if (!isValidId(value)) throw new InstagramApiException(0, 0,
                InstagramApiException.FailureCategory.CLIENT_ERROR, 0,
                InstagramApiException.TransportCause.NONE, "invalid_" + key);
        return value;
    }

    static boolean isValidId(String id) {
        return id != null && id.matches("[0-9]{1,80}");
    }
}
