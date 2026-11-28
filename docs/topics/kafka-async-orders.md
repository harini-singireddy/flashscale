
## The consumer (sub-task 6D)

OrderEventConsumer is a @KafkaListener on orders.created, group
flashscale-order-consumer. It maps OrderEvent -> Order and saves to Postgres.

### Why the consumer is idempotent by construction
Kafka's at-least-once delivery means the same event may arrive twice. The
consumer handles this with a try/catch around the save:

- save() succeeds -> log "Order persisted"
- save() throws DataIntegrityViolationException (unique constraint on
  order_id or idempotency_key) -> log "Duplicate OrderEvent ignored",
  method returns normally, offset commits

Any OTHER exception (DB down, NPE, deserialization) is deliberately NOT
caught: the transaction rolls back, the offset is not committed, and Kafka
redelivers. This gives at-least-once processing for real failures, while
silently accepting duplicate deliveries.

### Why catch only DataIntegrityViolationException
Only the unique constraint violation is a known, expected failure. Every
other exception is a real problem — possibly transient (DB outage) or
permanent (malformed event). Catching everything would silently drop data.
Day 7 adds DefaultErrorHandler with retry and a DLT for permanent failures.

### Why not "check first, then insert"
    if (orders.existsByOrderId(event.orderId())) return;
    orders.save(...);

That pattern has a race window: between existsBy and save, a concurrent
consumer (or a rebalance that re-assigns partitions) could also pass the
check. The database constraint is the only race-free deduplicator.

### The consumer's transaction boundary
@Transactional on the listener method wraps the save. On a duplicate, the
transaction rolls back (expected), the listener returns normally, and Spring
Kafka commits the offset. On a real failure, the transaction rolls back and
the exception propagates, so Spring Kafka does NOT commit — the event will
be redelivered.

### Known gap: unbounded retries on real failures
If the consumer encounters a permanent failure (e.g., a malformed event),
the exception propagates, the offset is not committed, and Kafka redelivers
forever. This blocks the partition. Day 7 replaces the default handler with
DefaultErrorHandler (retry N times with exponential backoff) and routes
exhausted retries to orders.created.DLT so the partition can move on.

### Proof
1. One checkout -> consumer log "Order persisted" -> SELECT shows 1 row
2. Manually produce the same event -> consumer log
   "Duplicate OrderEvent ignored" -> SELECT still shows 1 row
3. Consumer group LAG = 0 in all partitions (offsets committed)

## Interview talking points
- "The consumer is idempotent because of the unique constraint on
  idempotency_key, not because of an existsBy check. The DB is the final
  arbiter; existsBy has a race window."
- "I catch only DataIntegrityViolationException. Everything else propagates
  so the offset is not committed and the event is redelivered. Day 7's
  DefaultErrorHandler bounds those retries and adds a DLT."
- "The consumer group lag shows whether it is caught up. Non-zero lag means
  the consumer is stuck retrying something — the app log will show what."

## Full-pipeline load proof (sub-task 6E)

loadtest/flash-sale-async-orders.js fires 500 concurrent checkouts through
the full pipeline:

    HTTP /checkout -> Redis reservation -> Kafka publish -> consumer -> Postgres INSERT

The test asserts:
- checkout_success == 500 (all 500 unique keys succeeded)
- checkout_sold_out == 0 (stock was sufficient)
- checkout_error == 0 (no 500s, no timeouts)
- Final count in Postgres == 500 (every event was consumed and inserted)

### Determinism
- setup() clears the orders table and resets stock to 500. No state from a
  previous run affects the count.
- Each VU uses a unique Idempotency-Key ("async-test-{vuId}"), so every
  request is a first request, not a replay.
- teardown() waits 5 seconds before querying the count. The consumer is
  asynchronous; 5s is generous for 500 events (it typically drains in <1s).

### What this proves
- The Kafka producer handles 500 concurrent publishes without loss
- The consumer keeps up: it drains the 500 events within 5s
- The unique constraint on idempotency_key works under concurrent inserts
  (no duplicate rows)
- The HTTP path stays fast (p95 < 100ms): the fire-and-forget publish really
  is fire-and-forget

### What this does NOT prove
- Kafka broker failure handling: single broker, replication-factor=1, no
  failover
- Consumer retries on transient failures: the consumer catches
  DataIntegrityViolationException (duplicates) but other exceptions
  propagate infinitely (Day 7 adds bounded retry + DLT)
- Multi-instance producer/consumer: single app, single consumer group member
- Exactly-once semantics: Kafka is at-least-once; dedup is the DB
  constraint, not a transactional guarantee

### The negative test
Stop the app (which stops the consumer), run the k6 test, and teardown will
fail with "Expected 500 orders but found 0". That proves the test actually
catches missing rows — a test that can only pass is not a test.

## Interview talking points
- "The k6 test fires 500 concurrent checkouts through HTTP, Redis, Kafka,
  and Postgres, and asserts exactly 500 rows in Postgres. HTTP latency
  stayed in the low milliseconds because the publish is fire-and-forget."
- "The test would fail if the consumer were down — I proved this by stopping
  the app and re-running. A green test that can't fail is meaningless."
- "The consumer lag metric is 0 after the test: the consumer caught up and
  committed all offsets."

## Durability proof: Redis restart (sub-task 6F)

### What this proves
Orders live in Postgres, not Redis. Restarting Redis loses ephemeral
coordination state (reservations, stock counters, idempotency keys) but
does NOT lose the durable business record (orders).

### The test
1. Load 500 orders via k6 (sub-task 6E)
2. Record before-state: 500 orders in Postgres, 500 reservations in Redis,
   stock = 0, 500 idempotency keys
3. docker compose restart redis
4. After restart: Redis has 0 reservations, nil stock, 0 idempotency keys
5. Postgres still has 500 orders, all rows intact

### Why this works
- Orders were written to Postgres by the consumer BEFORE the Redis restart
- Kafka retained the events (no need to replay)
- Redis held only coordination state (reservations, counters, idempotency)
- Postgres holds the durable business record

### Trade-offs
- **Reservations lost on Redis failure**: a buyer mid-window loses their
  reservation, must retry with a new one (new stock decrement).
  Mitigation: persist reservations to Postgres on creation (future).
- **Idempotency keys lost**: a client retry after Redis restart would create
  a second checkout; the DB unique constraint on idempotency_key catches it
  and the consumer treats it as a duplicate (no second row).
  The DB constraint is the final safety net even when Redis forgets.
- **Stock counters lost**: re-seeded from products.stock on app restart.
  Acceptable because the DB is the source of truth for "starting stock".

### The one-line summary
Redis can fail without losing orders, because orders were never in Redis
to begin with. That's the whole point of putting the durable record in
Postgres and the coordination state in Redis.

## Interview talking points
- "I proved durability by restarting Redis after a full load test. Postgres
  had 500 orders before and after; Redis lost all reservations and stock."
- "The trade-off: ephemeral state is lost, durable state survives. That's
  exactly the split I designed for."
- "If a client retries after Redis restart, the DB unique constraint on
  idempotency_key catches the duplicate — the DB is the final safety net,
  not Redis."
