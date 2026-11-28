package com.flashscale.flashsale;

import com.flashscale.order.OrderRepository;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/admin")
public class AdminController {

    private final StringRedisTemplate redis;
    private final OrderRepository orders;

    public AdminController(StringRedisTemplate redis, OrderRepository orders) {
        this.redis = redis;
        this.orders = orders;
    }

    @PostMapping("/stock/{productId}/reset")
    public Map<String, Object> reset(@PathVariable Long productId,
                                     @RequestParam int value) {
        String stockKey = StockService.key(productId);
        redis.opsForValue().set(stockKey, String.valueOf(value));

        var reservationKeys = redis.keys("reservation:order:*");
        if (reservationKeys != null && !reservationKeys.isEmpty()) {
            redis.delete(reservationKeys);
        }
        redis.delete("reservation:deadlines");

        var idemKeys = redis.keys("idempotency:*");
        if (idemKeys != null && !idemKeys.isEmpty()) {
            redis.delete(idemKeys);
        }

        return Map.of(
                "productId", productId,
                "stock", value,
                "reservationsCleared", reservationKeys == null ? 0 : reservationKeys.size(),
                "idempotencyKeysCleared", idemKeys == null ? 0 : idemKeys.size()
        );
    }

    @GetMapping("/stock/{productId}")
    public Map<String, Object> get(@PathVariable Long productId) {
        String v = redis.opsForValue().get(StockService.key(productId));
        return Map.of(
                "productId", productId,
                "stock", v == null ? null : Integer.parseInt(v)
        );
    }

    /** Test-only: returns how many order rows exist in Postgres. */
    @GetMapping("/orders/count")
    public Map<String, Object> orderCount() {
        return Map.of("count", orders.count());
    }

    /** Test-only: clears the orders table between tests. */
    @DeleteMapping("/orders")
    public Map<String, Object> clearOrders() {
        long before = orders.count();
        orders.deleteAll();
        return Map.of("deleted", before);
    }
}