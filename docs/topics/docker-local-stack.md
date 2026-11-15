# Local stack: Docker Compose with PostgreSQL 16 + Redis 7

## What it is (plain language)
A single `docker-compose.yml` that boots the two backing services the app needs
for local development: PostgreSQL (relational store) and Redis (in-memory cache).
Both run in containers, so nothing is installed on the host.

## Why it matters at scale
Distributed systems behavior (cache misses, replica lag, downtime) can only be
tested reliably if the environment is reproducible and disposable. Docker
gives us that: `docker compose down -v && up -d` resets state in seconds. This
also makes "simulate Redis being down" a one-liner later
(`docker stop flashscale-redis`) — critical for testing resilience fallbacks.

## How it's implemented in FlashScale
- File: `docker-compose.yml`
- Postgres: `postgres:16`, creds `flashscale/flashscale/flashscale`, port 5432, named volume `pgdata`
- Redis: `redis:7-alpine`, port 6379, no persistence (cache only)
- Both services define `healthcheck`
- App config: `src/main/resources/application.yml` (`spring.datasource`, `spring.data.redis`)

## How to verify
Run these in a terminal:

    docker compose up -d
    docker compose ps
    docker exec flashscale-redis redis-cli ping
    docker exec flashscale-postgres psql -U flashscale -d flashscale -c "select 1;"

(Indented four spaces = code block in Markdown. No fences, no nesting problems.)

## Trade-offs / what I'd change in production
- Pinned versions (`postgres:16`, `redis:7-alpine`) — reproducible; bump intentionally.
- Alpine Redis — ~30 MB vs ~110 MB, no functional difference for our use.
- No Redis persistence — cache is disposable; AOF turned on only if Redis holds business state.
- No secrets management — production uses env from a secrets store.
- No `depends_on: service_healthy` — add when the app itself is containerized.

## Interview talking points
- "Environment is disposable — I can simulate Redis down or replica lag without touching the host."
- "Healthchecks let the app wait for real readiness, not just port-open."
- "Cache is disposable, so Redis has no persistence; persistence matters only when Redis holds business state."
