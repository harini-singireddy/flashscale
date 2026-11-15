package com.flashscale.datasource;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class ReadOnlyRoutingAspect {

    private static final Logger log = LoggerFactory.getLogger(ReadOnlyRoutingAspect.class);

    @Around("@annotation(transactional)")
    public Object route(ProceedingJoinPoint pjp, Transactional transactional) throws Throwable {
        boolean readOnly = transactional.readOnly();
        RoutingDataSource.Target target = readOnly
                ? RoutingDataSource.Target.REPLICA
                : RoutingDataSource.Target.PRIMARY;

        RoutingDataSource.set(target);
        log.info("Routing {} for {}.{}",
                target,
                pjp.getSignature().getDeclaringType().getSimpleName(),
                pjp.getSignature().getName());
        try {
            return pjp.proceed();
        } finally {
            RoutingDataSource.clear();
        }
    }
}