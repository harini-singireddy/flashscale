# Replica lag, slow-read proof, and fallback

## What this task delivers
1. A slow-read endpoint (GET /products/{id}/slow) that runs pg_sleep(2) to
   prove queries are executed on the replica (2D-i).
2. A replica-lag demonstration: write to primary, read immediately from
   replica, observe the old value (2D-ii).
3. Fallback to primary when the replica is unhealthy (2D-iii, upcoming).

## What is replica lag
Streaming replication is fast but not instantaneous. The primary commits and
immediately acknowledges the write; the replica receives the WAL record and
replays it. The gap between the primary's COMMIT and the replica's replay is
replica lag. It is normally milliseconds; under load or with artificial delay
it can grow.

## How we make it observable
Set recovery_min_apply_delay=3000ms on the replica (docker-compose.yml or
the replica entrypoint). This is a demo setting that guarantees any write is
invisible on the replica for at least 3 seconds.

## How to run the lag demo (no new code)
    # Reset
    curl -s -X PUT 'localhost:8080/products/1/price?price=399.99'

    # Write then read immediately
    curl -s -X PUT 'localhost:8080/products/1/price?price=9999'
    docker exec flashscale-postgres psql -U flashscale -d flashscale -tAc \
      "SELECT price FROM products WHERE id=1;"     # -> 9999.00
    docker exec flashscale-replica psql -U flashscale -d flashscale -tAc \
      "SELECT price FROM products WHERE id=1;"     # -> 399.99 (LAG)

    # After 5s
    sleep 5
    docker exec flashscale-replica psql -U flashscale -d flashscale -tAc \
      "SELECT price FROM products WHERE id=1;"     # -> 9999.00 (caught up)

## Real-world measurement (no artificial delay)
In production, measure lag rather than amplifying it:

    On primary:  SELECT pg_current_wal_lsn();
    On replica:  SELECT pg_last_wal_replay_lsn();

The gap in bytes is pg_wal_lsn_diff(). Small gap (< KB) at steady state is
healthy. A growing gap means the replica is falling behind (slow disk,
network, or replay conflicts).

## When lag matters
- Catalog reads: fine. A user seeing a price that is 10ms stale is harmless.
- Checkout that writes then reads back: NOT fine. Route read-after-write to
  the primary, or use the write response directly, or retry with backoff.

## Interview talking points
- "Streaming replication is fast but not instantaneous; the replica lags by
  the WAL replay time."
- "I made it observable with recovery_min_apply_delay=3s, demonstrated a
  write-then-immediate-read showing the old value, and showed catch-up after
  the delay."
- "In production I'd measure pg_wal_lsn_diff() instead of amplifying lag, and
  I'd route read-after-write flows to the primary."
