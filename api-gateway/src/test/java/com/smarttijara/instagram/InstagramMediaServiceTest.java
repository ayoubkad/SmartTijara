package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

class InstagramMediaServiceTest {
    private final UUID seller = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final InstagramIntegrationService integrations = mock(InstagramIntegrationService.class);
    private final SellerIntegrationStore store = mock(SellerIntegrationStore.class);
    private final InstagramApiClient api = mock(InstagramApiClient.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final InstagramProperties properties = InstagramSecurityTest.properties();
    private final SellerIntegrationStore.Integration integration = new SellerIntegrationStore.Integration(id, seller,
            "17841401", "merchant", "BUSINESS", "ciphertext", Instant.parse("2026-12-01T00:00:00Z"),
            InstagramApiClient.SCOPES, "CONNECTED", 3, Instant.parse("2026-10-01T00:00:00Z"), 5);
    private InstagramMediaService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        service = new InstagramMediaService(integrations, store, api, mapper, jdbc, transactions, properties);
        when(integrations.requireConnected(seller)).thenReturn(integration);
        when(integrations.call(eq(integration), any())).thenAnswer(call -> ((Function<String, Object>) call.getArgument(1)).apply("test-token"));
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jdbc.queryForList(anyString(), eq(id), eq(seller))).thenReturn(List.of(Map.of("status", "CONNECTED", "connection_generation", 5L)));
    }

    @Test
    void emptyCollectionIsACompleteImportAndWritesNoMedia() throws Exception {
        when(api.media("17841401", "test-token", false, null)).thenReturn(mapper.readTree("{\"data\":[]}"));
        assertThat(service.importMedia(seller, false, null)).isEqualTo(new InstagramMediaService.ImportResult("COMPLETE", 0, 1, null, null));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void multiplePagesUseCursorsAndUpsertMetadataWithoutFollowingProviderUrls() throws Exception {
        when(api.media("17841401", "test-token", false, null)).thenReturn(mapper.readTree("""
                {"data":[{"id":"1001","media_type":"IMAGE","media_url":"https://cdn.example/one.jpg"}],
                 "paging":{"next":"https://evil.example/?access_token=secret","cursors":{"after":"opaque-after"}}}
                """));
        when(api.media("17841401", "test-token", false, "opaque-after")).thenReturn(mapper.readTree("""
                {"data":[{"id":"1001","media_type":"IMAGE"},{"id":"1002","media_type":"VIDEO"}]}
                """));
        var result = service.importMedia(seller, false, null);
        assertThat(result.status()).isEqualTo("COMPLETE");
        assertThat(result.pages()).isEqualTo(2);
        assertThat(result.imported()).isEqualTo(3);
        verify(api).media("17841401", "test-token", false, "opaque-after");
        verify(jdbc, times(2)).update(contains("ON CONFLICT(integration_id,external_media_id)"), eq(id), eq(seller), eq("1001"), eq("FEED"), anyString());
        verify(jdbc).update(contains("ON CONFLICT"), eq(id), eq(seller), eq("1002"), eq("FEED"), anyString());
    }

    @Test
    void rateLimitAfterPersistedPageReturnsResumablePartialImport() throws Exception {
        when(api.media("17841401", "test-token", false, null)).thenReturn(mapper.readTree("""
                {"data":[{"id":"1001","media_type":"IMAGE"}],"paging":{"next":"opaque","cursors":{"after":"resume"}}}
                """));
        when(api.media("17841401", "test-token", false, "resume")).thenThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS));
        assertThat(service.importMedia(seller, false, null)).isEqualTo(new InstagramMediaService.ImportResult("PARTIAL", 1, 1, "resume", "RATE_LIMITED"));
        verify(transactions, times(1)).commit(any());
    }

    @Test
    void providerFailureCannotMasqueradeAsEmptySuccess() {
        when(api.media("17841401", "test-token", false, null)).thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY));
        assertThatThrownBy(() -> service.importMedia(seller, false, null)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void repeatedCursorEndsImportAndDoesNotIssueAnUnboundedRequestLoop() throws Exception {
        var page = mapper.readTree("{\"data\":[],\"paging\":{\"next\":\"ignored\",\"cursors\":{\"after\":\"repeat\"}}}");
        when(api.media("17841401", "test-token", false, null)).thenReturn(page);
        when(api.media("17841401", "test-token", false, "repeat")).thenReturn(page);
        assertThat(service.importMedia(seller, false, null).reason()).isEqualTo("PAGINATION_CURSOR_UNAVAILABLE");
        verify(api, times(2)).media(anyString(), anyString(), eq(false), nullable(String.class));
    }

    @Test
    void staleConnectionGenerationCannotCommitMediaAfterReconnect() throws Exception {
        when(api.media("17841401", "test-token", false, null)).thenReturn(mapper.readTree("{\"data\":[{\"id\":\"1001\",\"media_type\":\"IMAGE\"}]}"));
        when(jdbc.queryForList(anyString(), eq(id), eq(seller))).thenReturn(List.of(Map.of("status", "CONNECTED", "connection_generation", 6L)));
        assertThatThrownBy(() -> service.importMedia(seller, false, null)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getReason()).isEqualTo("INSTAGRAM_RECONNECT_REQUIRED"));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(transactions).rollback(any());
    }

    @Test
    void storiesAreDisabledByDefaultAndArbitraryCursorUrlsAreRejectedBeforeProviderCalls() {
        assertThatThrownBy(() -> service.importMedia(seller, true, null)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getReason()).isEqualTo("INSTAGRAM_STORIES_NOT_VERIFIED"));
        assertThatThrownBy(() -> service.importMedia(seller, false, "https://evil.example/?access_token=x"))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(integrations, api, jdbc);
    }

    @Test
    void incompleteCarouselMetadataCannotBeReportedAsComplete() throws Exception {
        when(api.media("17841401", "test-token", false, null)).thenReturn(mapper.readTree("""
                {"data":[{"id":"1001","media_type":"CAROUSEL_ALBUM",
                 "children":{"data":[{"id":"1002","media_type":"IMAGE"}],"paging":{"next":"ignored"}}}]}
                """));
        assertThat(service.importMedia(seller, false, null))
                .isEqualTo(new InstagramMediaService.ImportResult("PARTIAL", 1, 1, null, "CHILDREN_PARTIAL"));
        verify(jdbc).update(contains("ON CONFLICT"), eq(id), eq(seller), eq("1001"), eq("FEED"), anyString());
        when(api.media("17841401", "test-token", false, null)).thenReturn(mapper.readTree("""
                {"data":[{"id":"1001","media_type":"CAROUSEL_ALBUM",
                 "children":{"data":[{"id":"1002","media_type":"UNSUPPORTED"}]}}]}
                """));
        assertThat(service.importMedia(seller, false, null).reason()).isEqualTo("CHILDREN_PARTIAL");
    }

    @Test
    void unsupportedRecordsCannotBeReportedAsAnEmptyCompleteImport() throws Exception {
        when(api.media("17841401", "test-token", false, null)).thenReturn(mapper.readTree("""
                {"data":[{"id":"1001","media_type":"UNSUPPORTED"}]}
                """));
        assertThat(service.importMedia(seller, false, null))
                .isEqualTo(new InstagramMediaService.ImportResult("PARTIAL", 0, 1, null, "UNSUPPORTED_MEDIA"));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void normalizePreservesProviderMediaTypeMissingUrlsAndCarouselChildLimitations() throws Exception {
        var value = InstagramMediaService.normalize(mapper.readTree("""
                {"id":"1001","media_type":"CAROUSEL_ALBUM","timestamp":"2026-10-03T10:00:00+0000",
                 "media_url":"http://unsafe.example/image.jpg","thumbnail_url":"https://user:secret@cdn.example/image.jpg",
                 "children":{"data":[{"id":"1002","media_type":"VIDEO"},{"id":"1003","media_type":"MADE_UP"}],
                  "paging":{"next":"ignored"}}}
                """), false);
        assertThat(value.timestamp()).isEqualTo(Instant.parse("2026-10-03T10:00:00Z"));
        assertThat(value.mediaUrl()).isNull();
        assertThat(value.thumbnailUrl()).isNull();
        assertThat(value.children()).hasSize(1);
        assertThat(value.children().getFirst().mediaType()).isEqualTo("VIDEO");
        assertThat(value.childrenPartial()).isTrue();
        assertThat(InstagramMediaService.normalize(mapper.readTree("{\"id\":\"bad/id\",\"media_type\":\"IMAGE\"}"), false)).isNull();
    }

    @Test
    void optionalReelMetadataAndCaptionArePersistedInExistingJsonb() throws Exception {
        String caption = "Nouvelle collection 👋\nمرحبا";
        var providerMedia = mapper.createObjectNode().put("id", "1001").put("media_type", "VIDEO")
                .put("media_product_type", "REELS").put("caption", caption)
                .put("timestamp", "2026-09-23T22:53:19+0000");
        var response = mapper.createObjectNode();
        response.putArray("data").add(providerMedia);
        when(api.media("17841401", "test-token", false, null)).thenReturn(response);

        assertThat(service.importMedia(seller, false, null).status()).isEqualTo("COMPLETE");
        var metadata = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(contains("ON CONFLICT(integration_id,external_media_id)"), eq(id), eq(seller),
                eq("1001"), eq("FEED"), metadata.capture());
        var persisted = mapper.readValue(metadata.getValue(), InstagramMediaService.Media.class);
        assertThat(persisted.mediaType()).isEqualTo("VIDEO");
        assertThat(persisted.mediaProductType()).isEqualTo("REELS");
        assertThat(persisted.caption()).isEqualTo(caption);
        assertThat(persisted.timestamp()).isEqualTo(Instant.parse("2026-09-23T22:53:19Z"));
    }

    @Test
    void productClassificationIsNeverInferredAndFutureProviderIdentifiersRemainOpaque() throws Exception {
        var unclassified = InstagramMediaService.normalize(mapper.readTree("""
                {"id":"1001","media_type":"VIDEO"}
                """), false);
        assertThat(unclassified.mediaProductType()).isNull();
        assertThat(unclassified.caption()).isNull();
        var future = InstagramMediaService.normalize(mapper.readTree("""
                {"id":"1002","media_type":"VIDEO","media_product_type":"FUTURE_FORMAT"}
                """), false);
        assertThat(future.mediaProductType()).isEqualTo("FUTURE_FORMAT");
        assertThat(future.mediaType()).isEqualTo("VIDEO");
    }

    @Test
    void malformedOptionalMetadataCannotPreventAnOtherwiseValidMediaImport() throws Exception {
        for (String optional : List.of(
                "\"caption\":null,\"media_product_type\":null",
                "\"caption\":123,\"media_product_type\":true",
                "\"caption\":{\"text\":\"unsupported\"},\"media_product_type\":{\"type\":\"REELS\"}",
                "\"caption\":[],\"media_product_type\":\"reels\"",
                "\"caption\":false,\"media_product_type\":\"REELS<script>\"",
                "\"caption\":null,\"media_product_type\":\"" + "X".repeat(65) + "\"")) {
            var media = InstagramMediaService.normalize(mapper.readTree("{\"id\":\"1001\",\"media_type\":\"IMAGE\"," + optional + "}"), false);
            assertThat(media).isNotNull();
            assertThat(media.caption()).isNull();
            assertThat(media.mediaProductType()).isNull();
        }
        var empty = InstagramMediaService.normalize(mapper.readTree("""
                {"id":"1001","media_type":"IMAGE","caption":""}
                """), false);
        assertThat(empty.caption()).isEmpty();
    }

    @Test
    void previouslyStoredJsonWithoutOptionalFieldsRemainsReadable() throws Exception {
        var stored = mapper.readValue("""
                {"id":"1001","mediaType":"VIDEO","mediaUrl":null,"thumbnailUrl":null,"permalink":null,
                 "timestamp":"2026-09-23T22:53:19Z","children":[],"source":"FEED","childrenPartial":false}
                """, InstagramMediaService.Media.class);
        assertThat(stored.mediaType()).isEqualTo("VIDEO");
        assertThat(stored.timestamp()).isEqualTo(Instant.parse("2026-09-23T22:53:19Z"));
        assertThat(stored.caption()).isNull();
        assertThat(stored.mediaProductType()).isNull();
        assertThat(stored.children()).isEmpty();
    }
}
