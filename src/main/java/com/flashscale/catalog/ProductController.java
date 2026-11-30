package com.flashscale.catalog;

import com.flashscale.observability.MetricsService;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

@RestController
@RequestMapping("/products")
public class ProductController {

    private final ProductService service;
    private final MetricsService metrics;
    private final StringRedisTemplate redis;

    public ProductController(ProductService service,
                             MetricsService metrics,
                             StringRedisTemplate redis) {
        this.service = service;
        this.metrics = metrics;
        this.redis = redis;
    }

    @GetMapping("/{id}")
    public Product get(@PathVariable Long id) {
        Boolean cached = redis.hasKey("products::" + id);
        if (Boolean.TRUE.equals(cached)) {
            metrics.cacheHit();
        } else {
            metrics.cacheMiss();
        }
        return service.getProduct(id);
    }

    @GetMapping("/{id}/slow")
    public Product getSlow(@PathVariable Long id) {
        return service.getProductSlow(id);
    }

    @PutMapping("/{id}/price")
    public Product updatePrice(@PathVariable Long id, @RequestParam BigDecimal price) {
        return service.updatePrice(id, price);
    }
}