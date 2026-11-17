# ADR 0004 - Fall back to primary when replica is unhealthy

Status: Accepted

## Context
If reads are routed to a replica that is down, every read fails. This turns a
failure of redundant capacity into an API outage. We need a degradation mode
that prioritizes availability over read offload.

## Decision
- ReplicaHealthCheck polls the replica every 5s with a 2s statement timeout,
  caches the result, and exposes it via /actuator/health.
- RoutingDataSource falls back to PRIMARY if a REPLICA read is requested
  while the replica is unhealthy.
- A CommandLineRunner wires the health check into the routing data source
  after both are constructed.

## Consequences
+ Replica failure does not become an API outage
+ Health state is visible on /actuator/health (usable by Prometheus later)
+ Statement timeout prevents a hung replica from blocking the scheduler
+ WARN on transition (unhealthy and recovery) gives an audit trail in logs
- During fallback, the primary absorbs read + write load; capacity risk
- Up to 5s of reads may fail after a replica dies, before the next probe
- Replica come-back requires one probe interval to be re-routed; up to 5s
  of reads still go to primary after the replica has recovered
