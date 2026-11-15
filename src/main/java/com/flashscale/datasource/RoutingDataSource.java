package com.flashscale.datasource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

public class RoutingDataSource extends AbstractRoutingDataSource {

    private static final Logger log = LoggerFactory.getLogger(RoutingDataSource.class);

    public enum Target {
        PRIMARY, REPLICA
    }

    private static final ThreadLocal<Target> CURRENT = new ThreadLocal<>();

    public static void set(Target target) {
        CURRENT.set(target);
    }

    public static void clear() {
        CURRENT.remove();
    }

    @Override
    protected Object determineCurrentLookupKey() {
        Target t = CURRENT.get();
        Target resolved = (t == null) ? Target.PRIMARY : t;
        log.trace("RoutingDataSource lookup: {}", resolved);
        return resolved;
    }
}