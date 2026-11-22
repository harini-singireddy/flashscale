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

## HTTP endpoint (sub-task 4C)

POST /flash-sale/{productId}/checkout?qty=1

Maps the Lua script's return codes to HTTP:
  >= 0  -> 200 OK   { productId, remainingStock }
  -1    -> 409 Conflict { error: "SOLD_OUT" }
  -2    -> 500 Internal Server Error { error: "STOCK_NOT_SEEDED" }

Why 409 for sold-out: the request conflicts with the current resource state
(no stock). It is not a client error (the request is well-formed), and it is
not "not found" (the product exists). 409 tells the client "try later or
give up" — the correct semantic for a flash sale.

Why 500 for not-seeded: a missing counter key is a server-side bug (seeder
didn't run, key was deleted). It is not the client's fault, and the client
cannot fix it by changing the request. 500 is honest.

## How the service uses the script
FlashSaleService.checkout calls redis.execute(stockDeductScript, [key], qty).
The DefaultRedisScript bean is loaded from src/main/resources/lua/ via
ClassPathResource, so the same file is used in tests, in the IDE, in a JAR,
and in a container.

## Concurrency proof at the HTTP layer
  docker compose exec redis redis-cli SET stock:product:1 5
  for i in $(seq 1 10); do
    curl -s -o /dev/null -w "%{http_code}\n" \
      -X POST localhost:8080/flash-sale/1/checkout &
  done
  wait | sort | uniq -c
  # 5 x 200, 5 x 409
  docker compose exec redis redis-cli GET stock:product:1
  # "0"

Exactly 5 of 10 concurrent HTTP requests succeed; the counter lands on 0,
never negative. The k6 proof (4E) is the full version of this test.

## Interview talking points
- "The endpoint maps three Lua return codes to three HTTP statuses:
  200 success, 409 sold out, 500 not-seeded."
- "I proved atomicity at both the Redis and HTTP layers: 10 concurrent
  requests against 5 units gives exactly 5 successes, counter lands on 0."
- "The k6 test (Day 10) will fire 1,000 concurrent checkouts against 100
  units and assert exactly 100 succeed, 0 oversells, 0 500s."

## Reservation with TTL (sub-task 4D-i)

On successful checkout, a reservation key is written:
  reservation:order:{orderId} = productId:qty   (TTL = 5 min)

orderId is a UUID for now (Kafka assigns real order IDs in Day 6).
Value encodes both productId and qty so the sweeper can release the right
amount when the reservation expires.

Why TTL: if the buyer never completes the purchase (payment fails, tab closed,
network dies), the reservation should not permanently consume stock. Redis
TTL deletes the key automatically after 5 minutes.

## What TTL alone does NOT do
Redis deletes the key on expiry, but it does NOT increment the stock counter.
Without an additional mechanism, the stock is lost. That's what the sweeper
(4D-iii) provides.

This is the difference between "the reservation expires" and "the stock is
released." They sound like the same thing but are not. 4D-i builds the
foundation; 4D-iii builds the release.

## Confirm path
POST /flash-sale/{orderId}/confirm deletes the reservation.
  200 CONFIRMED         - reservation existed, deleted
  410 EXPIRED_OR_UNKNOWN - reservation already gone (expired, or never existed)

Idempotent: the second confirm returns 410 but no error. That's the correct
semantic — the caller knows the order is not reserving stock anymore.

## Trade-offs / what I would change in production
- 5-minute TTL is a trade-off: shorter = stock returns faster, but less time
  for the buyer to pay. Longer = buyer-friendly, but stock sits idle.
- orderId is not persisted anywhere yet (Day 6 writes it to Postgres via
  Kafka). For 4D, the reservation is Redis-only; a Redis restart loses it.
- Confirmation only deletes the Redis key. Day 6 will also write the order
  row to Postgres.

## The sweeper: releasing stock on expiry (sub-task 4D-iii)

### The problem
Redis deletes the reservation key when TTL expires. But nothing increments
the stock counter back. The unit is lost forever — catastrophic during a
flash sale where abandoned carts are common.

### The design
Every reservation writes TWO Redis keys:
  SET  reservation:order:{orderId}   "productId:qty"   EX 300
  ZADD reservation:deadlines         <expiryMs>  "{orderId}:{productId}:{qty}"

reservation:deadlines is a sorted set. The score is expiry epoch milliseconds,
so it acts as a chronological priority queue. The member contains everything
the sweeper needs: orderId, productId, qty.

ReservationSweeper runs every 60s and:
  - ZRANGEBYSCORE reservation:deadlines -inf <now>  -> expired entries
  - For each: INCRBY stock:product:{productId} {qty}
             DEL reservation:order:{orderId}   (in case TTL hasn't fired yet)
             ZREM reservation:deadlines "{member}"
  - Log the release

### Confirm must ZREM
When a buyer confirms (pays), we must remove BOTH the reservation key AND
the deadline entry. Without ZREM, the sweeper would later release the stock
of a real sale, double-selling the same unit. This is the most common bug
in reservation systems; the confirm path's ZREM is what makes it correct.

### Why a sorted set and not SCAN
By the time a reservation key has expired, Redis has deleted it. The value
is gone. SCAN over reservation:order:* sees nothing — you can't release
stock you can't identify. The sorted set persists what you need.

Also, ZRANGEBYSCORE is O(log N + M) per sweep (M = number of expired
entries). SCAN is O(total keys). For 100k reservations, the sorted set is
far cheaper.

### The full lifecycle
  Active    -> Confirm  -> sale is final; stock stays decremented
  Active    -> Expire   -> sweeper runs; stock incremented back
  Active    -> anything else is not a valid state

### Known gap (documented, fixed by Day 5)
If the app crashes between INCRBY and ZREM, the next sweep re-releases the
same stock — a double release. Idempotency keys (Day 5) close this window.
The current implementation is correct under normal operation but not under
process crash mid-sweep.

## Proof
Setup: stock=5, create a reservation with 5s TTL, rescore its deadline entry
to (now+5s), wait 15s. The sweeper runs once; stock returns to 5.

Confirmed reservation: stock stays at 4 (sale is final); deadline entry
removed by confirm, so sweeper does not touch it.

## Interview talking points
- "I use a Redis sorted set as a deadline queue: score = expiry timestamp,
  member = orderId:productId:qty. The sweeper pops expired entries and
  releases stock. This works even after Redis deletes the reservation key,
  because the member carries everything the sweeper needs."
- "Confirm must ZREM the deadline entry, or the sweeper will double-release.
  That's the failure mode I designed against from day one."
- "Known gap: a process crash between INCRBY and ZREM can double-release;
  idempotency keys fix that. I documented the gap rather than pretending
  it doesn't exist."
