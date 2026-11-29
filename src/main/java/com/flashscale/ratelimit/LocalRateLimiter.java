package com.flashscale.ratelimit;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Fallback rate limiter used when Redis is unavailable.
 *
 * Per-instance, per-client token bucket. Less accurate than the Redis
 * limiter (each app instance has its own bucket, so the aggregate limit
 * is N x capacity for N instances), but strictly better than fail-open
 * (unlimited) or fail-closed (503 for everyone).
 */
@Component
public class LocalRateLimiter {

    private static final long CLEANUP_INTERVAL_MS = 60_000;
    private static final long IDLE_EXPIRY_MS = 10 * 60_000;

    private final ConcurrentMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private volatile long lastCleanup = System.currentTimeMillis();

    /**
     * @return {allowed (1 or 0), retryAfterMs, remainingTokens}
     */
    public long[] tryConsume(String clientId, int capacity, double refillPerSecond) {
        long now = System.currentTimeMillis();
        maybeCleanup(now);

        Bucket bucket = buckets.computeIfAbsent(clientId, k -> new Bucket(capacity, now));
        return bucket.tryConsume(now, capacity, refillPerSecond);
    }

    private void maybeCleanup(long now) {
        if (now - lastCleanup < CLEANUP_INTERVAL_MS) return;
        lastCleanup = now;
        long cutoff = now - IDLE_EXPIRY_MS;
        buckets.entrySet().removeIf(e -> e.getValue().lastRefill < cutoff);
    }

    /** Simple token bucket, guarded by its own monitor. */
    private static final class Bucket {
        private double tokens;
        private long lastRefill;

        Bucket(int capacity, long now) {
            this.tokens = capacity;
            this.lastRefill = now;
        }

        synchronized long[] tryConsume(long now, int capacity, double refillPerSecond) {
            double elapsedSec = (now - lastRefill) / 1000.0;
            tokens = Math.min(capacity, tokens + elapsedSec * refillPerSecond);
            lastRefill = now;

            if (tokens < 1) {
                long waitMs = (long) Math.ceil((1 - tokens) / refillPerSecond * 1000);
                return new long[]{0L, waitMs, (long) Math.floor(tokens)};
            }

            tokens -= 1;
            return new long[]{1L, 0L, (long) Math.floor(tokens)};
        }
    }
}
