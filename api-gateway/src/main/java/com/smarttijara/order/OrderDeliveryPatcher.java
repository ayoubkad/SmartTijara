package com.smarttijara.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.auth.PhoneNumberUtils;
import com.smarttijara.common.PhoneNormalizer;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

final class OrderDeliveryPatcher {
    private OrderDeliveryPatcher() {}

    record DeliveryPatch(Map<String, String> fields) {
        boolean isEmpty() {
            return fields.isEmpty();
        }
    }

    private record FieldSpec(String name, JsonNode value, int maxLength) {}

    static DeliveryPatch extractPatch(AmendOrderRequest req) {
        Map<String, String> patch = new TreeMap<>();
        for (FieldSpec spec : deliveryFieldSpecs(req)) {
            appendFieldIfPresent(patch, spec);
        }
        if (patch.containsKey("deliveryPhone")) {
            patch.put("deliveryPhone", PhoneNormalizer.normalizeMoroccan(patch.get("deliveryPhone")));
        }
        return new DeliveryPatch(patch);
    }

    private static List<FieldSpec> deliveryFieldSpecs(AmendOrderRequest req) {
        return List.of(
                new FieldSpec("deliveryName", req.deliveryName(), 150),
                new FieldSpec("deliveryPhone", req.deliveryPhone(), 30),
                new FieldSpec("shippingCity", req.shippingCity(), 100),
                new FieldSpec("shippingAddress", req.shippingAddress(), 1000)
        );
    }

    private static void appendFieldIfPresent(Map<String, String> patch, FieldSpec spec) {
        JsonNode value = spec.value();
        if (value == null) return;
        if (!isValidNonBlankText(value, spec.maxLength())) {
            throw new IllegalArgumentException(
                    spec.name() + " must be a non-empty string of at most " + spec.maxLength() + " characters");
        }
        patch.put(spec.name(), value.asText());
    }

    private static boolean isValidNonBlankText(JsonNode value, int maxLength) {
        if (!value.isTextual() || value.asText().isBlank()) return false;
        return value.asText().length() <= maxLength;
    }

    static void validateInstagramDeliveryPhone(JdbcTemplate jdbc, AmendOrderRequest req, DeliveryPatch patch) {
        if (!patch.fields().containsKey("deliveryPhone")) return;
        // Apply the existing checkout identity rule to delivery-contact changes too.
        // The scoped participant ID remains routing data, never a delivery phone.
        List<String> participants = jdbc.query("""
                SELECT provider_external_id FROM conversations
                WHERE id = ? AND seller_id = ? AND channel = 'INSTAGRAM'
                """, (rs, index) -> rs.getString("provider_external_id"), req.conversationId(), req.sellerId());
        if (participants.isEmpty()) return;
        String phone = patch.fields().get("deliveryPhone");
        if (!PhoneNumberUtils.isValid(phone) || phone.equals(PhoneNumberUtils.normalize(participants.get(0)))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        }
    }

    static Map<String, Object> computeDiff(Order order, DeliveryPatch patch) {
        Map<String, Object> deliveryDiff = new TreeMap<>();
        Map<String, String> oldDelivery = Map.of(
                "deliveryName", order.getDeliveryName(),
                "deliveryPhone", order.getDeliveryPhone(),
                "shippingCity", order.getShippingCity(),
                "shippingAddress", order.getShippingAddress());
        patch.fields().forEach((field, value) -> {
            if (!value.equals(oldDelivery.get(field))) {
                deliveryDiff.put(field, Map.of("before", oldDelivery.get(field), "after", value));
            }
        });
        return deliveryDiff;
    }

    static void applyPatch(Order order, DeliveryPatch patch) {
        Map<String, String> fields = patch.fields();
        if (fields.containsKey("deliveryName")) order.setDeliveryName(fields.get("deliveryName"));
        if (fields.containsKey("deliveryPhone")) order.setDeliveryPhone(fields.get("deliveryPhone"));
        if (fields.containsKey("shippingCity")) order.setShippingCity(fields.get("shippingCity"));
        if (fields.containsKey("shippingAddress")) order.setShippingAddress(fields.get("shippingAddress"));
    }
}
