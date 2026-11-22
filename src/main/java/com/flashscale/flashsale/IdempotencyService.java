package com.flashscale.flashsale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);
    private static final String KEY_PREFIX = "idempotency:";
    private static final String IN_PROGRESS = "__IN_PROGRESS__";
    private static final Duration IN_FLIGHT_TTL = Duration.ofMinutes(5);
    private static final Duration RESULT_TTL = Duration.ofHours(24);

    private final StringRedisTemplate redis;

    public IdempotencyService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static String key(String idempotencyKey) {
        return KEY_PREFIX + idempotencyKey;
    }

    /**
     * Attempts to claim the key with SET NX.
     *
     * Returns:
     *   ACQUIRED    - key did not exist; we set it to IN_PROGRESS, caller must run the work
     *   IN_FLIGHT   - key exists with IN_PROGRESS; another request is running
     *   CACHED      - key exists with a cached result; caller must return it as-is
     */
    public Acquisition acquire(String idempotencyKey, String requestFingerprint) {
        String redisKey = key(idempotencyKey);
        Boolean created = redis.opsForValue()
                .setIfAbsent(redisKey, IN_PROGRESS + ":" + requestFingerprint, IN_FLIGHT_TTL);
        if (Boolean.TRUE.equals(created)) {
            log.debug("Acquired idempotency key {}", idempotencyKey);
            return new Acquisition(State.ACQUIRED, null);
        }

        String existing = redis.opsForValue().get(redisKey);
        if (existing == null) {
            // Key existed at NX but expired between NX and GET. Retry by re-acquiring.
            return acquire(idempotencyKey, requestFingerprint);
        }

        if (existing.startsWith(IN_PROGRESS)) {
            // Verify the fingerprint matches — same key + different request body = client bug
            String existingFp = existing.substring(IN_PROGRESS.length() + 1);
            if (!existingFp.equals(requestFingerprint)) {
                throw new IdempotencyKeyMismatchException(
                        "Idempotency key reused with a different request body");
            }
            log.debug("Idempotency key {} is IN_PROGRESS", idempotencyKey);
            return new Acquisition(State.IN_FLIGHT, null);
        }

        log.debug("Idempotency key {} has cached response", idempotencyKey);
        return new Acquisition(State.CACHED, existing);
    }

    /**
     * Stores the final response under the key, replacing IN_PROGRESS.
     * TTL is extended to 24h — long enough for any reasonable retry window.
     */
    public void storeResult(String idempotencyKey, String responseJson) {
        String redisKey = key(idempotencyKey);
        redis.opsForValue().set(redisKey, responseJson, RESULT_TTL);
        log.info("Cached response for idempotency key {} (TTL {}h)",
                idempotencyKey, RESULT_TTL.toHours());
    }

    public enum State { ACQUIRED, IN_FLIGHT, CACHED }

    public record Acquisition(State state, String cachedResponse) {}
}
