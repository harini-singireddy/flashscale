# Flash-sale stock in Redis

## What this task delivers
The stock counter for each product is moved from Postgres to Redis under
keys of the form stock:product:{id}. Redis is the source of truth for the
duration of the sale. The DB retains the catalog record and the "initial
stock" used for seeding, but is not consulted on every checkout.

## Why move stock to Redis
1. Row-level locks in Postgres collapse under high contention: 1,000 threads
   queue on SELECT ... FOR UPDATE, exhausting the connection pool.
2. Redis is single-threaded for command execution and supports Lua scripts,
   which makes "check and decrement" atomic without any lock.
3. Check-and-decrement in Redis is sub-millisecond at any concurrency.

## Seed semantics
On startup, StockSeeder reads each product's stock from Postgres and calls
StockService.seedIfAbsent, which uses Redis SETNX (setIfAbsent). If the key
already exists, it is NOT overwritten.

This matters during a live sale: a deploy mid-sale must not reset the
counter to its initial value, because that would allow selling the same
units twice.

## How to verify
    docker exec flashscale-redis redis-cli GET stock:product:1    # 100
    docker exec flashscale-redis redis-cli SET stock:product:1 37
    # restart the app
    docker exec flashscale-redis redis-cli GET stock:product:1    # 37

## Trade-offs / what I would change in production
- Seeding every product at startup is fine for a demo with two rows; in
  production it would be scoped to the SKUs in the next sale.
- StockSeeder runs as an ApplicationRunner, so the embedded web server is
  already accepting requests during seeding. A stricter design seeds before
  the web server starts (SmartLifecycle or a phase-ordered initializer).
- Redis is in-memory; if it restarts, the counters are lost. In production
  the counters would be re-seeded from a durable "reserved" count in
  Postgres, or Redis would have AOF persistence enabled.
- The DB stock column and the Redis counter can drift (DB = 100, Redis = 37
  mid-sale). This is intentional; the DB is the catalog record, Redis is
  the sale state. Reconciliation happens at sale end (Day 6, async order
  persistence writes back the final reserved count).

## Interview talking points
- "Stock lives in Redis during a sale because Redis Lua can do atomic
  check-and-decrement without locking."
- "Seeding uses SETNX so a deploy mid-sale cannot reset the counter — that
  would oversell."
- "The DB and Redis counters can intentionally diverge during a sale; the
  DB holds the catalog, Redis holds the live state."
