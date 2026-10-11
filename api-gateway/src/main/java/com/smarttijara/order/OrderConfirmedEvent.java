package com.smarttijara.order;

import java.util.UUID;

/** A wake-up signal; the durable, seller-owned reservation remains authoritative. */
public record OrderConfirmedEvent(UUID sellerId, UUID orderId) {}
