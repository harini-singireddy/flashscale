# Distributed rate limiting

## What it is (plain language)
A rate limiter rejects requests when a client exceeds a limit. The client
gets HTTP 429 Too Many Requests with a Retry-After header telling it when
to try again.

## Why it matters at scale
One abusive client (a buggy retry loop, a scraper, a malicious actor) can
consume all server resources and starve every other user. Rate limiting is
the doorman: it decides per-request whether there is room, before the
request reaches the database or the business logic.

## Algorithm: token bucket
- A bucket holds up to `capacity` tokens.
- Tokens refill at `refill_rate` per second.
- Each request consumes one token.
- If no token is available, the request is rejected with 429.

Token bucket allows short bursts (up to capacity) while enforcing an average
rate over time. This is the standard algorithm used by AWS API Gateway,
Nginx, and Envoy.

## How it is implemented in FlashScale (sub-task 8A)
- Lua script: src/main/resources/lua/rate_limit.lua
- Key: rate:client:{clientId}, a Redis hash with `tokens` and `last_refill`
- Capacity: 10, refill_rate: 1 token/second
- TTL: capacity/refill_rate + 60s, so idle buckets expire
- Returns {allowed, retry_after_ms, remaining_tokens}

## Why Lua
Redis executes a Lua script atomically. The read-refill-check-consume-write
sequence cannot be interleaved by another request, so two concurrent
requests cannot both see "1 token left" and both consume it.

## How to verify (redis-cli EVAL)
  docker cp src/main/resources/lua/rate_limit.lua flashscale-redis:/tmp/
  docker compose exec redis sh -c \
    'redis-cli EVAL "$(cat /tmp/rate_limit.lua)" 1 rate:client:test1 10 1 '"$(date +%s%3N)"'
  # -> {1, 0, 9}  (allowed, wait=0, remaining=9)

Fire 10 more, the last one returns {0, <wait_ms>, 0}. Wait 2s, one more
returns {1, 0, 1}.

## Trade-offs / what I would change in production
- Capacity 10 / refill 1/s is a demo configuration. Production would tune
  per endpoint (login: 5/min, catalog: 100/s) and per user tier.
- Redis is a single point of failure for global rate limiting. Sub-task 8C
  adds a local fallback for when Redis is down.
- The key includes the client ID from a header. In production, the client
  ID comes from an authenticated principal or a verified API key, not a
  header the client can spoof.
- The token bucket allows bursts up to capacity. For endpoints where bursts
  are unacceptable, use a sliding window instead.

## Interview talking points
- "I use a Redis Lua token bucket because the check-and-consume must be
  atomic. Two concurrent requests cannot both consume the last token."
- "The bucket allows bursts up to capacity while enforcing an average rate —
  that is the right behavior for most APIs."
- "The TTL prevents a memory leak: every client that ever hits the API
  leaves a bucket, and without expiry Redis would grow unbounded."

## Resilience4j fallback (sub-task 8C)

### The problem with fail-open
The original filter failed open when Redis errored: log a warning, let the
request through. During a Redis outage, that means unlimited traffic. The
rate limit becomes zero at exactly the moment you need it most.

### The fix: circuit breaker + local fallback
- Circuit breaker wraps the Redis call
- CLOSED (healthy): calls Redis normally
- OPEN (failure rate > 50% over 10 calls): stops calling Redis for 30s,
  goes straight to the local fallback
- HALF_OPEN (after 30s): lets 2 requests through; if they succeed, CLOSED;
  if they fail, back to OPEN

### Why the circuit breaker, not just a try/catch
Without it, every request during a Redis outage pays the full connection
timeout (2-5s). 1,000 concurrent requests = 1,000 threads blocked for
seconds each. The thread pool exhausts, and the API goes down for a
different reason. The circuit breaker stops calling Redis after a few
failures, so subsequent requests hit the fallback in microseconds.

### The local fallback
LocalRateLimiter is a per-instance ConcurrentHashMap<String, Bucket>.
Each client gets a local token bucket with the same capacity and refill
rate. When the breaker is OPEN, the filter calls this instead of Redis.

Trade-off: the limit becomes per-instance, not global. With 3 app
instances, a client can fire 3 × capacity requests before being limited
across all instances. Less accurate than the global Redis limiter, but
much better than unlimited.

### The state machine
  Redis healthy         -> CLOSED        -> global limiter (accurate)
  Redis fails N times   -> OPEN          -> local fallback (per-instance)
  After 30s             -> HALF_OPEN     -> trial with Redis
  Trial succeeds        -> CLOSED        -> global limiter resumed
  Trial fails           -> OPEN          -> local fallback continues

### How to verify
  1. With Redis up: 12 requests -> 10 x 200, 2 x 429 (global)
  2. docker compose stop redis
  3. 12 requests with fresh client -> 10 x 200, 2 x 429 (local fallback)
     App log: "RateLimit circuit breaker: CLOSED -> OPEN"
     App log: "Rate limit using LOCAL fallback ..."
  4. docker compose start redis
  5. Wait 30s; fire requests
     App log: "OPEN -> HALF_OPEN", then "HALF_OPEN -> CLOSED"
  6. 12 requests -> 10 x 200, 2 x 429 (global limiter resumed)

### Interview talking points
- "A circuit breaker prevents a Redis outage from cascading into thread
  starvation."
- "The local fallback trades accuracy for availability: per-instance
  limits instead of global, but the API keeps rate-limiting."
- "The state transition logs are the operational visibility: CLOSED,
  OPEN, HALF_OPEN are all logged, so you can see the recovery in real time."
