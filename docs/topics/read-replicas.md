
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
