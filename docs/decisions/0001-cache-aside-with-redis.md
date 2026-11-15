# ADR 0001 - Cache-aside with Redis for catalog reads

Status: Accepted

## Context
Catalog GET traffic dominates. Hot products would otherwise hit Postgres on
every request, which does not scale and inflates p99 latency.

## Decision
Use Spring Cache abstraction backed by Redis:
- @Cacheable on getProduct (key = id)
- @CacheEvict on updatePrice (key = id)
- Default TTL 60 seconds
- JSON value serializer: GenericJacksonJsonRedisSerializer (Boot 4 / Jackson 3)
  with enableDefaultTyping(...) and a BasicPolymorphicTypeValidator so
  serialized values carry their concrete type and round-trip back to Product

## Consequences
- Positive: second and later requests never touch the DB
- Positive: JSON entries are inspectable via redis-cli and upgrade-safe
- Positive: TTL bounds staleness even if eviction fails
- Positive: validator scopes which classes Jackson may instantiate from the
  cache, closing the deserialization-RCE vector
- Negative: brief window of stale reads after a price change (up to TTL)
- Negative: possible stampede on a hot key after eviction; future fix is
  single-flight or refresh-ahead
- Negative: any change to the serializer requires FLUSHDB, because old-format
  entries cannot be deserialized by the new configuration
- Negative: validator allowlist must be widened for JDK types (BigDecimal,
  LocalDate, UUID) or replaced with a per-cache typed serializer
