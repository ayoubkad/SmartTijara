package com.smarttijara.webhook;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/**
 * Evolution webhooks can send audioMessage.mediaKey either as a plain string,
 * as an object wrapper { "mediaKey": "..." }, or as a byte array serialized
 * as { "0": 107, "1": 98, ... }.
 */
public final class MediaKeyDeserializer extends JsonDeserializer<String> {

    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        JsonNode node = parser.getCodec().readTree(parser);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isObject()) {
            JsonNode wrapped = node.get("mediaKey");
            if (wrapped != null && wrapped.isTextual()) {
                return wrapped.asText();
            }
            // Byte array serialized as { "0": 107, "1": 98, ... }
            byte[] bytes = objectToByteArray(node);
            if (bytes != null) {
                return Base64.getEncoder().encodeToString(bytes);
            }
        }
        return null;
    }

    private static byte[] objectToByteArray(JsonNode node) {
        TreeMap<Integer, Byte> map = new TreeMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            try {
                int index = Integer.parseInt(entry.getKey());
                if (entry.getValue().isInt()) {
                    map.put(index, (byte) entry.getValue().asInt());
                }
            } catch (NumberFormatException ignored) {
                return null; // non-numeric key → not a byte array
            }
        }
        if (map.isEmpty()) return null;
        byte[] bytes = new byte[map.size()];
        int i = 0;
        for (Byte b : map.values()) {
            bytes[i++] = b;
        }
        return bytes;
    }
}
