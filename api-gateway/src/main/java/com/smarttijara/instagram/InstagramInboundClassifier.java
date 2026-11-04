package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;

/** Instagram Login shapes documented at instagram-platform/webhooks/examples. Never fetches media. */
@Slf4j
public final class InstagramInboundClassifier {
    private static final Set<String> MESSAGE_FIELDS = Set.of("mid", "text", "attachments", "is_echo", "is_self",
            "is_deleted", "is_unsupported", "quick_reply", "reply_to", "referral");
    private InstagramInboundClassifier() {}

    public record Classified(InstagramSourceMetadata metadata, String content,
            List<InstagramMessageAttachment.Descriptor> attachments) {
        public Classified(InstagramSourceMetadata metadata, String content) { this(metadata, content, List.of()); }
    }

    public static Classified classify(JsonNode event) {
        JsonNode message = event.path("message");
        if (event.path("is_self").asBoolean()) return ignored(InstagramSourceMetadata.Subtype.SELF);
        if (!message.isObject()) {
            if (event.path("reaction").isObject()) return auxiliary(InstagramSourceMetadata.Subtype.REACTION);
            if (event.path("read").isObject()) return auxiliary(InstagramSourceMetadata.Subtype.READ);
            if (event.path("referral").isObject()) return auxiliary(InstagramSourceMetadata.Subtype.REFERRAL);
            if (event.path("postback").isObject()) return auxiliary(InstagramSourceMetadata.Subtype.POSTBACK);
            if (event.path("message_edit").isObject()) return auxiliary(InstagramSourceMetadata.Subtype.MESSAGE_EDIT);
            return normalized(InstagramSourceMetadata.Kind.UNKNOWN_EVENT, InstagramSourceMetadata.Subtype.UNKNOWN, 0, "");
        }
        if (message.path("is_echo").asBoolean()) return ignored(InstagramSourceMetadata.Subtype.ECHO);
        if (message.path("is_deleted").asBoolean()) return ignored(InstagramSourceMetadata.Subtype.DELETED);
        if (message.path("is_self").asBoolean()) return ignored(InstagramSourceMetadata.Subtype.SELF);

        String text = message.path("text").isTextual() ? message.path("text").asText() : "";
        JsonNode attachments = message.path("attachments");
        boolean malformed = (message.has("text") && !message.path("text").isTextual())
                || (message.has("attachments") && !attachments.isArray());
        int count = attachments.isArray() ? attachments.size() : 0;
        if (count > 20) throw new IllegalArgumentException("Too many Instagram attachments");
        List<InstagramMessageAttachment.Descriptor> descriptors = new ArrayList<>();
        InstagramSourceMetadata.Subtype subtype = InstagramSourceMetadata.Subtype.TEXT;
        boolean unknown = false;
        if (attachments.isArray()) for (JsonNode attachment : attachments) {
            JsonNode payload = attachment.path("payload");
            // The documented attachment variants carry a payload URL. A type name alone does not prove media.
            InstagramSourceMetadata.Subtype current = payload.isObject() && payload.path("url").isTextual()
                    && !payload.path("url").asText().isBlank()
                    ? attachmentSubtype(attachment.path("type").asText("")) : InstagramSourceMetadata.Subtype.UNKNOWN;
            unknown |= current == InstagramSourceMetadata.Subtype.UNKNOWN;
            subtype = subtype == InstagramSourceMetadata.Subtype.TEXT ? current
                    : subtype == current ? subtype : InstagramSourceMetadata.Subtype.MIXED;
            String providerType = attachment.path("type").asText("");
            if (!providerType.matches("[a-z_]{1,40}")) providerType = "unknown";
            String locator = current == InstagramSourceMetadata.Subtype.IMAGE ? payload.path("url").asText(null) : null;
            if (locator != null && locator.length() > 8192) locator = null;
            descriptors.add(new InstagramMessageAttachment.Descriptor(UUID.randomUUID(), descriptors.size(), providerType,
                    "image".equals(providerType) ? "image" : null, locator));
        }
        if (count == 0 && malformed) subtype = InstagramSourceMetadata.Subtype.UNKNOWN;
        if (count == 0 && !malformed) {
            JsonNode story = message.path("reply_to").path("story");
            if (message.path("quick_reply").isObject() && message.path("quick_reply").path("payload").isTextual())
                subtype = InstagramSourceMetadata.Subtype.QUICK_REPLY;
            else if (story.isObject() && story.path("id").isTextual() && !story.path("id").asText().isBlank()
                    && story.path("url").isTextual() && !story.path("url").asText().isBlank())
                subtype = InstagramSourceMetadata.Subtype.STORY_REPLY;
            else if (message.path("reply_to").has("story") || message.has("quick_reply")) subtype = InstagramSourceMetadata.Subtype.UNKNOWN;
            else if (message.path("referral").isObject() || event.path("referral").isObject()) subtype = InstagramSourceMetadata.Subtype.REFERRAL;
            else if (message.has("referral") || event.has("referral")) subtype = InstagramSourceMetadata.Subtype.UNKNOWN;
            else if (message.path("is_unsupported").asBoolean()) subtype = InstagramSourceMetadata.Subtype.META_UNSUPPORTED;
        }
        if (!text.isBlank()) return withAttachments(normalized(InstagramSourceMetadata.Kind.SUPPORTED_TEXT, subtype, count, text), descriptors);
        if (count > 0) return withAttachments(normalized(unknown ? InstagramSourceMetadata.Kind.UNKNOWN_EVENT
                : descriptors.stream().anyMatch(value -> "image".equals(value.mediaType()) && value.locator() != null)
                        ? InstagramSourceMetadata.Kind.SUPPORTED_MEDIA : InstagramSourceMetadata.Kind.UNSUPPORTED_MEDIA,
                unknown ? InstagramSourceMetadata.Subtype.UNKNOWN : subtype, count, ""), descriptors);
        if (subtype == InstagramSourceMetadata.Subtype.REFERRAL) return auxiliary(subtype);
        if (message.path("text").isTextual() && text.isBlank() && subtype == InstagramSourceMetadata.Subtype.TEXT && unknownKeyCount(message) == 0)
            return ignored(InstagramSourceMetadata.Subtype.EMPTY);
        return normalized(InstagramSourceMetadata.Kind.UNKNOWN_EVENT,
                subtype == InstagramSourceMetadata.Subtype.META_UNSUPPORTED ? subtype : InstagramSourceMetadata.Subtype.UNKNOWN, 0, "");
    }

    private static Classified withAttachments(Classified classified, List<InstagramMessageAttachment.Descriptor> descriptors) {
        return new Classified(classified.metadata(), classified.content(), List.copyOf(descriptors));
    }

    private static InstagramSourceMetadata.Subtype attachmentSubtype(String type) {
        return switch (type) {
            case "image" -> InstagramSourceMetadata.Subtype.IMAGE;
            case "audio" -> InstagramSourceMetadata.Subtype.AUDIO;
            case "video" -> InstagramSourceMetadata.Subtype.VIDEO;
            case "file" -> InstagramSourceMetadata.Subtype.FILE;
            case "media" -> InstagramSourceMetadata.Subtype.MEDIA;
            case "share" -> InstagramSourceMetadata.Subtype.SHARE;
            case "ig_post" -> InstagramSourceMetadata.Subtype.IG_POST;
            case "story_mention" -> InstagramSourceMetadata.Subtype.STORY_MENTION;
            case "ig_reel" -> InstagramSourceMetadata.Subtype.IG_REEL;
            case "reel" -> InstagramSourceMetadata.Subtype.REEL;
            case "story" -> InstagramSourceMetadata.Subtype.STORY;
            case "ig_story" -> InstagramSourceMetadata.Subtype.IG_STORY;
            default -> InstagramSourceMetadata.Subtype.UNKNOWN;
        };
    }

    private static Classified normalized(InstagramSourceMetadata.Kind kind, InstagramSourceMetadata.Subtype subtype,
            int count, String text) {
        var metadata = new InstagramSourceMetadata(kind, subtype, count);
        return new Classified(metadata, text.isBlank() ? metadata.displayLabel() : text);
    }
    private static Classified auxiliary(InstagramSourceMetadata.Subtype subtype) {
        return normalized(InstagramSourceMetadata.Kind.AUXILIARY_EVENT, subtype, 0, "");
    }
    private static Classified ignored(InstagramSourceMetadata.Subtype subtype) {
        return normalized(InstagramSourceMetadata.Kind.IGNORED_EVENT, subtype, 0, "");
    }

    /** Only allowlisted shape facts and a one-way truncated mid digest may leave this boundary. */
    public static void trace(JsonNode event, Classified classified) {
        JsonNode message = event.path("message");
        int unknownKeys = unknownKeyCount(message);
        var context = InstagramWebhookTrace.current();
        log.info("event=INSTAGRAM_SOURCE_CLASSIFIED request_id={} source_kind={} source_subtype={} attachment_count={} "
                        + "has_text={} has_quick_reply={} has_reply_to={} has_referral={} unknown_key_count={} mid_hash={}",
                context == null ? null : context.requestId(), classified.metadata().kind(), classified.metadata().subtype(),
                classified.metadata().attachmentCount(), message.path("text").isTextual() && !message.path("text").asText().isBlank(),
                message.has("quick_reply"), message.has("reply_to"), message.has("referral") || event.has("referral"),
                unknownKeys, digest(message.path("mid").asText("")));
    }
    private static int unknownKeyCount(JsonNode message) {
        int count = 0;
        var keys = message.fieldNames();
        while (keys.hasNext()) if (!MESSAGE_FIELDS.contains(keys.next())) count++;
        return count;
    }
    private static String digest(String mid) {
        if (mid.isBlank()) return "NONE";
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mid.getBytes(StandardCharsets.UTF_8))).substring(0, 16); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable.", impossible); }
    }
}
