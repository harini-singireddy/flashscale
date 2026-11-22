# FlashScale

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
| Flash-sale atomic stock + reservation TTL + sweeper | in progress — 4A–4D-iii done |
| Idempotency | pending |
| Kafka async orders + DLT | pending |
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
