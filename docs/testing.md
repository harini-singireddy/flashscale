# Testing & Proofs

Each capability is demonstrated by a runnable proof, not just an assertion.

## Catalog cache hit

1. Start the stack: docker compose up -d
2. Run the app: ./mvnw spring-boot:run
3. GET once: curl localhost:8080/products/1   (log shows ">>> DB QUERY for product 1")
4. GET again: curl localhost:8080/products/1  (no new log line)
5. Load: k6 run loadtest/catalog.js           (still only one DB query in the log)
6. Inspect: docker exec -it flashscale-redis redis-cli
   KEYS 'products::*' ; TTL products::1

Expected: one DB query total for N requests; cache entry present with TTL <= 60.

## Cache invalidation on price change

1. GET /products/1 (populates cache)
2. PUT /products/1/price?price=399.99 (evicts)
3. GET /products/1 (log shows DB QUERY again)

Expected: two DB queries total, one before PUT, one after.# Testing & Proofs

Each capability is demonstrated by a runnable proof, not just an assertion.

| Proof | Command | Expected |
|---|---|---|
| (added when catalog cache lands) | n/a | n/a |

## Cache serialization round-trip

Proof that cached values deserialize back to the original type (not a
LinkedHashMap) and survive the JSON serializer:

1. docker exec flashscale-redis redis-cli FLUSHDB
2. Restart the app.
3. curl localhost:8080/products/1   — first call populates the cache.
4. curl localhost:8080/products/1   — second call returns a Product, no
   ClassCastException, no new DB query in the log.
5. docker exec flashscale-redis redis-cli GET products::1 — the JSON
   contains "@class":"com.flashscale.catalog.Product" alongside the fields.

## Two DataSources initialized

Proof both pools exist and point at different servers:

1. Start the app.
2. Look for two Hikari startup lines in the log:
   - "Hikari pool [flashscale-primary] URL=...:5432 ..."
   - "Hikari pool [flashscale-replica] URL=...:5433 ... readOnly=true"
3. curl localhost:8080/products/1 — returns 200 (routing defaults to primary,
   so this still works even without the aspect).

## Read routing to replica (sub-task 2C)

Flush Redis first so the GET is a genuine cache miss and actually hits the DB:

    docker exec flashscale-redis redis-cli FLUSHDB

Then, with the app running, watch the log:

1. curl localhost:8080/products/1
   -> log: ">>> DB QUERY for product 1" AND
           "Routing REPLICA for ProductService.getProduct"
2. curl -X PUT 'localhost:8080/products/1/price?price=399.99'
   -> log: "Routing PRIMARY for ProductService.updatePrice"
3. curl localhost:8080/products/1    (cache was evicted by the PUT)
   -> log: "Routing REPLICA for ProductService.getProduct"

Cache-warm case (optional but instructive):
4. curl localhost:8080/products/1 again — no "Routing" line appears, because
   the cache interceptor returned before the transaction interceptor started.
   The replica is bypassed entirely on a cache hit.

To prove the replica actually served the read, inspect pg_stat_statements on
the replica (if enabled), or add a temporary pg_sleep in a replica-only query
in a later sub-task (2D).

## Slow-read proof: query physically executed on replica (sub-task 2D-i)

1. time curl -s localhost:8080/products/1/slow
   -> real >= 2s (pg_sleep in effect)
   -> app log shows ">>> SLOW DB QUERY" and "Routing REPLICA"

2. While the curl runs, on the REPLICA:
   docker exec flashscale-replica psql -U flashscale -d flashscale -c \
     "SELECT pid, query, state FROM pg_stat_activity
      WHERE state='active' AND query LIKE '%pg_sleep%';"
   -> one active row

3. While the curl runs, on the PRIMARY:
   docker exec flashscale-postgres psql -U flashscale -d flashscale -c \
     "SELECT pid, query, state FROM pg_stat_activity
      WHERE state='active' AND query LIKE '%pg_sleep%';"
   -> zero rows

Conclusion: the query was executed on the replica, not the primary. The
routing is not just a log line.

## Replica lag (sub-task 2D-ii)

Configured recovery_min_apply_delay=3000ms on the replica.

    # Baseline
    curl -s -X PUT 'localhost:8080/products/1/price?price=399.99'

    # Write then read immediately
    curl -s -X PUT 'localhost:8080/products/1/price?price=9999'
    docker exec flashscale-postgres psql -U flashscale -d flashscale -tAc \
      "SELECT price FROM products WHERE id=1;"     # 9999.00
    docker exec flashscale-replica psql -U flashscale -d flashscale -tAc \
      "SELECT price FROM products WHERE id=1;"     # 399.99 (lag)

    # After 5s
    sleep 5
    docker exec flashscale-replica psql -U flashscale -d flashscale -tAc \
      "SELECT price FROM products WHERE id=1;"     # 9999.00 (caught up)

## Replica-down fallback (sub-task 2D-iii)

1. With replica up:
   curl -s -o /dev/null -w "%{http_code} in %{time_total}s\n" \
     localhost:8080/products/1/slow
   # 200 in ~2.0s (pg_sleep on replica)

2. Stop the replica:
   docker compose stop postgres-replica
   sleep 6            # one health-probe interval
   curl -s localhost:8080/actuator/health | jq '.components'
   # replica DOWN

3. Read with replica down:
   curl -s -o /dev/null -w "%{http_code} in %{time_total}s\n" \
     localhost:8080/products/1/slow
   # 200 in ~5ms — fallback to PRIMARY, no pg_sleep

4. Start the replica:
   docker start flashscale-replica
   sleep 6
   curl -s -o /dev/null -w "%{http_code} in %{time_total}s\n" \
     localhost:8080/products/1/slow
   # 200 in ~2.0s — back on replica

## Stock counter seeded in Redis (sub-task 4A)

1. Start the app; check the log:
   "Seeded stock:product:1 = 100"
   "Seeded stock:product:2 = 500"

2. Verify in Redis:
   docker exec flashscale-redis redis-cli GET stock:product:1    # 100
   docker exec flashscale-redis redis-cli GET stock:product:2    # 500

3. Idempotent seed:
   docker exec flashscale-redis redis-cli SET stock:product:1 37
   # restart the app
   docker exec flashscale-redis redis-cli GET stock:product:1    # 37 (not 100)
   # log shows "already exists, not overwriting"

## HTTP checkout endpoint (sub-task 4C)

Setup:
  docker compose exec redis redis-cli SET stock:product:1 5

1. Success:
   curl -s -X POST localhost:8080/flash-sale/1/checkout
   # 200 { productId:1, remainingStock:4 }

2. Sold out (after counter reaches 0):
   curl -s -X POST localhost:8080/flash-sale/1/checkout
   # 409 { error:"SOLD_OUT" }

3. Not seeded:
   docker compose exec redis redis-cli DEL stock:product:1
   curl -s -X POST localhost:8080/flash-sale/1/checkout
   # 500 { error:"STOCK_NOT_SEEDED" }

4. HTTP-level concurrency (5 units, 10 parallel requests):
   for i in $(seq 1 10); do
     curl -s -o /dev/null -w "%{http_code}\n" \
       -X POST localhost:8080/flash-sale/1/checkout &
   done
   wait | sort | uniq -c
   # 5 x 200, 5 x 409
   docker compose exec redis redis-cli GET stock:product:1
   # "0"

## Reservation creation (sub-task 4D-i)

Setup:
  docker compose exec redis redis-cli SET stock:product:1 5

1. Checkout:
   curl -s -X POST localhost:8080/flash-sale/1/checkout
   # 200 { orderId, productId:1, remainingStock:4, expiresInSeconds:300 }

2. Reservation exists:
   docker compose exec redis redis-cli KEYS 'reservation:order:*'
   docker compose exec redis redis-cli GET reservation:order:{orderId}
   # "1:1"
   docker compose exec redis redis-cli TTL reservation:order:{orderId}
   # ~300

3. Stock decremented:
   docker compose exec redis redis-cli GET stock:product:1
   # "4"

4. Confirm:
   curl -s -X POST localhost:8080/flash-sale/{orderId}/confirm
   # 200 { status: "CONFIRMED" }
   docker compose exec redis redis-cli EXISTS reservation:order:{orderId}
   # 0

5. Confirm again:
   curl -s -X POST localhost:8080/flash-sale/{orderId}/confirm
   # 410 { status: "EXPIRED_OR_UNKNOWN" }

## TTL expiry alone is not enough

  # Shorten the TTL for testing:
  docker compose exec redis redis-cli EXPIRE reservation:order:{orderId} 5
  sleep 6
  docker compose exec redis redis-cli EXISTS reservation:order:{orderId}
  # 0 (Redis deleted it)
  docker compose exec redis redis-cli GET stock:product:1
  # "4" — the stock was NOT released. 4D-iii (the sweeper) fixes this.

## Sweeper releases abandoned stock (sub-task 4D-iii)

Setup:
  docker compose exec redis redis-cli SET stock:product:1 5
  docker compose exec redis redis-cli DEL reservation:deadlines

1. Create reservation:
   RESP=$(curl -s -X POST localhost:8080/flash-sale/1/checkout)
   OID=$(echo "$RESP" | jq -r .orderId)
   # GET stock:product:1  -> 4
   # GET reservation:order:$OID -> "1:1"
   # ZRANGE reservation:deadlines 0 -1 -> "$OID:1:1"

2. Shorten TTL for testing:
   docker compose exec redis redis-cli EXPIRE "reservation:order:$OID" 5
   NOW_PLUS_5S=$(( $(date +%s%3N) + 5000 ))
   docker compose exec redis redis-cli ZADD reservation:deadlines \
     "$NOW_PLUS_5S" "$OID:1:1"

3. Wait 15s (expiry + one sweeper tick):
   sleep 15
   # GET stock:product:1 -> 5  (unit returned)
   # EXISTS reservation:order:$OID -> 0
   # ZRANGE reservation:deadlines 0 -1 -> empty

4. Confirm-path check:
   docker compose exec redis redis-cli SET stock:product:1 5
   RESP=$(curl -s -X POST localhost:8080/flash-sale/1/checkout)
   OID=$(echo "$RESP" | jq -r .orderId)
   curl -s -X POST "localhost:8080/flash-sale/$OID/confirm"
   # After 15s wait, stock should still be 4 (not released)

## Flash-sale concurrency proof (sub-task 4E)

### Setup
    curl -s -X POST 'localhost:8080/admin/stock/1/reset?value=100'
    # stock:product:1 = 100; reservation keys cleared

### Run
    docker compose --profile loadtest run --rm -T k6 run /scripts/flash-sale.js

### Observed thresholds (all green)
    flash_sale_success   ✓ count==100
    flash_sale_sold_out  ✓ count==900
    flash_sale_error     ✓ count==0

    final Redis stock: 0

Note: k6's default http_req_failed shows 89.82% because 409 is counted as
"failed". The custom counters are the real proof: 100 success, 900 sold out,
0 server errors.

### What this proves
- The Lua script's check-and-decrement is atomic under 1,000 concurrent VUs
- No oversells: exactly 100 units sold against 100 units of stock
- No server errors under load
- The reservation + deadline-queue machinery works at load

### What this does NOT prove
- Payment capture (200 means "reserved", not "paid")
- Durable order persistence (Day 6 — Kafka writes orders to Postgres)
- Idempotency under retry (Day 5 — same key twice must yield one sale)
- Multi-node Redis or Redis failover
- Read-path behavior under the same load (catalog caching is tested separately)

## Idempotency service unit tests (sub-task 5A)

IdempotencyServiceTest:
1. firstAcquireSucceedsSecondReturnsInFlight
   - Two acquires with the same key and fingerprint: ACQUIRED then IN_FLIGHT
2. afterStoreResultSecondAcquireReturnsCachedResponse
   - acquire -> storeResult -> acquire: ACQUIRED then CACHED, response matches
3. mismatchedFingerprintThrows
   - acquire(k, "1:1") then acquire(k, "2:1") -> IdempotencyKeyMismatchException

## Idempotency test script (sub-task 5C)

    ./scripts/test-idempotency.sh

Runs seven scenarios (header required, first request, replay, different
key, same-key-different-body, sold-out, sold-out replay) with 21 assertions.
Exits 0 on success, 1 on failure. Requires the stack up and the app running.

## Idempotency under load (sub-task 5D)

### Setup
  POST /admin/stock/1/reset?value=500
  -> stock:product:1 = 500
  -> reservation:order:* and idempotency:* cleared

### Run
  docker compose --profile loadtest run --rm -T k6 run /scripts/flash-sale-idempotency.js

### Load shape
  1000 VUs, 1 iteration each, POST /flash-sale/1/checkout
  Each VU uses key = "key-{(vuId - 1) % 500}"
  => 500 unique keys, each used exactly twice

### Thresholds (all must pass)
  idempotency_first_requests == 500    (first request per key -> new order)
  idempotency_replays       == 500     (second request per key -> cached)
  idempotency_server_errors == 0
  teardown asserts final stock == 0

### Independent verification (four signals)
1. GET stock:product:1                 -> "0"
2. KEYS 'idempotency:*'   | wc -l      -> 500
3. KEYS 'reservation:order:*' | wc -l  -> 500
4. Distinct orderIds across all cached responses -> 500

Each signal is a different aspect of the same property. All four must
agree. Any disagreement indicates a specific failure mode:
- stock negative -> double decrement (Lua script or reservation broken)
- stock positive -> some requests did not run (idempotency treated them all
  as replays, or the reset leaked from a prior run)
- >500 idempotency keys -> deduplication missed (each request created its own key)
- <500 idempotency keys -> keys overwrote each other (state collision)
- >500 reservations -> double-reservation (idempotency allowed a duplicate)
- <500 distinct orderIds -> cached responses contain duplicates

### What this proves
- Idempotency holds under 1000-way concurrency, not just sequential curl
- Duplicate keys return cached responses, not new orders
- Total stock consumed == total unique intents (500)

### What this does NOT prove
- Cross-node idempotency: single Redis, no cluster
- Idempotency across app restarts: Redis-only store; Day 6's Postgres
  unique constraint closes that gap
- Payment correctness: 200 means reserved, not charged

## OrderEvent consumer (sub-task 6D)

1. Reset stock, empty orders table:
   curl -X POST 'localhost:8080/admin/stock/1/reset?value=100'
   docker compose exec postgres-primary psql -U flashscale -d flashscale \
     -c "DELETE FROM orders;"

2. Checkout with a unique key:
   curl -H "Idempotency-Key: consumer-test-1" \
        -X POST localhost:8080/flash-sale/1/checkout
   -> orderId=ORD-1

3. App log within ~1s:
   "Order persisted: orderId=ORD-1 eventId=..."

4. Postgres:
   SELECT order_id, idempotency_key, status FROM orders;
   -> 1 row: ORD-1 | consumer-test-1 | CREATED

5. Duplicate delivery:
   Publish a message with the same orderId + idempotencyKey manually via
   kafka-console-producer.sh.

   App log:
   "Duplicate OrderEvent ignored: orderId=ORD-1 eventId=manual-dup-1"

   SELECT count(*) FROM orders WHERE order_id = 'ORD-1';
   -> 1 (not 2)

6. Consumer group lag:
   kafka-consumer-groups.sh --describe --group flashscale-order-consumer
   -> LAG = 0 in all partitions

This proves the consumer persists each event exactly once (under
at-least-once delivery) and commits offsets for duplicates.

## Full async pipeline under load (sub-task 6E)

    docker compose --profile loadtest run --rm -T k6 run /scripts/flash-sale-async-orders.js

Shape:
- 500 VUs, 1 iteration each, POST /flash-sale/1/checkout
- Unique Idempotency-Key per VU
- setup clears orders + resets stock to 500
- teardown waits 5s then asserts count == 500

Expected:
- checkout_success == 500
- checkout_sold_out == 0
- checkout_error == 0
- "Final order count in Postgres: 500"
- All thresholds green

Independent verification:
  SELECT count(*) FROM orders;                          -> 500
  KEYS 'reservation:order:*' | wc -l                    -> 500
  GET stock:product:1                                   -> "0"
  kafka-consumer-groups.sh --describe --group ...       -> LAG = 0
  SELECT count(DISTINCT idempotency_key) FROM orders;   -> 500

Negative test (the test can actually fail):
  Stop the app, rerun the k6 test: teardown throws "Expected 500 orders but
  found 0", k6 exits non-zero.

## Durability proof: Redis restart (sub-task 6F)

After 6E (500 orders in Postgres, 500 reservations in Redis):

Before restart:
  SELECT count(*) FROM orders;                    -> 500
  KEYS 'reservation:order:*' | wc -l              -> 500
  GET stock:product:1                             -> "0"

docker compose restart redis

After restart:
  KEYS 'reservation:order:*' | wc -l              -> 0
  GET stock:product:1                             -> (nil)
  KEYS 'idempotency:*' | wc -l                    -> 0

  SELECT count(*) FROM orders;                    -> 500  (STILL THERE)

Conclusion: orders survive Redis failure; ephemeral coordination state does
not. This is the durability split: Redis for speed, Postgres for durability.

## Rate limiter Lua script (sub-task 8A)

1. Copy script: docker cp src/main/resources/lua/rate_limit.lua flashscale-redis:/tmp/
2. First request (bucket full):
   EVAL ... 1 rate:client:test1 10 1 <now_ms>
   -> {1, 0, 9}  (allowed, wait=0, remaining=9)
3. Fire 10 more rapidly:
   -> first 9 return {1, 0, N}, 10th returns {0, wait_ms, 0}
4. Wait 2s, one more:
   -> {1, 0, 1}  (refilled)
5. TTL check:
   redis-cli TTL rate:client:test1  -> positive (~70s)

## Circuit breaker + local fallback (sub-task 8C)

1. Redis up:
   for i in 1..12 with X-Client-Id=A -> 10 x 200, 2 x 429

2. docker compose stop redis

3. Redis down:
   for i in 1..12 with X-Client-Id=B -> 10 x 200, 2 x 429 (local fallback)
   App log: "RateLimit circuit breaker: CLOSED -> OPEN"
   App log: "Rate limit using LOCAL fallback ..."

4. docker compose start redis

5. Wait 30s (circuit breaker waitDurationInOpenState)

6. Verify recovery:
   App log: "OPEN -> HALF_OPEN", then "HALF_OPEN -> CLOSED"
   for i in 1..12 with X-Client-Id=C -> 10 x 200, 2 x 429 (global resumed)
