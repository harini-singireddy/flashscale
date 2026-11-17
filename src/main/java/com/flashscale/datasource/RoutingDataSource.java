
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

    private static volatile ReplicaHealthCheck healthCheck;

    public static void setHealthCheck(ReplicaHealthCheck hc) {
        healthCheck = hc;
    }

    public static void set(Target target) {
        CURRENT.set(target);
    }

    public static void clear() {
        CURRENT.remove();
    }

    @Override
    protected Object determineCurrentLookupKey() {
        Target t = CURRENT.get();
        if (t == null) {
            return Target.PRIMARY;
        }
        if (t == Target.REPLICA && healthCheck != null && !healthCheck.isReplicaHealthy()) {
            log.warn("Replica unhealthy, routing to PRIMARY");
            return Target.PRIMARY;
        }
        return t;
    }
}