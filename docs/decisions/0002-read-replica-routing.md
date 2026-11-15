# ADR 0002 - Route reads to replica via AbstractRoutingDataSource

Status: Accepted

## Context
We now have a streaming replica. Reads should use it to offload the primary.
The routing decision must be per-request and per-thread; a request that does
both reads and writes (e.g., a flash-sale checkout) must be able to switch
between the two within the same HTTP call.

## Decision
- Two HikariCP pools (primary, replica) built from flashscale.datasource.*
- RoutingDataSource extends AbstractRoutingDataSource
- ThreadLocal<Target> holds the per-thread decision
- @Transactional(readOnly = true) will set the target to REPLICA (2C)
- Default is PRIMARY if unset — safe default for correctness
- Replica pool is readOnly=true — defense in depth

## Consequences
+ Reads and writes can be routed per-transaction; a mixed request works
+ Replica load doesn't reach the primary; primary capacity reserved for writes
+ readOnly pool makes a routing bug visible, not silent
+ ThreadLocal cleanup prevents cross-request leakage
- One more thread-local to reason about; must be cleared in finally blocks
- If replica is unavailable, queries fail unless we add fallback (2D)
- Replica reads may be stale (lag) — inherent to async replication
