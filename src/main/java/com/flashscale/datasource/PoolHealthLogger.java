package com.flashscale.datasource;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class PoolHealthLogger {

    private static final Logger log = LoggerFactory.getLogger(PoolHealthLogger.class);

    private final HikariDataSource primary;
    private final HikariDataSource replica;

    public PoolHealthLogger(
            @org.springframework.beans.factory.annotation.Qualifier("primaryDataSource") HikariDataSource primary,
            @org.springframework.beans.factory.annotation.Qualifier("replicaDataSource") HikariDataSource replica) {
        this.primary = primary;
        this.replica = replica;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        log.info("Hikari pool [{}] URL={} maxPoolSize={}",
                primary.getPoolName(), primary.getJdbcUrl(), primary.getMaximumPoolSize());
        log.info("Hikari pool [{}] URL={} maxPoolSize={} readOnly={}",
                replica.getPoolName(), replica.getJdbcUrl(), replica.getMaximumPoolSize(), replica.isReadOnly());
    }
}
