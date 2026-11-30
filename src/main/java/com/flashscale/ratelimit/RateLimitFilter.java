package com.flashscale.ratelimit;

import com.flashscale.observability.MetricsService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

@Component
@Order(1)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final String KEY_PREFIX = "rate:client:";
    private static final String CB_NAME = "rateLimitRedis";

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<List> rateLimitScript;
    private final RateLimitProperties props;
    private final LocalRateLimiter localFallback;
    private final MetricsService metrics;
    private final CircuitBreaker circuitBreaker;

    public RateLimitFilter(StringRedisTemplate redis,
                           DefaultRedisScript<List> rateLimitScript,
                           RateLimitProperties props,
                           LocalRateLimiter localFallback,
                           MetricsService metrics) {
        this.redis = redis;
        this.rateLimitScript = rateLimitScript;
        this.props = props;
        this.localFallback = localFallback;
        this.metrics = metrics;

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                .failureRateThreshold(50.0f)
                .minimumNumberOfCalls(2)
                .slidingWindowSize(10)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(2)
                .build();

        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(cbConfig);
        this.circuitBreaker = registry.circuitBreaker(CB_NAME);

        this.circuitBreaker.getEventPublisher()
                .onStateTransition(event ->
                        log.warn("RateLimit circuit breaker: {} -> {}",
                                event.getStateTransition().getFromState(),
                                event.getStateTransition().getToState()));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!props.isEnabled()) return true;
        String path = request.getRequestURI();
        return props.getExcludedPaths().stream().anyMatch(path::startsWith);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain)
            throws ServletException, IOException {

        String clientId = extractClientId(request);
        long[] outcome = decide(clientId);

        long allowed = outcome[0];
        long waitMs = outcome[1];
        long remaining = outcome[2];

        response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));

        if (allowed == 0) {
            metrics.rateLimitRejection();
            long retryAfterSec = Math.max(1, (waitMs + 999) / 1000);
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(retryAfterSec));
            response.setContentType("application/json");
            response.getWriter().write(
                    "{\"error\":\"RATE_LIMITED\",\"retryAfterSeconds\":" + retryAfterSec + "}");
            log.info("Rate limited client={} path={} retryAfterSec={}",
                    clientId, request.getRequestURI(), retryAfterSec);
            return;
        }

        chain.doFilter(request, response);
    }

    private long[] decide(String clientId) {
        try {
            return circuitBreaker.executeSupplier(() -> redisCheck(clientId));
        } catch (Exception e) {
            log.warn("Rate limit using LOCAL fallback for client={}: {}",
                    clientId, e.getMessage());
            return localFallback.tryConsume(
                    clientId, props.getCapacity(), props.getRefillPerSecond());
        }
    }

    private long[] redisCheck(String clientId) {
        String key = KEY_PREFIX + clientId;
        long nowMs = System.currentTimeMillis();

        List<?> result = redis.execute(
                rateLimitScript,
                List.of(key),
                String.valueOf(props.getCapacity()),
                String.valueOf(props.getRefillPerSecond()),
                String.valueOf(nowMs)
        );

        if (result == null || result.size() < 3) {
            throw new IllegalStateException("Unexpected rate limit script result: " + result);
        }
        return new long[]{
                ((Number) result.get(0)).longValue(),
                ((Number) result.get(1)).longValue(),
                ((Number) result.get(2)).longValue()
        };
    }

    private String extractClientId(HttpServletRequest request) {
        String header = request.getHeader("X-Client-Id");
        if (header != null && !header.isBlank()) return header;
        return request.getRemoteAddr();
    }
}