# Idempotency for checkout

## What it is (plain language)
Idempotency means: making the same request twice produces the same result,
without side effects. For a checkout, a retry must not double-decrement
stock or create a second order.

## Why it matters at scale
Real clients retry. Networks blip, browsers time out, mobile apps retry on
error. Without idempotency, every retry is a new purchase, and the buyer
gets charged twice (or the stock goes short). The visible symptom is a
customer complaint; the invisible one is inventory corruption.

## How it is implemented in FlashScale (sub-task 5A)
- The client sends an `Idempotency-Key` header with each checkout.
- IdempotencyService.acquire(key, fingerprint) uses Redis SET NX:
    - Key absent: sets it to __IN_PROGRESS__:<fingerprint> with 5-min TTL,
      returns ACQUIRED (caller runs the checkout)
    - Key exists with __IN_PROGRESS__ and same fingerprint: returns
      IN_FLIGHT (caller returns 409 RETRY_LATER)
    - Key exists with a stored response: returns CACHED (caller returns
      the cached response byte-for-byte)
- After the checkout finishes, storeResult(key, responseJson) overwrites
  the IN_PROGRESS marker with the JSON response and a 24-hour TTL.
- A fingerprint mismatch (same key, different body) throws
  IdempotencyKeyMismatchException (422). This is a client bug, not a retry.

## Why two phases (IN_PROGRESS, then the result)
1. Concurrent duplicates: two identical requests arriving at the same time
   must not both run the checkout. SET NX lets exactly one win; the other
   sees IN_PROGRESS and returns 409.
2. Crash safety: a crash between SET NX and storeResult leaves the key in
   IN_PROGRESS until the 5-min TTL expires. The client gets 409s for up to
   5 minutes; that is the trade-off for not double-charging.

## Why the client matters
The client MUST generate the key once per purchase intent, not per HTTP
attempt. Retries of the same intent reuse the same key. A new purchase gets
a new key. If the client generates a new key on every retry, the server
correctly treats each as a separate purchase. Idempotency cannot save a
broken client.

## Trade-offs / what I would change in production
- Redis-only store: if Redis loses the idempotency keys, a late retry could
  double-sell. Day 6 writes a unique idempotency_key column in Postgres
  (orders table) so the DB is the final arbiter.
- IN_PROGRESS stuck for 5 minutes: a crashed request holds the key. A
  cleaner design uses an out-of-band sweeper, but the 5-min window is
  acceptable.
- 24h TTL: longer uses more memory; shorter lets old retries through as new
  requests. 24h matches Stripe's default.
- Server cannot verify the key is globally unique. Two users with the same
  key collide. Mitigation: UUIDv4 keys, or namespace by userId.

## Interview talking points
- "The client generates one key per purchase intent; retries reuse it."
- "The server uses SET NX to claim the key atomically; the second request
  either gets a cached response or a 409 RETRY_LATER."
- "Cached errors matter too: a sold-out retry must return 409 SOLD_OUT,
  not a fresh checkout attempt."
- "The 5-minute IN_PROGRESS window is a deliberate trade-off: fail loud
  rather than double-charge."
