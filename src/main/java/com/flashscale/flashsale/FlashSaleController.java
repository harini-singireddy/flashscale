package com.flashscale.flashsale;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/flash-sale")
public class FlashSaleController {

    private final FlashSaleService service;

    public FlashSaleController(FlashSaleService service) {
        this.service = service;
    }

    @PostMapping("/{productId}/checkout")
    public ResponseEntity<Map<String, Object>> checkout(
            @PathVariable Long productId,
            @RequestParam(defaultValue = "1") int qty) {

        long remaining = service.checkout(productId, qty);
        return ResponseEntity.ok(Map.of(
                "productId", productId,
                "remainingStock", remaining
        ));
    }

    @ExceptionHandler(SoldOutException.class)
    public ResponseEntity<Map<String, String>> handleSoldOut(SoldOutException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "SOLD_OUT", "message", e.getMessage()));
    }

    @ExceptionHandler(StockNotSeededException.class)
    public ResponseEntity<Map<String, String>> handleNotSeeded(StockNotSeededException e) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "STOCK_NOT_SEEDED", "message", e.getMessage()));
    }
}
