package com.flashscale.datasource;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;
import java.util.Map;

@Configuration
@EnableConfigurationProperties(DataSourceProperties.class)
public class DataSourceConfig {

    @Bean(name = "primaryDataSource", destroyMethod = "close")
    public HikariDataSource primaryDataSource(DataSourceProperties props) {
        return buildPool("primary", props.getPrimary());
    }

    @Bean(name = "replicaDataSource", destroyMethod = "close")
    public HikariDataSource replicaDataSource(DataSourceProperties props) {
        return buildPool("replica", props.getReplica());
    }

    @Bean
    @Primary
    public DataSource dataSource(DataSourceProperties props) {
        RoutingDataSource routing = new RoutingDataSource();

        Map<Object, Object> targets = Map.of(
                RoutingDataSource.Target.PRIMARY, primaryDataSource(props),
                RoutingDataSource.Target.REPLICA, replicaDataSource(props)
        );

        routing.setTargetDataSources(targets);
        routing.setDefaultTargetDataSource(primaryDataSource(props));
        routing.afterPropertiesSet();

        return routing;
    }

    @Bean
    public org.springframework.boot.CommandLineRunner wireHealthCheck(ReplicaHealthCheck hc) {
        return args -> RoutingDataSource.setHealthCheck(hc);
    }

    private HikariDataSource buildPool(String name, DataSourceProperties.Pool pool) {
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("flashscale-" + name);
        cfg.setJdbcUrl(pool.getUrl());
        cfg.setUsername(pool.getUsername());
        cfg.setPassword(pool.getPassword());
        cfg.setMaximumPoolSize(pool.getMaximumPoolSize());
        cfg.setMinimumIdle(pool.getMinimumIdle());
        cfg.setReadOnly(pool.isReadOnly());
        cfg.setConnectionTimeout(5_000);
        cfg.setValidationTimeout(2_000);
        return new HikariDataSource(cfg);
    }
}