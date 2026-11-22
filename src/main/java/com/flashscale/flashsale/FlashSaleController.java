package com.flashscale.flashsale;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/flash-sale")
public class FlashSaleController {

    private final FlashSaleService service;
    private final ReservationService reservations;

    public FlashSaleController(FlashSaleService service, ReservationService reservations) {
        this.service = service;
        this.reservations = reservations;
    }

    @PostMapping("/{productId}/checkout")
    public ResponseEntity<Map<String, Object>> checkout(
            @PathVariable Long productId,
            @RequestParam(defaultValue = "1") int qty) {

        var result = service.checkout(productId, qty);
        return ResponseEntity.ok(Map.of(
                "orderId", result.orderId(),
                "productId", result.productId(),
                "remainingStock", result.remainingStock(),
                "expiresInSeconds", result.expiresInSeconds()
        ));
    }

    @PostMapping("/{orderId}/confirm")
    public ResponseEntity<Map<String, Object>> confirm(@PathVariable String orderId) {
        boolean confirmed = reservations.confirm(orderId);
        if (confirmed) {
            return ResponseEntity.ok(Map.of("orderId", orderId, "status", "CONFIRMED"));
        }
        return ResponseEntity.status(HttpStatus.GONE)
                .body(Map.of("orderId", orderId, "status", "EXPIRED_OR_UNKNOWN"));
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