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
