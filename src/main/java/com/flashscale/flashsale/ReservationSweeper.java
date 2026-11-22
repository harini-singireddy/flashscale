package com.flashscale.flashsale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
public class ReservationSweeper {

    private static final Logger log = LoggerFactory.getLogger(ReservationSweeper.class);
    private static final String DEADLINES_KEY = "reservation:deadlines";

    private final StringRedisTemplate redis;
    private final StockService stockService;

    public ReservationSweeper(StringRedisTemplate redis, StockService stockService) {
        this.redis = redis;
        this.stockService = stockService;
    }

    /**
     * Finds deadline entries whose score (expiryMs) is in the past, and for
     * each: increments the stock counter back, deletes the (possibly-still-
     * present) reservation key, and removes the deadline entry.
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 10_000)
    public void sweep() {
        long now = System.currentTimeMillis();
        Set<String> expired = redis.opsForZSet()
                .rangeByScore(DEADLINES_KEY, Double.NEGATIVE_INFINITY, now);
        if (expired == null || expired.isEmpty()) {
            return;
        }

        for (String member : expired) {
            try {
                release(member);
            } catch (Exception e) {
                log.warn("Failed to release member {}: {}", member, e.getMessage());
                // Leave the entry in the set so the next sweep retries.
            }
        }
    }

    private void release(String member) {
        String[] parts = member.split(":");
        if (parts.length != 3) {
            log.warn("Malformed deadline member: {}", member);
            redis.opsForZSet().remove(DEADLINES_KEY, member);
            return;
        }

        String orderId = parts[0];
        Long productId = Long.parseLong(parts[1]);
        int qty = Integer.parseInt(parts[2]);

        String stockKey = StockService.key(productId);

        // Release stock atomically (INCRBY is atomic on its own).
        Long newStock = redis.opsForValue().increment(stockKey, qty);
        redis.delete(ReservationService.key(orderId));
        redis.opsForZSet().remove(DEADLINES_KEY, member);

        log.info("Swept expired reservation {}: released {} unit(s) of {} (stock now {})",
                orderId, qty, stockKey, newStock);
    }
}
