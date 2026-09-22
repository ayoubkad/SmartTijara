package com.smarttijara.order;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** Missing patch fields are Java null; explicit JSON null is rejected by the service. */
public record AmendOrderRequest(
        @NotNull UUID sellerId, @NotNull UUID conversationId,
        @NotBlank @Size(max = 255) String messageId,
        String orderNumber, JsonNode desiredItems,
        JsonNode deliveryName, JsonNode deliveryPhone, JsonNode shippingCity, JsonNode shippingAddress) {}
