package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;

class InstagramInboundClassifierTest {
    private static final ObjectMapper mapper = new ObjectMapper();
    static Stream<JsonNode> officialFixtures() throws Exception {
        try (var input = InstagramInboundClassifierTest.class.getResourceAsStream("/instagram-login-message-fixtures.json")) {
            var rows = mapper.readTree(input);
            return java.util.stream.StreamSupport.stream(rows.spliterator(), false).toList().stream();
        }
    }

    @ParameterizedTest(name = "{index}: documented fixture")
    @MethodSource("officialFixtures")
    void documentedInstagramLoginShapesAreNormalizedWithoutInventingPrivateMediaText(JsonNode fixture) {
        assertThat(fixture.path("provenance").asText()).startsWith("https://developers.facebook.com/");
        JsonNode event = fixture.path("event");
        var result = InstagramInboundClassifier.classify(event);
        assertThat(result.metadata().kind().name()).isEqualTo(fixture.path("expectedKind").asText());
        assertThat(result.metadata().subtype().name()).isEqualTo(fixture.path("expectedSubtype").asText());
        assertThat(result.metadata().attachmentCount()).isEqualTo(fixture.path("expectedAttachmentCount").asInt());
        if (result.metadata().semanticText()) assertThat(result.content()).isEqualTo(event.path("message").path("text").asText());
        else assertThat(result.content()).doesNotContain("https://", "Synthetic media title", "SYNTHETIC_POSTBACK", "Synthetic edited text");
    }

    @Test void unknownAttachmentAndEphemeralAreNeverAssumedToBeRecognizedUnsupportedMedia() throws Exception {
        // Defensive cases are deliberately separate from documented provider fixtures.
        for (String unknown : new String[]{"future_provider_type", "ephemeral", "location", "contact"}) {
            var event = mapper.readTree("{\"message\":{\"mid\":\"synthetic\",\"attachments\":[{\"type\":\""+unknown+"\",\"payload\":{\"url\":\"https://private.example.invalid\"}}]}}");
            var result = InstagramInboundClassifier.classify(event);
            assertThat(result.metadata().kind()).isEqualTo(InstagramSourceMetadata.Kind.UNKNOWN_EVENT);
            assertThat(result.metadata().subtype()).isEqualTo(InstagramSourceMetadata.Subtype.UNKNOWN);
            assertThat(result.content()).contains("non identifié").doesNotContain("Pièce jointe", "https://");
        }
    }

    @Test void unknownAttachmentAlongsideTextPreservesTheOnlyUsableUserIntent() throws Exception {
        var event = mapper.readTree("{\"message\":{\"mid\":\"synthetic\",\"text\":\"Synthetic question\",\"attachments\":[{\"type\":\"future_preview\"}]}}");
        var result = InstagramInboundClassifier.classify(event);
        assertThat(result.metadata()).isEqualTo(new InstagramSourceMetadata(InstagramSourceMetadata.Kind.SUPPORTED_TEXT,
                InstagramSourceMetadata.Subtype.UNKNOWN, 1));
        assertThat(result.content()).isEqualTo("Synthetic question");
    }

    @Test void documentedImagesPreserveEveryLocatorAndPositionWithoutClaimingVisualInterpretation() throws Exception {
        var event = mapper.readTree("""
                {"message":{"mid":"synthetic-images","attachments":[
                    {"type":"image","payload":{"url":"https://media.example.invalid/first.jpg"}},
                    {"type":"image","payload":{"url":"https://media.example.invalid/second.png"}}
                ]}}
                """);
        var result = InstagramInboundClassifier.classify(event);
        assertThat(result.metadata()).isEqualTo(new InstagramSourceMetadata(InstagramSourceMetadata.Kind.SUPPORTED_MEDIA,
                InstagramSourceMetadata.Subtype.IMAGE, 2));
        assertThat(result.metadata().semanticText()).isFalse();
        assertThat(result.content()).contains("contenu non analysé").doesNotContain("https://");
        assertThat(result.attachments()).extracting(InstagramMessageAttachment.Descriptor::position).containsExactly(0, 1);
        assertThat(result.attachments()).extracting(InstagramMessageAttachment.Descriptor::locator)
                .containsExactly("https://media.example.invalid/first.jpg", "https://media.example.invalid/second.png");
        assertThat(result.attachments()).extracting(InstagramMessageAttachment.Descriptor::id).doesNotHaveDuplicates().doesNotContainNull();
        assertThat(result.attachments()).allSatisfy(attachment -> {
            assertThat(attachment.providerType()).isEqualTo("image");
            assertThat(attachment.mediaType()).isEqualTo("image");
            assertThat(attachment.toString()).doesNotContain("https://", "first.jpg", "second.png");
        });
    }

    @Test void captionAndImageKeepTheExactCustomerTextAndSeparateAttachmentMetadata() throws Exception {
        var result = InstagramInboundClassifier.classify(mapper.readTree("""
                {"message":{"mid":"synthetic-caption","text":"Quel est ce produit ?",
                    "attachments":[{"type":"image","payload":{"url":"https://media.example.invalid/photo.jpg"}}]}}
                """));
        assertThat(result.metadata()).isEqualTo(new InstagramSourceMetadata(InstagramSourceMetadata.Kind.SUPPORTED_TEXT,
                InstagramSourceMetadata.Subtype.IMAGE, 1));
        assertThat(result.content()).isEqualTo("Quel est ce produit ?");
        assertThat(result.attachments()).singleElement().satisfies(attachment ->
                assertThat(attachment.locator()).isEqualTo("https://media.example.invalid/photo.jpg"));
    }

    @Test void imageExtensionNeverPromotesAnUnknownOrFileProviderType() throws Exception {
        for (String providerType : new String[]{"future_type", "file"}) {
            var event = mapper.readTree("{\"message\":{\"mid\":\"synthetic\",\"attachments\":[{\"type\":\""
                    + providerType + "\",\"payload\":{\"url\":\"https://media.example.invalid/photo.jpg\"}}]}}");
            var result = InstagramInboundClassifier.classify(event);
            assertThat(result.metadata().kind()).isEqualTo("file".equals(providerType)
                    ? InstagramSourceMetadata.Kind.UNSUPPORTED_MEDIA : InstagramSourceMetadata.Kind.UNKNOWN_EVENT);
            assertThat(result.attachments()).singleElement().satisfies(attachment -> {
                assertThat(attachment.mediaType()).isNull();
                assertThat(attachment.locator()).isNull();
            });
        }
    }

    @Test void echoImageRemainsIgnoredAndNeverReservesAnAttachment() throws Exception {
        var result = InstagramInboundClassifier.classify(mapper.readTree("""
                {"message":{"mid":"synthetic-echo","is_echo":true,
                    "attachments":[{"type":"image","payload":{"url":"https://media.example.invalid/photo.jpg"}}]}}
                """));
        assertThat(result.metadata().kind()).isEqualTo(InstagramSourceMetadata.Kind.IGNORED_EVENT);
        assertThat(result.metadata().subtype()).isEqualTo(InstagramSourceMetadata.Subtype.ECHO);
        assertThat(result.attachments()).isEmpty();
    }

    @Test void attachmentLimitRejectsTheWholeOversizedSourceBeforeAllocatingDescriptors() {
        var message = mapper.createObjectNode().put("mid", "synthetic-limit");
        var attachments = message.putArray("attachments");
        for (int position = 0; position < 21; position++) attachments.addObject().put("type", "image")
                .putObject("payload").put("url", "https://media.example.invalid/image.jpg");
        assertThatThrownBy(() -> InstagramInboundClassifier.classify(mapper.createObjectNode().set("message", message)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Too many Instagram attachments");
    }

    @Test void recognizedTypeWithoutItsDocumentedPayloadIsUnknownRatherThanAssumedMedia() throws Exception {
        for (String attachment : new String[]{"{\"type\":\"image\"}", "{\"type\":\"audio\",\"payload\":{}}",
                "{\"type\":\"video\",\"payload\":{\"url\":null}}"}) {
            var result = InstagramInboundClassifier.classify(mapper.readTree("{\"message\":{\"mid\":\"synthetic\",\"attachments\":["+attachment+"]}}"));
            assertThat(result.metadata().kind()).isEqualTo(InstagramSourceMetadata.Kind.UNKNOWN_EVENT);
            assertThat(result.metadata().subtype()).isEqualTo(InstagramSourceMetadata.Subtype.UNKNOWN);
        }
    }

    @Test void malformedTextAttachmentOrStoryShapesStayUnknownWithoutInventingMedia() throws Exception {
        for (String message : new String[]{"{\"mid\":\"synthetic\",\"text\":42}", "{\"mid\":\"synthetic\",\"text\":null}",
                "{\"mid\":\"synthetic\",\"text\":\"\",\"attachments\":{\"type\":\"image\"}}",
                "{\"mid\":\"synthetic\",\"text\":\"\",\"unknown_future_field\":{}}"}) {
            assertThat(InstagramInboundClassifier.classify(mapper.readTree("{\"message\":"+message+"}")).metadata().kind())
                    .isEqualTo(InstagramSourceMetadata.Kind.UNKNOWN_EVENT);
        }
        for (String story : new String[]{"null", "\"scalar\"", "{}"}) {
            var result = InstagramInboundClassifier.classify(mapper.readTree("{\"message\":{\"mid\":\"synthetic\",\"text\":\"Synthetic question\",\"reply_to\":{\"story\":"+story+"}}}"));
            assertThat(result.metadata().kind()).isEqualTo(InstagramSourceMetadata.Kind.SUPPORTED_TEXT);
            assertThat(result.metadata().subtype()).isEqualTo(InstagramSourceMetadata.Subtype.UNKNOWN);
        }
    }

    @Test void plainPhoneIsTextAndNoNumberIsInferredFromContactLikeMetadata() throws Exception {
        var event = mapper.readTree("{\"message\":{\"mid\":\"synthetic\",\"text\":\"+212600000001\"}}");
        var result = InstagramInboundClassifier.classify(event);
        assertThat(result.metadata().kind()).isEqualTo(InstagramSourceMetadata.Kind.SUPPORTED_TEXT);
        assertThat(result.metadata().subtype()).isEqualTo(InstagramSourceMetadata.Subtype.TEXT);
        assertThat(result.content()).isEqualTo("+212600000001");
    }

    @Test void legacyPlaceholderIsUnknownWithoutClaimingAnImageWasObserved() {
        var metadata = InstagramSourceMetadata.fromStored(null, null, null, InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER);
        assertThat(metadata.kind()).isEqualTo(InstagramSourceMetadata.Kind.UNKNOWN_EVENT);
        assertThat(metadata.subtype()).isEqualTo(InstagramSourceMetadata.Subtype.LEGACY_UNKNOWN);
        assertThat(metadata.attachmentCount()).isNull();
        assertThat(metadata.displayLabel()).contains("non identifié").doesNotContain("Pièce jointe", "Image");
    }

    @Test void shapeDiagnosticsNeverExposeNamesValuesUrlsPayloadOrRawMessageId() throws Exception {
        var event = mapper.readTree("{\"message\":{\"mid\":\"private-original-mid\",\"text\":\"private-content\",\"private-unknown-key\":\"private-value\",\"attachments\":[{\"type\":\"private-unknown-type\",\"payload\":{\"url\":\"https://private-url.invalid\"}}]}}");
        Logger logger = (Logger) LoggerFactory.getLogger(InstagramInboundClassifier.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>(); captured.start(); logger.addAppender(captured);
        UUID id = UUID.randomUUID();
        try (var scope = InstagramWebhookTrace.start(id)) {
            InstagramInboundClassifier.trace(event, InstagramInboundClassifier.classify(event));
            assertThat(captured.list).hasSize(1);
            assertThat(captured.list.get(0).getFormattedMessage()).contains(id.toString(), "source_kind=SUPPORTED_TEXT",
                    "source_subtype=UNKNOWN", "attachment_count=1", "unknown_key_count=1", "mid_hash=")
                    .doesNotContain("private-original-mid", "private-content", "private-unknown-key", "private-value",
                            "private-unknown-type", "private-url");
        } finally { logger.detachAppender(captured); captured.stop(); }
    }
}
