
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
