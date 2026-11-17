# ADR 0003 - Demonstrate replica lag via recovery_min_apply_delay

Status: Accepted

## Context
Async streaming replication means reads on the replica can be slightly stale
relative to the primary. We need a reproducible demonstration for docs and
interviews, without asserting "lag exists" without evidence.

## Decision
Set recovery_min_apply_delay=3000ms on the replica, and demonstrate lag using
plain psql queries (write on primary, read immediately on replica, sleep,
read again). No application code change.

## Consequences
+ Lag is observable and reproducible; the demo is 4 shell commands
+ Shows understanding that recovery_min_apply_delay is a replica-side setting
- 3s delay is artificial; docs explicitly say it is NOT a production setting
- Real-world alternative (measure pg_wal_lsn_diff) is documented for prod
