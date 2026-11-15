package com.smarttijara.order;

import java.util.UUID;

record CreateOrderCommand(
        OrderDTOs.CreateOrderRequest request,
        OrderItemPreparationService.PreparedOrder prepared,
        String deliveryPhone,
        UUID conversationId,
        boolean requireAiEligibility
) {}
