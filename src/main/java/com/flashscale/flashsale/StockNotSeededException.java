package com.flashscale.flashsale;

public class StockNotSeededException extends RuntimeException {
    public StockNotSeededException(String message) {
        super(message);
    }
}
