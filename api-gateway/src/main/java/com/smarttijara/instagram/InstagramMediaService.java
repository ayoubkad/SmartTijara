package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
@RequiredArgsConstructor
public class InstagramMediaService {
    private final InstagramIntegrationService integrations;
    private final SellerIntegrationStore store;
    private final InstagramApiClient api;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactionManager;
    private final InstagramProperties properties;

    public ImportResult importMedia(UUID sellerId, boolean stories, String after) {
        if (stories && !properties.isStoriesEnabled()) throw new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_STORIES_NOT_VERIFIED");
        if (after != null && !validCursor(after)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid media cursor.");
        var integration = integrations.requireConnected(sellerId);
        long start = System.nanoTime();
        Set<String> seen = new HashSet<>();
        String cursor = after;
        int imported = 0, pages = 0;
        String metadataLimitation = null;
        log.info("event=import_started provider=INSTAGRAM seller_id={} integration_id={} source={}", sellerId, integration.id(), stories ? "STORY" : "FEED");
        while (pages < 100 && Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(25)) < 0) {
            if (cursor != null && !seen.add(cursor)) return partial(imported, pages, cursor, "PAGINATION_LOOP");
            final String pageCursor = cursor;
            JsonNode response;
            try { response = integrations.call(integration, token -> integration.mode()==InstagramConnectionMode.INSTAGRAM_LOGIN
                    ? api.media(integration.accountId(), token, stories, pageCursor)
                    : api.media(integration.mode(),integration.accountId(),token,stories,pageCursor)); }
            catch (ResponseStatusException e) {
                if (pages == 0) throw e;
                return partial(imported, pages, cursor, e.getStatusCode().value() == 429 ? "RATE_LIMITED" : "PROVIDER_UNAVAILABLE");
            }
            if (!response.path("data").isArray()) return partial(imported, pages, cursor, "INVALID_RESPONSE");
            List<Media> items = new ArrayList<>();
            for (JsonNode node : response.path("data")) {
                Media media = normalize(node, stories);
                if (media != null) items.add(media);
                if (media == null) metadataLimitation = "UNSUPPORTED_MEDIA";
                else if (media.childrenPartial()) metadataLimitation = "CHILDREN_PARTIAL";
            }
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                var current = jdbc.queryForList("SELECT status,connection_generation FROM seller_integrations WHERE id=? AND seller_id=? FOR SHARE", integration.id(), sellerId);
                if (current.isEmpty() || !"CONNECTED".equals(current.get(0).get("status"))
                        || ((Number) current.get(0).get("connection_generation")).longValue() != integration.generation())
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_RECONNECT_REQUIRED");
                for (Media media : items) {
                    try {
                        jdbc.update("""
                                INSERT INTO integration_media(integration_id,seller_id,external_media_id,source,metadata)
                                VALUES(?,?,?,?,?::jsonb) ON CONFLICT(integration_id,external_media_id)
                                DO UPDATE SET metadata=EXCLUDED.metadata,source=EXCLUDED.source,imported_at=NOW()
                                """, integration.id(), sellerId, media.id(), stories ? "STORY" : "FEED", mapper.writeValueAsString(media));
                    } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Media normalization failed."); }
                }
            });
            imported += items.size(); pages++;
            if (!response.path("paging").hasNonNull("next")) {
                if (metadataLimitation != null) return partial(imported, pages, null, metadataLimitation);
                log.info("event=import_completed provider=INSTAGRAM integration_id={} pages={} imported={}", integration.id(), pages, imported);
                return new ImportResult("COMPLETE", imported, pages, null, null);
            }
            String next = response.path("paging").path("cursors").path("after").asText("");
            if (!validCursor(next) || seen.contains(next)) return partial(imported, pages, null, "PAGINATION_CURSOR_UNAVAILABLE");
            cursor = next;
        }
        return partial(imported, pages, cursor, "BATCH_LIMIT");
    }
    public MediaPage list(UUID sellerId, boolean stories, Long before) {
        var integration = store.seller(sellerId).orElse(null);
        if (integration == null) return new MediaPage(List.of(), null);
        var rows = jdbc.queryForList("""
                SELECT id,metadata FROM integration_media WHERE seller_id=? AND integration_id=? AND source=? AND id<?
                ORDER BY id DESC LIMIT 51
                """, sellerId, integration.id(), stories ? "STORY" : "FEED", before == null ? Long.MAX_VALUE : before);
        List<Media> items = new ArrayList<>();
        for (var row : rows.subList(0, Math.min(rows.size(), 50))) {
            try { items.add(mapper.readValue(row.get("metadata").toString(), Media.class)); }
            catch (Exception e) { throw new IllegalStateException("Media metadata is unavailable."); }
        }
        return new MediaPage(items, rows.size() > 50 ? rows.get(49).get("id").toString() : null);
    }
    static Media normalize(JsonNode node, boolean stories) {
        String id = node.path("id").asText("");
        String type = node.path("media_type").asText("");
        if (!id.matches("[0-9]{1,80}") || !List.of("IMAGE", "VIDEO", "CAROUSEL_ALBUM").contains(type)) return null;
        Instant timestamp = null;
        try { if (node.hasNonNull("timestamp")) timestamp = java.time.OffsetDateTime.parse(node.path("timestamp").asText(), java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXX")).toInstant(); }
        catch (RuntimeException e) { try { timestamp = Instant.parse(node.path("timestamp").asText()); } catch (RuntimeException ignored) {} }
        List<Media> children = new ArrayList<>();
        boolean childrenPartial = node.path("children").path("paging").hasNonNull("next");
        for (JsonNode child : node.path("children").path("data")) {
            Media normalized = normalize(child, false);
            if (normalized == null) childrenPartial = true;
            else { children.add(normalized); childrenPartial |= normalized.childrenPartial(); }
        }
        return new Media(id, type, safeUrl(node, "media_url"), safeUrl(node, "thumbnail_url"), safeUrl(node, "permalink"), timestamp,
                List.copyOf(children), stories ? "STORY" : "FEED", childrenPartial, optionalText(node, "caption"), productType(node));
    }
    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() ? value.textValue() : null;
    }
    private static String productType(JsonNode node) {
        String value = optionalText(node, "media_product_type");
        // Keep exact provider identifiers as metadata, including future values. VIDEO does not imply REELS.
        return value != null && value.matches("[A-Z][A-Z0-9_]{0,63}") ? value : null;
    }
    private static String safeUrl(JsonNode node, String field) {
        if (!node.hasNonNull(field)) return null;
        String value = node.path(field).asText("");
        try { URI uri = URI.create(value); return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null ? value : null; }
        catch (RuntimeException e) { return null; }
    }
    static boolean validCursor(String cursor) { return cursor != null && cursor.matches("[A-Za-z0-9_+=/\\-]{1,4096}"); }
    private ImportResult partial(int imported, int pages, String cursor, String reason) {
        log.info("event=import_partial provider=INSTAGRAM pages={} imported={} reason={}", pages, imported, reason);
        return new ImportResult("PARTIAL", imported, pages, cursor, reason);
    }
    public record Media(String id, String mediaType, String mediaUrl, String thumbnailUrl, String permalink,
                        Instant timestamp, List<Media> children, String source, boolean childrenPartial,
                        String caption, String mediaProductType) {}
    public record MediaPage(List<Media> items, String nextCursor) {}
    public record ImportResult(String status, int imported, int pages, String nextCursor, String reason) {}
}
