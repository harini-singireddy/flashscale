package com.flashscale.flashsale;

import com.flashscale.order.OrderEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class FlashSaleService {

    private static final Logger log = LoggerFactory.getLogger(FlashSaleService.class);

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> stockDeductScript;
    private final ReservationService reservations;

    private final OrderEventPublisher publisher;

    public FlashSaleService(StringRedisTemplate redis,
                            DefaultRedisScript<Long> stockDeductScript,
                            ReservationService reservations,
                            OrderEventPublisher publisher) {
        this.redis = redis;
        this.stockDeductScript = stockDeductScript;
        this.reservations = reservations;
        this.publisher = publisher;
    }

    public CheckoutResult checkout(Long productId, int qty, String idempotencyKey) {
        String key = StockService.key(productId);
        Long result = redis.execute(
                stockDeductScript,
                List.of(key),
                String.valueOf(qty)
        );

        if (result == null) {
            throw new StockNotSeededException("Script returned null for " + key);
        }
        if (result == -2L) {
            throw new StockNotSeededException("Stock counter not seeded: " + key);
        }
        if (result == -1L) {
            log.info("Sold out: {} (requested {})", key, qty);
            throw new SoldOutException("Not enough stock for product " + productId);
        }

        String orderId = reservations.reserve(productId, qty);

        // NEW: publish the order event to Kafka (fire-and-forget)
        try {
            publisher.publish(orderId, productId, qty, idempotencyKey);
        } catch (Exception e) {
            // Log but do NOT fail the checkout: the reservation already succeeded.
            // Day 7 adds durable retry for the publish failure case.
            log.error("OrderEvent publish failed after reservation for orderId={}: {}",
                    orderId, e.getMessage(), e);
        }

        log.info("Checkout OK: {} (requested {}), remaining {}, order {}",
                key, qty, result, orderId);
        return new CheckoutResult(orderId, productId, result, 300);
    }

    public record CheckoutResult(String orderId, Long productId, long remainingStock, long expiresInSeconds) {}
}