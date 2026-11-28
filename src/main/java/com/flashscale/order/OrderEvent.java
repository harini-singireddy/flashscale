package com.flashscale.order;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * The Kafka message published to the orders.created topic.
 *
 * This is separate from {@link Order} on purpose:
 *  - Order is the persistent row; it can evolve (new columns, indexes).
 *  - OrderEvent is the wire format; it must be stable because old messages
 *    may sit in Kafka for hours or days and still need to be deserializable.
 *
 * Keep this record append-only. If the shape must change, add a new field
 * (backward compatible) or introduce OrderEventV2 with a new topic.
 */
public record OrderEvent(
        @JsonProperty("eventId")        String eventId,
        @JsonProperty("orderId")        String orderId,
        @JsonProperty("productId")      Long productId,
        @JsonProperty("qty")            int qty,
        @JsonProperty("idempotencyKey") String idempotencyKey,
        @JsonProperty("occurredAt")     Instant occurredAt
) {
}
