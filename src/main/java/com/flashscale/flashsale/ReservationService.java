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
    private static final String DEADLINES_KEY = "reservation:deadlines";
    private static final Duration TTL = Duration.ofMinutes(5);

    private final StringRedisTemplate redis;

    public ReservationService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public static String key(String orderId) {
        return KEY_PREFIX + orderId;
    }

    public static String member(String orderId, Long productId, int qty) {
        return orderId + ":" + productId + ":" + qty;
    }

    /**
     * Writes reservation:order:{id} = productId:qty with TTL 5min, and
     * records reservation:deadlines with score = expiryMs and member =
     * "{orderId}:{productId}:{qty}" so the sweeper can release the stock
     * even after the reservation key has expired.
     */
    public String reserve(Long productId, int qty) {
        String orderId = UUID.randomUUID().toString();
        String key = key(orderId);
        String value = productId + ":" + qty;
        long expiryMs = System.currentTimeMillis() + TTL.toMillis();

        redis.opsForValue().set(key, value, TTL);
        redis.opsForZSet().add(DEADLINES_KEY, member(orderId, productId, qty), expiryMs);

        log.info("Reserved {} for order {} (expires in {}s)", value, orderId, TTL.getSeconds());
        return orderId;
    }

    /**
     * Confirms a reservation: deletes both the reservation key AND the
     * deadline entry. Without the ZREM, the sweeper would later release
     * stock for a sale that actually happened (double-sell).
     *
     * Returns true if a reservation was found and removed.
     */
    public boolean confirm(String orderId) {
        String key = key(orderId);
        String value = redis.opsForValue().get(key);
        if (value == null) {
            return false;
        }

        // value is "productId:qty"; parse to reconstruct the deadline member
        String[] parts = value.split(":");
        Long productId = Long.parseLong(parts[0]);
        int qty = Integer.parseInt(parts[1]);
        String member = member(orderId, productId, qty);

        redis.delete(key);
        redis.opsForZSet().remove(DEADLINES_KEY, member);

        log.info("Confirmed order {} (removed reservation and deadline entry)", orderId);
        return true;
    }

    public String getReservationValue(String orderId) {
        return redis.opsForValue().get(key(orderId));
    }
}