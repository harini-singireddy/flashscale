package com.flashscale.flashsale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/flash-sale")
public class FlashSaleController {

    private static final Logger log = LoggerFactory.getLogger(FlashSaleController.class);

    private final FlashSaleService service;
    private final ReservationService reservations;
    private final IdempotencyService idempotency;

    public FlashSaleController(FlashSaleService service,
                               ReservationService reservations,
                               IdempotencyService idempotency) {
        this.service = service;
        this.reservations = reservations;
        this.idempotency = idempotency;
    }

    @PostMapping("/{productId}/checkout")
    public ResponseEntity<String> checkout(
            @PathVariable Long productId,
            @RequestParam(defaultValue = "1") int qty,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {

        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new MissingIdempotencyKeyException("Idempotency-Key header is required");
        }

        String fingerprint = productId + ":" + qty;
        var acquisition = idempotency.acquire(idempotencyKey, fingerprint);

        if (acquisition.state() == IdempotencyService.State.IN_FLIGHT) {
            throw new IdempotencyInFlightException(
                    "Another request with this Idempotency-Key is still in progress");
        }

        if (acquisition.state() == IdempotencyService.State.CACHED) {
            CachedResponse cached = CachedResponse.fromJson(acquisition.cachedResponse());
            log.info("Replaying cached response for key {} (status {})",
                    idempotencyKey, cached.status());
            return ResponseEntity.status(cached.status())
                    .header("Idempotent-Replay", "true")
                    .header("Content-Type", "application/json")
                    .body(cached.body());
        }

        try {
            var result = service.checkout(productId, qty, idempotencyKey);
            String body = toJson(Map.of(
                    "orderId", result.orderId(),
                    "productId", result.productId(),
                    "remainingStock", result.remainingStock(),
                    "expiresInSeconds", result.expiresInSeconds()
            ));
            CachedResponse ok = new CachedResponse(200, body, fingerprint);
            idempotency.storeResult(idempotencyKey, ok.toJson());
            return ResponseEntity.ok()
                    .header("Content-Type", "application/json")
                    .body(body);

        } catch (SoldOutException e) {
            String body = toJson(Map.of("error", "SOLD_OUT", "message", e.getMessage()));
            idempotency.storeResult(idempotencyKey,
                    new CachedResponse(409, body, fingerprint).toJson());
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .header("Content-Type", "application/json")
                    .body(body);
        }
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

    @ExceptionHandler(MissingIdempotencyKeyException.class)
    public ResponseEntity<Map<String, String>> handleMissingKey(MissingIdempotencyKeyException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", "IDEMPOTENCY_KEY_REQUIRED", "message", e.getMessage()));
    }

    @ExceptionHandler(IdempotencyInFlightException.class)
    public ResponseEntity<Map<String, String>> handleInFlight(IdempotencyInFlightException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .header("Retry-After", "2")
                .body(Map.of("error", "RETRY_LATER", "message", e.getMessage()));
    }

    @ExceptionHandler(IdempotencyKeyMismatchException.class)
    public ResponseEntity<Map<String, String>> handleMismatch(IdempotencyKeyMismatchException e) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(Map.of("error", "IDEMPOTENCY_KEY_MISMATCH", "message", e.getMessage()));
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

    private static String toJson(Object o) {
        return new tools.jackson.databind.ObjectMapper().writeValueAsString(o);
    }
}
