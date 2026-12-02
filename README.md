# FlashScale

A high-throughput e-commerce backend designed to demonstrate how systems behave under heavy traffic, database contention, and infrastructure failures.

FlashScale has two primary workloads:

- **Read-heavy product catalog:** Optimized using Redis caching and PostgreSQL read replicas.
- **Write-contention flash-sale checkout:** Built with atomic stock reservations, idempotency, and asynchronous order processing.

## Tech Stack

| Technology | Purpose |
|---|---|
| Java 21 | Backend language |
| Spring Boot 3.5 | Application framework |
| PostgreSQL 16 | Primary database and streaming replica |
| Redis 7 | Caching, stock management, and rate limiting |
| Kafka 4 (KRaft) | Asynchronous event processing |
| Prometheus | Metrics collection |
| Grafana | Metrics visualization |
| k6 | Load testing |

---

## Proven Under Load

Every major capability includes a reproducible test.

| Feature | Test | Result |
|---|---|---|
| **Catalog cache-aside** | `loadtest/catalog.js` | ~1,000 requests → 1 DB query |
| **Read replica routing** | `GET /products/{id}/slow` | 2-second `pg_sleep` executes on replica |
| **Replica lag** | `recovery_min_apply_delay=3s` | Replica shows old value for 3 seconds, then catches up |
| **Replica-down fallback** | `docker compose stop postgres-replica` | Reads fall back to primary within 5 seconds |
| **Flash-sale atomicity** | `loadtest/flash-sale.js` | 1,000 concurrent requests / 100 units → exactly 100 sold |
| **Idempotency** | `loadtest/flash-sale-idempotency.js` | 1,000 requests / 500 unique keys → 500 sales, 500 replays |
| **Kafka async orders** | `loadtest/flash-sale-async-orders.js` | 500 checkouts → 500 PostgreSQL rows, consumer lag 0 |
| **Consumer resilience** | `scripts/test-consumer-resilience.sh` | Valid messages, DLT, Redis dedup, DB constraints, and recovery pass |
| **Redis durability** | `scripts/test-redis-durability.sh` | Redis destroyed → 500 orders survive in PostgreSQL |
| **Rate limiting** | `scripts/test-rate-limit.sh` | Global Redis limiter, local fallback, automatic recovery |
| **Observability** | Grafana dashboard | Live cache, checkout, sold-out, and rate-limit metrics |
| **Full system** | `loadtest/flashscale-full.js` | One test, four phases, three-layer consistency |

---

## Architecture & Key Design Decisions

### 1. Cache-Aside with Redis

Optimizes read-heavy catalog operations by reducing unnecessary database queries.

- Spring Cache `@Cacheable` for product reads.
- `@CacheEvict` for cache invalidation after price changes.
- 60-second TTL as a safety mechanism.
- JSON serialization for easy inspection.
- Cache hits bypass PostgreSQL entirely, including the read replica.

**Result:** Approximately 1,000 catalog requests can be served with just one database query in the demonstrated load test.

### 2. PostgreSQL Read Replica Routing

Separates read and write workloads using PostgreSQL streaming replication.

- `AbstractRoutingDataSource` routes `@Transactional(readOnly = true)` operations to the replica.
- Write operations always use the primary database.
- Replica lag is demonstrated using a 3-second apply delay.
- Unhealthy replicas trigger automatic fallback to the primary.
- Health checks run every 5 seconds.

**Trade-off:** Availability is prioritized over read freshness when the replica becomes unavailable.

### 3. Atomic Flash-Sale Stock Management

Redis manages flash-sale stock reservations using atomic Lua scripts.

- Stock is maintained using `stock:product:{id}`.
- Lua scripts perform atomic stock validation and decrement operations.
- Prevents overselling under concurrent requests.
- Reservations expire after 5 minutes.
- A sweeper releases stock from abandoned reservations.
- A Redis sorted-set deadline queue tracks reservation expiration independently of reservation-key TTL.

**Result:** 1,000 concurrent requests competing for 100 units produce exactly 100 successful sales and zero oversells.

### 4. Idempotency

Prevents duplicate purchases when clients retry requests.

Clients provide an `Idempotency-Key` HTTP header.

**Request lifecycle:**

1. First request creates an idempotency sentinel using Redis `SET NX`.
2. The request is processed.
3. The response is cached for 24 hours.
4. Duplicate requests receive the previously cached response.
5. Requests still being processed return `409 RETRY_LATER`.
6. Fingerprint validation prevents reuse of the same key with a different request body.

**Result:** 1,000 requests with 500 unique keys produce exactly 500 sales and 500 replays.

### 5. Kafka Asynchronous Order Processing

Separates checkout acceptance from order persistence.

- Checkout publishes an `OrderEvent` to Kafka.
- The API returns immediately after publishing.
- Kafka consumers persist orders into PostgreSQL.
- A unique database constraint on `idempotency_key` prevents duplicate order records.
- Dead Letter Topics (DLT) capture poison messages.
- Exponential backoff handles transient processing failures.
- Event-level deduplication uses Redis `SET NX processed:event:{eventId}`.
- Event deduplication keys have a 7-day TTL.

**Result:** 500 checkouts produce 500 persisted PostgreSQL orders with zero consumer lag after processing completes.

### 6. Distributed Rate Limiting

Protects the application from excessive traffic.

- Redis Lua-based token bucket algorithm.
- Implemented at the servlet filter level, before Spring MVC.
- Resilience4j circuit breaker detects Redis failures.
- Falls back to a local in-memory limiter when Redis is unavailable.
- Automatically recovers when Redis becomes healthy.

**Failure-handling trade-offs:**

| Strategy | Behavior |
|---|---|
| Redis limiter | Globally coordinated rate limits |
| Local fallback | Per-instance rate limits |
| Fail-open | Requests continue without limiting |
| Fail-closed | Requests are rejected with HTTP 503 |

FlashScale uses local fallback to maintain protection during Redis outages, accepting reduced accuracy across instances.

### 7. Observability with Prometheus and Grafana

Tracks application behavior through Micrometer metrics.

Five business metrics:

- Cache hits
- Cache misses
- Checkout success
- Checkout sold-out
- Rate-limit rejections

**Monitoring pipeline:**

1. Spring Boot records metrics using Micrometer.
2. `/actuator/prometheus` exposes metrics.
3. Prometheus scrapes metrics every 5 seconds.
4. Grafana visualizes real-time application behavior.

The Grafana dashboard helps identify cache efficiency, checkout performance, and rate-limiting behavior.

---

## Quick Start

### Prerequisites

Install the following:

- Java 21
- Docker and Docker Compose
- k6 (optional if using Docker-based k6 execution)

### 1. Clone the Repository

```bash
git clone <repository-url>
cd FlashScale