package com.flashscale.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@Service
public class OrderEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderEventPublisher.class);
    private static final String TOPIC = "orders.created";

    private final KafkaTemplate<String, OrderEvent> kafka;

    public OrderEventPublisher(KafkaTemplate<String, OrderEvent> kafka) {
        this.kafka = kafka;
    }

    /**
     * Fire-and-forget publish of an OrderEvent to Kafka.
     *
     * The HTTP request does NOT wait for the broker acknowledgment. If the
     * publish fails, we log it (Day 7 adds retry + DLT for durable retry).
     *
     * The Kafka key is the orderId, so all events for the same order land in
     * the same partition and can be processed in order.
     */
    public void publish(String orderId, Long productId, int qty, String idempotencyKey) {
        OrderEvent event = new OrderEvent(
                UUID.randomUUID().toString(),
                orderId,
                productId,
                qty,
                idempotencyKey,
                Instant.now()
        );

        CompletableFuture<SendResult<String, OrderEvent>> future =
                kafka.send(TOPIC, orderId, event);

        future.whenComplete((result, ex) -> {
            if (ex != null) {
                log.error("Failed to publish OrderEvent for orderId={}: {}",
                        orderId, ex.getMessage(), ex);
            } else {
                log.info("Published OrderEvent eventId={} orderId={} partition={} offset={}",
                        event.eventId(),
                        orderId,
                        result.getRecordMetadata().partition(),
                        result.getRecordMetadata().offset());
            }
        });
    }
}
