
## Where the plumbing lives (and where it doesn't)

WAL streaming is a Postgres-level mechanism. The application plays no part in
copying data — its only responsibility is to decide *where to read and write*.

| Concern | Where |
|---|---|
| Primary produces WAL | docker-compose.yml -> postgres-primary.command (wal_level=replica) |
| Accepts replication connections | docker/pg/init-replication.sh (role + pg_hba) |
| Replica is bootstrapped | docker/pg/setup-replica.sh (pg_basebackup -R) |
| Replica enters standby mode | standby.signal (created by -R, then touched explicitly) |
| Replica serves reads while replaying | postgres -c hot_standby=on |
| Application routes reads/writes | upcoming: DataSourceConfig (sub-task 2B/2C) |

Proof that this is DB-to-DB and not app-driven: stop the Spring app, write to
the primary with psql, and read the row from the replica with psql. The app
does not need to be running for replication to work.

## Application wiring (sub-task 2B)

Two HikariCP pools are created from `flashscale.datasource.primary.*` and
`flashscale.datasource.replica.*` in application.yml. A `RoutingDataSource`
extends Spring's `AbstractRoutingDataSource` and holds both pools in its
target map.

- Default target: PRIMARY (safe — reads that skip routing still get fresh data)
- Routing key: `RoutingDataSource.Target` enum, stored in a ThreadLocal
- `determineCurrentLookupKey()` returns PRIMARY when the ThreadLocal is unset
- The ThreadLocal is `remove()`d in a finally block, to prevent leakage across
  requests on reused Tomcat threads
- `spring.datasource` is left unset; DataSourceAutoConfiguration is excluded so
  the routing DataSource is the only one Boot sees

Why two pools? Hikari is per-URL. A single pool can't route per-request; the
pool would hand out whichever connection it has, and reads would randomly hit
primary. Two pools = two clean routing targets.

Why readOnly=true on the replica pool? Defense in depth: even a routing bug
can't write to the replica — Postgres rejects it.

## Routing decisions (sub-task 2C)

An aspect (ReadOnlyRoutingAspect) intercepts every @Transactional method and
sets RoutingDataSource.Target to REPLICA or PRIMARY based on the annotation's
readOnly flag.

- @Transactional(readOnly = true) -> REPLICA
- @Transactional (default readOnly = false) -> PRIMARY

The aspect is ordered HIGHEST_PRECEDENCE so it runs OUTSIDE the transaction
interceptor. This ordering is what guarantees the thread-local is set before
the transaction acquires its JDBC connection. If the order were reversed, the
connection would be acquired from the default (primary) before routing ran.

The routing key is cleared in a finally block to prevent leakage across
requests on reused Tomcat threads.

Cache interaction: on a cache hit, the cache interceptor returns before the
transaction interceptor runs, so no connection is acquired and no routing
happens. Routing only matters on cache misses. A warm cache makes the replica
irrelevant for that request; a cold cache or non-cacheable endpoint does not.

Self-invocation caveat: if a method calls this.getProduct(...) internally, the
aspect is bypassed (same proxy rule as @Cacheable). The routing defaults to
primary — safe, but loses the read-scaling benefit for that call.
