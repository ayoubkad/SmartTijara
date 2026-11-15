package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import org.springframework.util.StringUtils;

/** Extracts inbound WhatsApp audio/image metadata across direct and wrapped Evolution nodes. */
final class WebhookMediaExtractor {
    private static final List<String> WRAPPER_FIELDS = List.of(
            "ephemeralMessage", "viewOnceMessage", "viewOnceMessageV2", "viewOnceMessageV2Extension");

    record MediaMessageInfo(String messageType, String mediaKey, String mimetype, Integer seconds) {}

    private record MediaCandidates(
            String type, String rawNodeField, boolean hasParsedNode, String parsedKey, String parsedMime, Integer seconds) {}

    private WebhookMediaExtractor() {}

    static MediaMessageInfo extractMediaMessage(
            EvolutionWebhookPayload.MessageContent messageContent,
            JsonNode rawWebhookMessage) {
        if (messageContent == null && rawWebhookMessage == null) {
            return null;
        }
        MediaMessageInfo audioInfo = extractTypedMedia(buildAudioCandidates(messageContent, rawWebhookMessage), rawWebhookMessage);
        if (audioInfo != null) {
            return audioInfo;
        }
        return extractTypedMedia(buildImageCandidates(messageContent), rawWebhookMessage);
    }

    private static MediaCandidates buildAudioCandidates(
            EvolutionWebhookPayload.MessageContent messageContent, JsonNode rawWebhookMessage) {
        EvolutionWebhookPayload.AudioMessage audio = messageContent != null ? messageContent.audioMessage() : null;
        JsonNode rawAudioNode = findMediaNodeFromMessage(rawWebhookMessage, "audioMessage");
        Integer seconds = extractSeconds(audio, rawAudioNode);
        if (audio == null) {
            return new MediaCandidates("audio", "audioMessage", false, null, null, seconds);
        }
        return new MediaCandidates("audio", "audioMessage", true, audio.mediaKey(), audio.mimetype(), seconds);
    }

    private static MediaCandidates buildImageCandidates(EvolutionWebhookPayload.MessageContent messageContent) {
        EvolutionWebhookPayload.ImageMessage image = messageContent != null ? messageContent.imageMessage() : null;
        if (image == null) {
            return new MediaCandidates("image", "imageMessage", false, null, null, null);
        }
        return new MediaCandidates("image", "imageMessage", true, image.mediaKey(), image.mimetype(), null);
    }

    private static MediaMessageInfo extractTypedMedia(MediaCandidates candidates, JsonNode rawWebhookMessage) {
        JsonNode rawMediaNode = findMediaNodeFromMessage(rawWebhookMessage, candidates.rawNodeField());
        if (!candidates.hasParsedNode() && rawMediaNode == null) {
            return null;
        }
        return new MediaMessageInfo(
                candidates.type(),
                extractMediaKey(candidates.parsedKey(), rawMediaNode),
                extractMimetype(candidates.parsedMime(), rawMediaNode),
                candidates.seconds());
    }

    private static JsonNode findMediaNodeFromMessage(JsonNode rawWebhookMessage, String mediaFieldName) {
        if (rawWebhookMessage == null) {
            return null;
        }
        return findMediaMessageNode(rawWebhookMessage.path("message"), mediaFieldName);
    }

    private static JsonNode findMediaMessageNode(JsonNode messageContainer, String mediaFieldName) {
        if (EvolutionWebhookParser.isMissing(messageContainer)) {
            return null;
        }
        JsonNode directMedia = messageContainer.get(mediaFieldName);
        if (directMedia != null && !directMedia.isNull()) {
            return directMedia;
        }
        for (String wrapperField : WRAPPER_FIELDS) {
            JsonNode nestedMedia = findMediaMessageNode(messageContainer.path(wrapperField).path("message"), mediaFieldName);
            if (nestedMedia != null) {
                return nestedMedia;
            }
        }
        return null;
    }

    private static String extractMediaKey(String parsedMediaKey, JsonNode rawMediaNode) {
        if (StringUtils.hasText(parsedMediaKey)) {
            return parsedMediaKey;
        }
        if (EvolutionWebhookParser.isMissing(rawMediaNode)) {
            return null;
        }
        return readMediaKeyNode(rawMediaNode.get("mediaKey"));
    }

    private static String readMediaKeyNode(JsonNode mediaKeyNode) {
        if (mediaKeyNode == null || mediaKeyNode.isNull()) {
            return null;
        }
        if (mediaKeyNode.isTextual()) {
            return mediaKeyNode.asText();
        }
        JsonNode wrappedMediaKey = mediaKeyNode.get("mediaKey");
        if (wrappedMediaKey != null && wrappedMediaKey.isTextual()) {
            return wrappedMediaKey.asText();
        }
        return mediaKeyNode.toString();
    }

    private static String extractMimetype(String parsedMimetype, JsonNode rawMediaNode) {
        if (StringUtils.hasText(parsedMimetype)) {
            return parsedMimetype;
        }
        if (EvolutionWebhookParser.isMissing(rawMediaNode)) {
            return null;
        }
        return readTextualField(rawMediaNode.get("mimetype"));
    }

    private static String readTextualField(JsonNode fieldNode) {
        return fieldNode != null && fieldNode.isTextual() ? fieldNode.asText() : null;
    }

    private static Integer extractSeconds(EvolutionWebhookPayload.AudioMessage parsedAudio, JsonNode rawAudioNode) {
        if (parsedAudio != null && parsedAudio.seconds() != null) {
            return parsedAudio.seconds();
        }
        if (EvolutionWebhookParser.isMissing(rawAudioNode)) {
            return null;
        }
        return readIntField(rawAudioNode.get("seconds"));
    }

    private static Integer readIntField(JsonNode fieldNode) {
        return fieldNode != null && fieldNode.canConvertToInt() ? fieldNode.asInt() : null;
    }

    static String defaultMimetypeIfBlank(String messageType, String mimetype) {
        if (StringUtils.hasText(mimetype)) {
            return mimetype;
        }
        return "image".equals(messageType) ? "image/jpeg" : "audio/ogg; codecs=opus";
    }

    static void populateMediaStreamFields(Map<String, String> streamData, MediaMessageInfo media, JsonNode rawWebhookMessage) {
        streamData.put("messageType", media.messageType());
        if (StringUtils.hasText(media.mediaKey())) {
            streamData.put("mediaKey", media.mediaKey());
        }
        streamData.put("messageJson", serializeRawMessage(rawWebhookMessage));
        streamData.put("mimetype", defaultMimetypeIfBlank(media.messageType(), media.mimetype()));
        populateAudioDurationField(streamData, media);
    }

    private static String serializeRawMessage(JsonNode rawWebhookMessage) {
        return rawWebhookMessage != null ? rawWebhookMessage.toString() : "";
    }

    private static void populateAudioDurationField(Map<String, String> streamData, MediaMessageInfo media) {
        if (!"audio".equals(media.messageType())) {
            return;
        }
        streamData.put("seconds", media.seconds() != null ? media.seconds().toString() : "0");
    }
}
