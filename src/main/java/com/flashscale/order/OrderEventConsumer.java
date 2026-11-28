package com.flashscale.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OrderEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderEventConsumer.class);

    private final OrderRepository orders;

    public OrderEventConsumer(OrderRepository orders) {
        this.orders = orders;
    }

    /**
     * Reads one OrderEvent and persists the corresponding Order row.
     *
     * Under Kafka's at-least-once delivery, the same event may arrive more
     * than once. The unique constraint on idempotency_key (and order_id)
     * ensures only the first write succeeds. The duplicate is caught as a
     * DataIntegrityViolationException and treated as "already processed".
     *
     * Any other exception propagates, which means the offset is not committed
     * and Kafka will redeliver. Day 7 adds retry-with-backoff + DLT so that
     * a permanently-broken event does not block the partition forever.
     */
    @KafkaListener(topics = "orders.created", groupId = "flashscale-order-consumer")
    @Transactional
    public void consume(OrderEvent event) {
        try {
            Order order = new Order(
                    event.orderId(),
                    event.productId(),
                    event.qty(),
                    event.idempotencyKey(),
                    OrderStatus.CREATED,
                    event.occurredAt()
            );
            orders.save(order);
            log.info("Order persisted: orderId={} eventId={}",
                    event.orderId(), event.eventId());
        } catch (DataIntegrityViolationException e) {
            // Kafka delivered the same event twice (expected under at-least-once).
            // The DB rejected it because order_id and/or idempotency_key already
            // exists. That's the deduplication working — log and move on.
            log.warn("Duplicate OrderEvent ignored: orderId={} eventId={}",
                    event.orderId(), event.eventId());
        }
    }
}
