package com.flashscale.flashsale;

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

    public FlashSaleService(StringRedisTemplate redis,
                            DefaultRedisScript<Long> stockDeductScript) {
        this.redis = redis;
        this.stockDeductScript = stockDeductScript;
    }

    /**
     * Atomically check-and-decrement stock for the given product.
     *
     * @return remaining stock after deduction (>= 0)
     * @throws SoldOutException        if there isn't enough stock
     * @throws StockNotSeededException if the counter key doesn't exist
     */
    public long checkout(Long productId, int qty) {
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

        log.info("Checkout OK: {} (requested {}), remaining {}", key, qty, result);
        return result;
    }
}
