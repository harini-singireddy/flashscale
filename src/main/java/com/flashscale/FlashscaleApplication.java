package com.flashscale;

import com.flashscale.ratelimit.RateLimitProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.annotation.EnableCaching;

@SpringBootApplication
@EnableCaching
@EnableConfigurationProperties(RateLimitProperties.class)
public class FlashscaleApplication {
    public static void main(String[] args) {
        SpringApplication.run(FlashscaleApplication.class, args);
    }
}
