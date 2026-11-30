package com.flashscale.flashsale;

import com.flashscale.observability.MetricsService;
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
    private final MetricsService metrics;

    public FlashSaleService(StringRedisTemplate redis,
                            DefaultRedisScript<Long> stockDeductScript,
                            ReservationService reservations,
                            OrderEventPublisher publisher,
                            MetricsService metrics) {
        this.redis = redis;
        this.stockDeductScript = stockDeductScript;
        this.reservations = reservations;
        this.publisher = publisher;
        this.metrics = metrics;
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
            metrics.checkoutSoldOut();
            throw new SoldOutException("Not enough stock for product " + productId);
        }

        String orderId = reservations.reserve(productId, qty);

        try {
            publisher.publish(orderId, productId, qty, idempotencyKey);
        } catch (Exception e) {
            log.error("OrderEvent publish failed after reservation for orderId={}: {}",
                    orderId, e.getMessage(), e);
        }

        metrics.checkoutSuccess();
        log.info("Checkout OK: {} (requested {}), remaining {}, order {}",
                key, qty, result, orderId);
        return new CheckoutResult(orderId, productId, result, 300);
    }

    public record CheckoutResult(String orderId, Long productId, long remainingStock, long expiresInSeconds) {}
}