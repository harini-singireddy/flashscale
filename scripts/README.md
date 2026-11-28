# Test scripts

## test-idempotency.sh

Repeatable end-to-end test for the `Idempotency-Key` behavior on
`POST /flash-sale/{id}/checkout`.

### Prerequisites
- `docker compose up -d` (postgres, replica, redis all healthy)
- Spring Boot app running on `http://localhost:8080`

### Run
    ./scripts/test-idempotency.sh

Optional: override the base URL with `BASE_URL`:
    BASE_URL=http://other-host:8080 ./scripts/test-idempotency.sh

### What it tests
| # | Scenario | Expected |
|---|---|---|
| 1 | Missing header | 400 IDEMPOTENCY_KEY_REQUIRED |
| 2 | First request with key K | 200, orderId=ORD-1, stock 99 |
| 3 | Replay with key K | 200, same ORD-1, Idempotent-Replay: true, stock 99 |
| 4 | Different key K2 | 200, different ORD-2, stock 98 |
| 5 | Key K with qty=2 | 422 IDEMPOTENCY_KEY_MISMATCH, stock 98 |
| 6 | Drain to 0, next request | 409 SOLD_OUT |
| 7 | Replay of the sold-out key | 409 SOLD_OUT, Idempotent-Replay: true |

### Exit code
- `0` — all assertions passed
- `1` — one or more assertions failed; the failing tests are listed

### Notes
- Each scenario resets stock to 100 via `POST /admin/stock/1/reset`, so
  state does not leak between scenarios.
- The script uses `docker compose exec -T redis` to verify the stock
  counter directly, so it needs to run from the repo root.
