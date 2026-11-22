package com.flashscale.flashsale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

@Service
public class ReservationService {

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);
    private static final String KEY_PREFIX = "reservation:order:";
    private static final Duration TTL = Duration.ofMinutes(5);

    private final StringRedisTemplate redis;

    public ReservationService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public static String key(String orderId) {
        return KEY_PREFIX + orderId;
    }

    /**
     * Writes a reservation for (productId, qty) with a 5-minute TTL.
     * The value encodes both productId and qty so the sweeper can release
     * the correct amount when the reservation expires.
     */
    public String reserve(Long productId, int qty) {
        String orderId = UUID.randomUUID().toString();
        String key = key(orderId);
        String value = productId + ":" + qty;
        redis.opsForValue().set(key, value, TTL);
        log.info("Reserved {} for order {} (expires in {}s)", value, orderId, TTL.getSeconds());
        return orderId;
    }

    public boolean confirm(String orderId) {
        String key = key(orderId);
        Boolean deleted = redis.delete(key);
        return Boolean.TRUE.equals(deleted);
    }

    /**
     * Reads the reservation value, or null if it doesn't exist / expired.
     * Returns [productId, qty] as a two-element array, or null.
     */
    public String getReservationValue(String orderId) {
        return redis.opsForValue().get(key(orderId));
    }
}
