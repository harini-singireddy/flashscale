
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
