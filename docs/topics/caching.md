# Caching: cache-aside with Redis for catalog reads

## What it is (plain language)
On every read, check Redis first. If the value is there (a hit), return it
without touching the database. If it is missing (a miss), read from the
database, write the result into Redis, and return it. Any write that changes
the value deletes it from Redis so the next read re-populates fresh.

## Why it matters at scale
The database is the slowest and least horizontally-scalable part of most
systems. A hot product page can be read thousands of times per second; without
a cache, every one of those becomes a database round-trip. Caching offloads
the read path and drops p99 latency from tens of milliseconds to sub-millisecond.

## How it is implemented in FlashScale
- Code: src/main/java/com/flashscale/catalog/ProductService.java
  - @Cacheable(value = "products", key = "#id") on getProduct
  - @CacheEvict(value = "products", key = "#id") on updatePrice
- Config: src/main/resources/application.yml sets spring.cache.redis.time-to-live=60000
- Serializer: src/main/java/com/flashscale/config/CacheConfig.java uses JSON values
  so entries are inspectable with redis-cli and safe across upgrades
- Key format in Redis: products::1

## How to verify
- First GET produces a log line ">>> DB QUERY for product 1"
- Second GET produces no log line (cache hit)
- k6 with 10 VUs for 10s still shows only one DB query in the log
- redis-cli KEYS 'products::*' shows products::1 with TTL close to 60
- PUT /products/1/price evicts the key; next GET logs DB QUERY again

## Trade-offs / what I would change in production
- Stale reads: eviction on write bounds staleness only up to the TTL (60s).
  If read consistency matters, lower the TTL or use write-through for those keys.
- Cache stampede: if a hot key expires, many concurrent misses can hit the DB
  simultaneously. Mitigation later: request coalescing (single-flight) or
  refresh-ahead.
- Thundering herd on eviction: same issue after a price change. Consider jitter.
- Cache penetration: repeated requests for a non-existent id bypass the cache
  every time. Mitigation: cache a null sentinel or a short negative cache.

## Interview talking points
- "Cache-aside is simple and safe: application controls the cache, no dual-write
  ordering problem."
- "Eviction on write keeps staleness bounded by the TTL, and the TTL protects
  against a failed evict."
- "I configured JSON serialization, so I can inspect cache entries with
  redis-cli, and the format survives Spring upgrades."
- "The next thing I would add is single-flight to prevent a stampede on a hot key."

## Spring Boot 4 / Jackson 3 serializer notes

Boot 4 ships Jackson 3 (tools.jackson.*) and replaces the deprecated
GenericJackson2JsonRedisSerializer with GenericJacksonJsonRedisSerializer.
Two differences bit us:

1. Default typing is off by default. Unlike the Jackson 2 version, the new
   serializer does not write a @class field unless you call
   enableDefaultTyping(...). Without it, cache hits deserialize to
   LinkedHashMap and throw ClassCastException.

2. Default typing needs a PolymorphicTypeValidator. Jackson requires an
   explicit allowlist of classes it may instantiate from the @class field —
   this is a security control (the classic deserialization-RCE vector).
   Scoping to com.flashscale. alone is not enough because fields inside
   cached entities include JDK types (java.math.BigDecimal, java.time.*).
   For local development we allow Object.class; production should use a
   curated allowlist or a per-cache typed serializer.

Operational rule: after changing the cache serializer, run FLUSHDB — old
entries written in the previous format will fail to deserialize until evicted.

## Alternative: per-cache typed serializer

Instead of the generic serializer with default typing, you can register a
Jackson2JsonRedisSerializer<Product> per cache. It requires no @class field
and no validator, at the cost of one cache manager per cached type. The
generic approach scales better as more entity types are cached; the typed
approach is safer and simpler for a small number of types.
