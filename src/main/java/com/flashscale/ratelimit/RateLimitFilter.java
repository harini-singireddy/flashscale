package com.flashscale.ratelimit;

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
import java.util.List;

@Component
@Order(1)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final String KEY_PREFIX = "rate:client:";

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<List> rateLimitScript;
    private final RateLimitProperties props;

    public RateLimitFilter(StringRedisTemplate redis,
                           DefaultRedisScript<List> rateLimitScript,
                           RateLimitProperties props) {
        this.redis = redis;
        this.rateLimitScript = rateLimitScript;
        this.props = props;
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
        String key = KEY_PREFIX + clientId;
        long nowMs = System.currentTimeMillis();

        List<?> result;
        try {
            result = redis.execute(
                    rateLimitScript,
                    List.of(key),
                    String.valueOf(props.getCapacity()),
                    String.valueOf(props.getRefillPerSecond()),
                    String.valueOf(nowMs)
            );
        } catch (Exception e) {
            log.warn("Rate limit check failed for client={}: {}", clientId, e.getMessage());
            chain.doFilter(request, response);
            return;
        }

        if (result == null || result.size() < 3) {
            log.warn("Rate limit script returned unexpected result: {}", result);
            chain.doFilter(request, response);
            return;
        }

        long allowed = ((Number) result.get(0)).longValue();
        long waitMs = ((Number) result.get(1)).longValue();
        long remaining = ((Number) result.get(2)).longValue();

        response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));

        if (allowed == 0) {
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

    private String extractClientId(HttpServletRequest request) {
        String header = request.getHeader("X-Client-Id");
        if (header != null && !header.isBlank()) return header;
        return request.getRemoteAddr();
    }
}
