#!/usr/bin/env bash
set -euo pipefail

BASE="${BASE_URL:-http://localhost:8080}"
PASS=0
FAIL=0
FAILED_TESTS=()

http() {
  local out
  out=$(curl -s -w "\n%{http_code}" "$@")
  HTTP_CODE=$(echo "$out" | tail -n1)
  HTTP_BODY=$(echo "$out" | sed '$d')
}

assert_eq() {
  local label="$1" expected="$2" actual="$3"
  if [ "$expected" = "$actual" ]; then
    echo "  OK  $label"
    PASS=$((PASS+1))
  else
    echo "  FAIL $label (expected=$expected actual=$actual)"
    FAIL=$((FAIL+1))
    FAILED_TESTS+=("$label")
  fi
}

assert_contains() {
  local label="$1" needle="$2" haystack="$3"
  if echo "$haystack" | grep -q "$needle"; then
    echo "  OK  $label"
    PASS=$((PASS+1))
  else
    echo "  FAIL $label (expected to contain '$needle')"
    FAIL=$((FAIL+1))
    FAILED_TESTS+=("$label")
  fi
}

stock() {
  sudo docker exec flashscale-redis redis-cli GET stock:product:1 | tr -d '\r'
}

reset_stock() {
  curl -s -X POST "$BASE/admin/stock/1/reset?value=$1" > /dev/null
}

order_id() {
  echo "$1" | grep -o '"orderId":"[^"]*"' | head -n1 | sed 's/"orderId":"//;s/"//'
}

echo "===== Scenario 1: Missing Idempotency-Key header ====="
reset_stock 100
http -X POST "$BASE/flash-sale/1/checkout"
assert_eq "status is 400" "400" "$HTTP_CODE"
assert_contains "body has IDEMPOTENCY_KEY_REQUIRED" "IDEMPOTENCY_KEY_REQUIRED" "$HTTP_BODY"

echo
echo "===== Scenario 2: First request with key K ====="
reset_stock 100
http -H "Idempotency-Key: K" -X POST "$BASE/flash-sale/1/checkout"
assert_eq "status is 200" "200" "$HTTP_CODE"
assert_contains "body has remainingStock 99" '"remainingStock":99' "$HTTP_BODY"
ORD_1=$(order_id "$HTTP_BODY")
echo "  orderId=$ORD_1"

echo
echo "===== Scenario 3: Replay with same key K ====="
http -D /tmp/idem_headers.txt -H "Idempotency-Key: K" -X POST "$BASE/flash-sale/1/checkout"
assert_eq "status is 200" "200" "$HTTP_CODE"
assert_contains "same orderId as scenario 2" "$ORD_1" "$HTTP_BODY"
if grep -qi "^idempotent-replay: true" /tmp/idem_headers.txt; then
  echo "  OK  Idempotent-Replay header present"
  PASS=$((PASS+1))
else
  echo "  FAIL Idempotent-Replay header missing"
  FAIL=$((FAIL+1))
  FAILED_TESTS+=("Idempotent-Replay header")
fi
STOCK=$(stock)
assert_eq "stock still 99 (no double decrement)" "99" "$STOCK"

echo
echo "===== Scenario 4: Different key K2 -> new order ====="
http -H "Idempotency-Key: K2" -X POST "$BASE/flash-sale/1/checkout"
assert_eq "status is 200" "200" "$HTTP_CODE"
assert_contains "body has remainingStock 98" '"remainingStock":98' "$HTTP_BODY"
ORD_2=$(order_id "$HTTP_BODY")
if [ "$ORD_2" != "$ORD_1" ] && [ -n "$ORD_2" ]; then
  echo "  OK  different orderId from key K"
  PASS=$((PASS+1))
else
  echo "  FAIL orderId is the same or empty"
  FAIL=$((FAIL+1))
  FAILED_TESTS+=("Different-key orderId")
fi

echo
echo "===== Scenario 5: Same key K, different qty -> 422 ====="
http -H "Idempotency-Key: K" -X POST "$BASE/flash-sale/1/checkout?qty=2"
assert_eq "status is 422" "422" "$HTTP_CODE"
assert_contains "body has IDEMPOTENCY_KEY_MISMATCH" "IDEMPOTENCY_KEY_MISMATCH" "$HTTP_BODY"
STOCK=$(stock)
assert_eq "stock still 98 (mismatch did not decrement)" "98" "$STOCK"

echo
echo "===== Scenario 6: Drain stock, next request sold out ====="
reset_stock 1
http -H "Idempotency-Key: D1" -X POST "$BASE/flash-sale/1/checkout"
assert_eq "status is 200 (last unit)" "200" "$HTTP_CODE"
http -H "Idempotency-Key: D2" -X POST "$BASE/flash-sale/1/checkout"
assert_eq "status is 409 sold out" "409" "$HTTP_CODE"
assert_contains "body has SOLD_OUT" "SOLD_OUT" "$HTTP_BODY"

echo
echo "===== Scenario 7: Sold-out replay with same key D2 ====="
http -D /tmp/idem_headers2.txt -H "Idempotency-Key: D2" -X POST "$BASE/flash-sale/1/checkout"
assert_eq "status is 409 again" "409" "$HTTP_CODE"
assert_contains "body still has SOLD_OUT" "SOLD_OUT" "$HTTP_BODY"
if grep -qi "^idempotent-replay: true" /tmp/idem_headers2.txt; then
  echo "  OK  Idempotent-Replay header present on sold-out replay"
  PASS=$((PASS+1))
else
  echo "  FAIL Idempotent-Replay header missing on sold-out replay"
  FAIL=$((FAIL+1))
  FAILED_TESTS+=("Sold-out replay header")
fi

echo
echo "===== Summary ====="
echo "Passed: $PASS"
echo "Failed: $FAIL"
if [ "$FAIL" -ne 0 ]; then
  echo "Failed tests:"
  for t in "${FAILED_TESTS[@]}"; do
    echo "  - $t"
  done
  exit 1
fi
echo "All idempotency tests passed."
