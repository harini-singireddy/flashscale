package com.flashscale.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

@Service
public class MetricsService {

    private final Counter cacheHits;
    private final Counter cacheMisses;
    private final Counter checkoutSuccess;
    private final Counter checkoutSoldOut;
    private final Counter rateLimitRejections;

    public MetricsService(MeterRegistry registry) {
        this.cacheHits = Counter.builder("flashscale.cache.hits")
                .description("Catalog cache hits")
                .register(registry);
        this.cacheMisses = Counter.builder("flashscale.cache.misses")
                .description("Catalog cache misses")
                .register(registry);
        this.checkoutSuccess = Counter.builder("flashscale.checkout.success")
                .description("Successful flash-sale checkouts")
                .register(registry);
        this.checkoutSoldOut = Counter.builder("flashscale.checkout.soldout")
                .description("Flash-sale sold-out rejections")
                .register(registry);
        this.rateLimitRejections = Counter.builder("flashscale.ratelimit.rejections")
                .description("Requests rejected by the rate limiter")
                .register(registry);
    }

    public void cacheHit() { cacheHits.increment(); }
    public void cacheMiss() { cacheMisses.increment(); }
    public void checkoutSuccess() { checkoutSuccess.increment(); }
    public void checkoutSoldOut() { checkoutSoldOut.increment(); }
    public void rateLimitRejection() { rateLimitRejections.increment(); }
}
