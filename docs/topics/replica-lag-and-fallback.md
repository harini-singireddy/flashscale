# Replica lag, slow-read proof, and fallback

## What this task delivers
1. A "slow read" endpoint (GET /products/{id}/slow) that runs pg_sleep(2) —
   the query takes 2 seconds only when it hits the replica.
2. Proof via response time AND pg_stat_activity that reads go to the replica,
   not the primary.
3. (Next sub-task 2D-iii) fallback to primary when the replica is unhealthy.

## Why pg_sleep is the smoking gun
pg_sleep is a Postgres function that pauses the connection for N seconds.
The endpoint runs SELECT pg_sleep(2), p.* FROM products WHERE id = ?.
- If the query is served by the replica, it takes >= 2 seconds.
- While it runs, pg_stat_activity on the replica shows an 'active' query
  matching '%pg_sleep%'; the primary shows none.

Together, response time + pg_stat_activity location + the app's 'Routing
REPLICA' log line prove the request was served by the replica. No log line
alone is proof — the query's physical location on the replica is.

## How to reproduce
  time curl -s localhost:8080/products/1/slow | jq .
  # real >= 2s

  # While the curl is in flight:
  docker exec flashscale-replica psql -U flashscale -d flashscale -c \
    "SELECT pid, query, state FROM pg_stat_activity
     WHERE state='active' AND query LIKE '%pg_sleep%';"
  # should show 1 active query

  docker exec flashscale-postgres psql -U flashscale -d flashscale -c \
    "SELECT pid, query, state FROM pg_stat_activity
     WHERE state='active' AND query LIKE '%pg_sleep%';"
  # should show 0 rows

## Why this endpoint isn't cached
The slow endpoint deliberately skips @Cacheable. A warm cache would return in
5ms from Redis and destroy the proof. The slow endpoint is a diagnostic, not
a production path.

## Trade-offs / what I would change in production
- pg_sleep in a real endpoint is unacceptable; this is a diagnostic-only
  endpoint that should be feature-flagged off in production builds.
- The slow endpoint will tie up a Tomcat thread and a replica connection for
  2 seconds — under load, this is exactly what you don't want. It exists to
  teach, not to run in prod.
- Future sub-task 2D-iii adds fallback for when the replica is unhealthy,
  so reads stay available instead of hanging on a dead pool.
