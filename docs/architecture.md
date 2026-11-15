# Architecture

Status: growing, updated as components are added.

## Components

| Component | Role |
|---|---|
| Spring Boot app | HTTP API, business logic |
| PostgreSQL 16 | primary datastore |
| Redis 7 | cache + (later) stock counters, idempotency keys, rate limit buckets |
| Kafka | async order persistence (later) |
| Prometheus + Grafana | metrics + dashboards (later) |

## Data flow (current)

Client -> GET /products/{id} -> Spring Cache (Redis)
                                 |- hit  -> return
                                 |- miss -> DB -> populate cache -> return
