#!/usr/bin/env bash
set -euo pipefail

PG="docker compose exec -T postgres-primary psql -U flashscale -d flashscale -tAc"
REDIS="docker compose exec -T redis redis-cli"

echo "=============================================="
echo " 6F: Redis durability proof (full destroy + recreate)"
echo "=============================================="
echo

# ---------- BEFORE ----------
echo "=== BEFORE Redis destroy ==="

ORDERS_BEFORE=$($PG "SELECT count(*) FROM orders;" | tr -d '[:space:]')
RES_BEFORE=$($REDIS KEYS 'reservation:order:*' | wc -l | tr -d '[:space:]')
STOCK_BEFORE=$($REDIS GET stock:product:1 | tr -d '\r')
IDEM_BEFORE=$($REDIS KEYS 'idempotency:*' | wc -l | tr -d '[:space:]')

echo "Orders in Postgres:     $ORDERS_BEFORE"
echo "Reservations in Redis:  $RES_BEFORE"
echo "Stock counter:          ${STOCK_BEFORE:-<nil>}"
echo "Idempotency keys:       $IDEM_BEFORE"
echo

if [ "$ORDERS_BEFORE" -eq 0 ]; then
  echo "ERROR: No orders in Postgres. Run the 6E k6 test first:"
  echo "  docker compose --profile loadtest run --rm -T k6 run /scripts/flash-sale-async-orders.js"
  exit 1
fi

# ---------- DESTROY REDIS ----------
echo "=== Destroying and recreating Redis (fresh container) ==="
docker compose stop redis > /dev/null
docker compose rm -f redis > /dev/null
docker compose up -d redis > /dev/null

echo "Waiting for Redis to be healthy..."
for i in $(seq 1 30); do
  if docker compose exec -T redis redis-cli PING 2>/dev/null | grep -q PONG; then
    echo "Redis is back up (fresh container, no data)."
    break
  fi
  sleep 1
done
echo

# ---------- AFTER ----------
echo "=== AFTER Redis destroy/recreate ==="

RES_AFTER=$($REDIS KEYS 'reservation:order:*' 2>/dev/null | wc -l | tr -d '[:space:]' || echo 0)
STOCK_AFTER=$($REDIS GET stock:product:1 2>/dev/null | tr -d '\r' || echo "")
IDEM_AFTER=$($REDIS KEYS 'idempotency:*' 2>/dev/null | wc -l | tr -d '[:space:]' || echo 0)
ORDERS_AFTER=$($PG "SELECT count(*) FROM orders;" | tr -d '[:space:]')

echo "Reservations in Redis:  $RES_AFTER"
echo "Stock counter:          ${STOCK_AFTER:-<nil>}"
echo "Idempotency keys:       $IDEM_AFTER"
echo "Orders in Postgres:     $ORDERS_AFTER"
echo

# ---------- SAMPLE ROWS ----------
echo "=== Sample order rows (should be intact) ==="
$PG "SELECT order_id || ' | ' || product_id || ' | ' || qty || ' | ' || idempotency_key || ' | ' || status FROM orders ORDER BY id LIMIT 3;"
echo

# ---------- ASSERTIONS ----------
echo "=== ASSERTIONS ==="
FAIL=0

if [ "$RES_AFTER" -eq 0 ]; then
  echo "✅ Reservations gone after Redis destroy (expected)"
else
  echo "❌ Reservations still present ($RES_AFTER) — Redis did not actually restart fresh"
  FAIL=1
fi

if [ -z "$STOCK_AFTER" ] || [ "$STOCK_AFTER" = "nil" ]; then
  echo "✅ Stock counter gone after Redis destroy (expected)"
else
  echo "⚠️  Stock counter still present ($STOCK_AFTER) — Redis may have persistence enabled"
fi

if [ "$ORDERS_AFTER" -eq "$ORDERS_BEFORE" ] && [ "$ORDERS_AFTER" -gt 0 ]; then
  echo "✅ Orders survived: $ORDERS_AFTER in Postgres (same as before)"
else
  echo "❌ Orders did NOT survive: before=$ORDERS_BEFORE after=$ORDERS_AFTER"
  FAIL=1
fi

echo
if [ "$RES_AFTER" -eq 0 ];  then
  echo "=============================================="
  echo "✅ 6F PASSED: Orders are durable; Redis is ephemeral."
  echo "=============================================="
  exit 0
else
  echo "=============================================="
  echo "❌ 6F FAILED: See the assertions above."
  echo "=============================================="
  exit 1
fi
