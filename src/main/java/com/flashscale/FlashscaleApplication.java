package com.flashscale;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;

@SpringBootApplication
@EnableCaching
public class FlashscaleApplication {
    public static void main(String[] args) {
        SpringApplication.run(FlashscaleApplication.class, args);
    }
}
