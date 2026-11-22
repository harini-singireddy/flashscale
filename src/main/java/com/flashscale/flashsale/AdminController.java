package com.flashscale.flashsale;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/admin")
public class AdminController {

    private final StringRedisTemplate redis;

    public AdminController(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * Resets the stock counter and clears all reservations.
     * Test-only endpoint: not intended for production.
     */
    @PostMapping("/stock/{productId}/reset")
    public Map<String, Object> reset(@PathVariable Long productId,
                                      @RequestParam int value) {
        String stockKey = StockService.key(productId);
        redis.opsForValue().set(stockKey, String.valueOf(value));

        // Clear all reservation keys and deadline entries so the test starts clean
        var reservationKeys = redis.keys("reservation:order:*");
        if (reservationKeys != null && !reservationKeys.isEmpty()) {
            redis.delete(reservationKeys);
        }
        redis.delete("reservation:deadlines");

        return Map.of(
                "productId", productId,
                "stock", value,
                "reservationsCleared", reservationKeys == null ? 0 : reservationKeys.size()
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
}
