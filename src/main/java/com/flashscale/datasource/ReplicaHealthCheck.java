package com.flashscale.datasource;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.Statement;

@Component
@EnableScheduling
public class ReplicaHealthCheck implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(ReplicaHealthCheck.class);

    private final HikariDataSource replica;

    private volatile boolean healthy = true;
    private volatile String lastError;

    public ReplicaHealthCheck(@Qualifier("replicaDataSource") HikariDataSource replica) {
        this.replica = replica;
    }

    public boolean isReplicaHealthy() {
        return healthy;
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 1000)
    public void probe() {
        try (Connection c = replica.getConnection(); Statement s = c.createStatement()) {
            s.setQueryTimeout(2);
            s.execute("SELECT 1");
            if (!healthy) {
                log.info("Replica is HEALTHY again");
            }
            healthy = true;
            lastError = null;
        } catch (Exception e) {
            if (healthy) {
                log.warn("Replica is UNHEALTHY: {}", e.getMessage());
            }
            healthy = false;
            lastError = e.getMessage();
        }
    }

    @Override
    public Health health() {
        if (healthy) {
            return Health.up().withDetail("replica", "reachable").build();
        }
        return Health.down().withDetail("replica", "unreachable").withDetail("error", lastError).build();
    }
}
