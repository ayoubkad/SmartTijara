package com.smarttijara.order;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.smarttijara.order.CheckoutContextService.Decision;
import com.smarttijara.order.CheckoutContextService.PurchaseEvidence;
import com.smarttijara.order.CheckoutContextService.PurchaseIntent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Strict wire Jackson deserializers for checkout intent, evidence, and confirmation decisions. */
public final class CheckoutJsonCodecs {
    private static final Set<String> PURCHASE_INTENT_KEYS = Set.of("intent", "ambiguous");
    private static final Set<String> PURCHASE_INTENT_VALUES = Set.of("NEW_PURCHASE_INTENT", "FOLLOW_UP", "UNCLEAR");
    private static final Set<String> EVIDENCE_KEYS = Set.of("previousCheckoutId", "sourceMessageIds");
    private static final Set<String> DECISION_KEYS = Set.of("intent", "explicit_approval", "requested_changes", "ambiguous");
    private static final Set<String> DECISION_INTENTS = Set.of("CONFIRM_ORDER", "MODIFY_ORDER", "REJECT_ORDER", "UNCLEAR");

    private CheckoutJsonCodecs() {}

    private static void requireStartObject(JsonParser parser, String errorMessage) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            throw invalid(parser, errorMessage);
        }
    }

    private static String nextUniqueField(JsonParser parser, Set<String> allowed, Set<String> existing, String errorMessage)
            throws IOException {
        if (parser.currentToken() != JsonToken.FIELD_NAME) {
            throw invalid(parser, errorMessage);
        }
        String key = parser.currentName();
        if (!allowed.contains(key) || existing.contains(key)) {
            throw invalid(parser, errorMessage);
        }
        return key;
    }

    private static String readAllowedString(JsonParser parser, JsonToken token, Set<String> allowed, String errorMessage)
            throws IOException {
        if (token != JsonToken.VALUE_STRING || !allowed.contains(parser.getText())) {
            throw invalid(parser, errorMessage);
        }
        return parser.getText();
    }

    private static boolean readStrictBoolean(JsonParser parser, JsonToken token, String errorMessage) throws IOException {
        if (token != JsonToken.VALUE_TRUE && token != JsonToken.VALUE_FALSE) {
            throw invalid(parser, errorMessage);
        }
        return token == JsonToken.VALUE_TRUE;
    }

    private static UUID readCanonicalUuid(JsonParser parser, JsonToken token, String errorMessage) throws IOException {
        if (token != JsonToken.VALUE_STRING) {
            throw invalid(parser, errorMessage);
        }
        try {
            UUID parsed = UUID.fromString(parser.getText());
            if (!parsed.toString().equals(parser.getText())) {
                throw invalid(parser, errorMessage);
            }
            return parsed;
        } catch (IllegalArgumentException malformed) {
            throw invalid(parser, errorMessage);
        }
    }

    private static List<String> readBoundedSources(JsonParser parser, JsonToken token, String errorMessage) throws IOException {
        if (token != JsonToken.START_ARRAY) {
            throw invalid(parser, errorMessage);
        }
        List<String> sources = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (parser.currentToken() != JsonToken.VALUE_STRING || sources.size() >= CheckoutModels.MAX_PURCHASE_SOURCES) {
                throw invalid(parser, errorMessage);
            }
            sources.add(parser.getText());
        }
        return sources;
    }

    private static Map<String, Object> readIntentAndBooleanFields(
            JsonParser parser, Set<String> allowedKeys, Set<String> allowedIntents, String errorMessage) throws IOException {
        requireStartObject(parser, errorMessage);
        Map<String, Object> values = new HashMap<>();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String key = nextUniqueField(parser, allowedKeys, values.keySet(), errorMessage);
            JsonToken token = parser.nextToken();
            Object value = "intent".equals(key)
                    ? readAllowedString(parser, token, allowedIntents, errorMessage)
                    : readStrictBoolean(parser, token, errorMessage);
            values.put(key, value);
        }
        if (!values.keySet().equals(allowedKeys)) {
            throw invalid(parser, errorMessage);
        }
        return values;
    }

    private static JsonMappingException invalid(JsonParser parser, String errorMessage) {
        return JsonMappingException.from(parser, errorMessage);
    }

    /** Model semantics are separate from the application-owned source references. */
    public static class PurchaseIntentDeserializer extends JsonDeserializer<PurchaseIntent> {
        @Override
        public PurchaseIntent deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            Map<String, Object> values = readIntentAndBooleanFields(
                    parser, PURCHASE_INTENT_KEYS, PURCHASE_INTENT_VALUES, "Invalid purchase intent.");
            return new PurchaseIntent((String) values.get("intent"), (Boolean) values.get("ambiguous"));
        }
    }

    /** Reject explicit wire nulls while preserving omitted legacy creator properties. */
    public static class PurchaseIntentWireDeserializer extends PurchaseIntentDeserializer {
        @Override
        public PurchaseIntent getNullValue(DeserializationContext context) throws JsonMappingException {
            throw invalid(context.getParser(), "Invalid purchase intent.");
        }

        @Override
        public PurchaseIntent getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    public static class PurchaseEvidenceDeserializer extends JsonDeserializer<PurchaseEvidence> {
        private static final String ERROR = "Invalid purchase evidence.";

        @Override
        public PurchaseEvidence deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            requireStartObject(parser, ERROR);
            Set<String> seen = new HashSet<>();
            UUID previous = null;
            List<String> sources = new ArrayList<>();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String key = nextUniqueField(parser, EVIDENCE_KEYS, seen, ERROR);
                seen.add(key);
                JsonToken token = parser.nextToken();
                if ("previousCheckoutId".equals(key)) {
                    previous = readCanonicalUuid(parser, token, ERROR);
                } else {
                    sources = readBoundedSources(parser, token, ERROR);
                }
            }
            PurchaseEvidence evidence = new PurchaseEvidence(previous, List.copyOf(sources));
            if (!seen.equals(EVIDENCE_KEYS) || !CheckoutModels.validPurchaseEvidence(evidence)) {
                throw invalid(parser, ERROR);
            }
            return evidence;
        }
    }

    public static class PurchaseEvidenceWireDeserializer extends PurchaseEvidenceDeserializer {
        @Override
        public PurchaseEvidence getNullValue(DeserializationContext context) throws JsonMappingException {
            throw invalid(context.getParser(), "Invalid purchase evidence.");
        }

        @Override
        public PurchaseEvidence getAbsentValue(DeserializationContext context) {
            return null;
        }
    }

    /** Strict local wire parser: no coercion, duplicate keys, extra IDs or private error values. */
    public static class DecisionDeserializer extends JsonDeserializer<Decision> {
        @Override
        public Decision deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            Map<String, Object> values = readIntentAndBooleanFields(
                    parser, DECISION_KEYS, DECISION_INTENTS, "Invalid checkout decision.");
            return new Decision((String) values.get("intent"), (Boolean) values.get("explicit_approval"),
                    (Boolean) values.get("requested_changes"), (Boolean) values.get("ambiguous"));
        }
    }
}
