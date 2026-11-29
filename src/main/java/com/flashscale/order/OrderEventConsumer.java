package com.flashscale.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;

@Component
public class OrderEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderEventConsumer.class);
    private static final String DEDUP_PREFIX = "processed:event:";
    private static final Duration DEDUP_TTL = Duration.ofDays(7);

    private final OrderRepository orders;
    private final StringRedisTemplate redis;

    public OrderEventConsumer(OrderRepository orders, StringRedisTemplate redis) {
        this.orders = orders;
        this.redis = redis;
    }

    @KafkaListener(topics = "orders.created", groupId = "flashscale-order-consumer")
    @Transactional
    public void consume(OrderEvent event) {
        String dedupKey = DEDUP_PREFIX + event.eventId();
        Boolean first = redis.opsForValue().setIfAbsent(dedupKey, "1", DEDUP_TTL);

        if (!Boolean.TRUE.equals(first)) {
            log.info("eventId already processed, skipping: orderId={} eventId={}",
                    event.orderId(), event.eventId());
            return;
        }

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
            // DB constraint caught a duplicate (different eventId, same orderId or idempotencyKey)
            log.warn("Duplicate OrderEvent ignored at DB: orderId={} eventId={}",
                    event.orderId(), event.eventId());
        }
    }
}
