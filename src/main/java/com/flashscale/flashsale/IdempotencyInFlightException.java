package com.flashscale.flashsale;

public class IdempotencyInFlightException extends RuntimeException {
    public IdempotencyInFlightException(String message) {
        super(message);
    }
}
