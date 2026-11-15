# ADR 0000 — Local stack: Postgres 16 + Redis 7-alpine

Status: Accepted

## Context
We need a reproducible local environment for a service that exercises caching,
read replicas, and flash-sale write contention. Services must be startable,
stoppable, and resettable from the terminal without touching the host.

## Decision
- Postgres 16 (current stable; streaming replication built-in for the read-replica task)
- Redis 7-alpine (small image; Lua/script support is standard)
- Single docker-compose.yml, named volume for Postgres data, no persistence for Redis
- Healthchecks on both services

## Consequences
- One-command setup; state resets in seconds
- Version-pinned, so it is reproducible across machines
- Simulating failures (docker stop flashscale-redis) is trivial
- No persistence for Redis means cache is lost on restart (acceptable by design)
- Local only; CI will later reuse the same file with an override
