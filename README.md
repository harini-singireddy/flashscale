# FlashScale

**Proven under load**: 1,000 concurrent checkouts against 100 items →
exactly 100 succeed, 900 sold out, 0 server errors, final stock 0.
See [docs/testing.md](docs/testing.md#flash-sale-concurrency-proof-sub-task-4e).

A high-throughput e-commerce core with a read-heavy catalog and write-contention
flash-sale checkout, built to prove what breaks under traffic and how to fix it.

Stack: Spring Boot 3.5, Java 21, PostgreSQL 16, Redis 7, Kafka, k6, Prometheus/Grafana

## Status

| Area | State |
|---|---|
| Project skeleton | done |
| Docker Compose (PG + Redis) | done |
| Catalog + Redis cache-aside | done |
| Read-replica routing + lag proof + lag demo + fallback | done |
| Flash-sale atomic stock + reservation TTL + sweeper | done |
|Idempotency (Idempotency-Key + Redis SET NX) | done |
| Kafka async orders + DLT | done (one-script proof: valid / DLT / dedup / DB-constraint / post-failure) |
| Rate limiting + fallback | pending |
| Observability (Prom/Grafana) | pending |
| k6 proof: 1000 req / 100 items | pending |

## Run

    docker compose up -d
    ./mvnw spring-boot:run

## Docs

- Architecture: docs/architecture.md
- Testing proofs: docs/testing.md
- Design decisions (ADRs): docs/decisions/
- Topics explained: docs/topics/

## Reproducible tests

- Idempotency: `./scripts/test-idempotency.sh` (see [scripts/README.md](scripts/README.md))

**Retry-safe under load**: 1,000 concurrent checkouts with 500
unique Idempotency-Keys → exactly 500 sales, 500 cached replays, 0 server
errors, final stock 0. See [docs/testing.md](docs/testing.md#idempotency-under-load-sub-task-5d).
