package com.flashscale.flashsale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class StockService {

    private static final Logger log = LoggerFactory.getLogger(StockService.class);
    private static final String KEY_PREFIX = "stock:product:";

    private final StringRedisTemplate redis;

    public StockService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public static String key(Long productId) {
        return KEY_PREFIX + productId;
    }

    /**
     * Seeds the Redis counter from the DB value ONLY if the key does not exist.
     * Safe to call on every startup: existing counters (which represent the
     * authoritative stock during a live sale) are never overwritten.
     */
    public void seedIfAbsent(Long productId, int initialStock) {
        String key = key(productId);
        Boolean created = redis.opsForValue().setIfAbsent(key, String.valueOf(initialStock));
        if (Boolean.TRUE.equals(created)) {
            log.info("Seeded {} = {}", key, initialStock);
        } else {
            log.info("Stock counter {} already exists (value={}), not overwriting",
                    key, redis.opsForValue().get(key));
        }
    }

    public Integer getStock(Long productId) {
        String v = redis.opsForValue().get(key(productId));
        return v == null ? null : Integer.parseInt(v);
    }
}
