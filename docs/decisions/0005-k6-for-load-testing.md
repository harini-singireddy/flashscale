# ADR 0005 - Use k6 in a Docker Compose profile for load testing

Status: Accepted

## Context
We need a reproducible concurrency proof: 1,000 checkouts against 100 units
must produce exactly 100 sales, 900 rejections, 0 errors.

## Decision
- Use k6 (JavaScript, single binary, threshold assertions) run via Docker
  Compose under a 'loadtest' profile so it does not start on normal `up`.
- Mount ./loadtest into the k6 container; use host.docker.internal to reach
  the host-running Spring Boot app (Linux: extra_hosts host-gateway).
- Use custom counters (success / sold_out / error) with thresholds rather
  than k6's default http_req_failed, because 409 is a correct outcome and
  should not be counted as a failure.

## Consequences
+ Proof is runnable by anyone who clones the repo, no k6 install required
+ Threshold failures make the test exit non-zero — CI-friendly
+ k6 profile keeps the normal docker compose up unchanged
- Requires app to be running on the host; a fully containerized app would
  let k6 reach it by service name instead of host.docker.internal
- k6's default metrics mislead readers unless custom counters are read
