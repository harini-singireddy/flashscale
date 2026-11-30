#!/usr/bin/env bash
set -uo pipefail

BASE="${BASE_URL:-http://localhost:8080}"
REDIS="docker compose exec -T redis redis-cli"
PASS=0
FAIL=0
FAILED=()

ok()  { echo "  PASS: $1"; PASS=$((PASS+1)); }
bad() { echo "  FAIL: $1"; FAIL=$((FAIL+1)); FAILED+=("$1"); }

assert_eq() {
  local label="$1" expected="$2" actual="$3"
  if [ "$expected" = "$actual" ]; then ok "$label"; else bad "$label (expected=$expected actual=$actual)"; fi
}

fire_n() {
  local client="$1" n="$2"
  local codes=""
  for i in $(seq 1 "$n"); do
    c=$(curl -s -o /dev/null -w "%{http_code}" -H "X-Client-Id: $client" "$BASE/products/1")
    codes="$codes $c"
  done
  echo "$codes"
}

count_codes() {
  local codes="$1" want="$2"
  echo "$codes" | tr ' ' '\n' | grep -c "^$want$" || true
}

echo "=============================================="
echo " 8D: Rate limiter end-to-end proof"
echo "=============================================="
echo

# ---------- Scenario 1: Redis up, global limiter ----------
echo "=== Scenario 1: Redis up -> global limiter ==="
docker compose start redis > /dev/null 2>&1 || true
sleep 2
CLIENT="rl-8d-up-$(date +%s)"
$REDIS DEL "rate:client:$CLIENT" > /dev/null 2>&1 || true

CODES=$(fire_n "$CLIENT" 12)
OK_COUNT=$(count_codes "$CODES" 200)
LIMIT_COUNT=$(count_codes "$CODES" 429)

assert_eq "exactly 10 requests succeeded" "10" "$OK_COUNT"
assert_eq "exactly 2 requests were rate limited" "2" "$LIMIT_COUNT"

# 429 response has correct headers/body
HEADERS=$(curl -s -i -H "X-Client-Id: $CLIENT" "$BASE/products/1" | head -10)
if echo "$HEADERS" | grep -qi "^HTTP/1.1 429"; then ok "follow-up is 429"; else bad "follow-up is not 429"; fi
if echo "$HEADERS" | grep -qi "^Retry-After:"; then ok "Retry-After header present"; else bad "Retry-After missing"; fi
if echo "$HEADERS" | grep -qi "^X-RateLimit-Remaining:"; then ok "X-RateLimit-Remaining header present"; else bad "X-RateLimit-Remaining missing"; fi

# ---------- Scenario 2: Different clients have separate buckets ----------
echo
echo "=== Scenario 2: Different clients have separate buckets ==="
CLIENT_A="rl-8d-A-$(date +%s)"
CLIENT_B="rl-8d-B-$(date +%s)"
$REDIS DEL "rate:client:$CLIENT_A" "rate:client:$CLIENT_B" > /dev/null 2>&1 || true

fire_n "$CLIENT_A" 12 > /dev/null
CODES_B=$(fire_n "$CLIENT_B" 12)
OK_B=$(count_codes "$CODES_B" 200)
assert_eq "client B unaffected by client A" "10" "$OK_B"

# ---------- Scenario 3: /actuator excluded ----------
echo
echo "=== Scenario 3: /actuator excluded ==="
ALL_200=1
for i in $(seq 1 15); do
  c=$(curl -s -o /dev/null -w "%{http_code}" "$BASE/actuator/health")
  if [ "$c" != "200" ]; then ALL_200=0; fi
done
assert_eq "15 health checks all 200" "1" "$ALL_200"

# ---------- Scenario 4: Redis down -> local fallback ----------
echo
echo "=== Scenario 4: Redis down -> local fallback ==="
echo "Stopping Redis..."
docker compose stop redis > /dev/null 2>&1
sleep 3

CLIENT_DOWN="rl-8d-down-$(date +%s)"
CODES_DOWN=$(fire_n "$CLIENT_DOWN" 12)
OK_DOWN=$(count_codes "$CODES_DOWN" 200)
LIMIT_DOWN=$(count_codes "$CODES_DOWN" 429)

# Local fallback may allow 1-2 extra because the first requests time out
# before the circuit opens; but the total should be ~10 success, rest 429.
if [ "$OK_DOWN" -ge 8 ] && [ "$OK_DOWN" -le 12 ]; then
  ok "local fallback limited traffic (OK=$OK_DOWN)"
else
  bad "local fallback did not limit traffic (OK=$OK_DOWN)"
fi
if [ "$LIMIT_DOWN" -ge 1 ]; then
  ok "local fallback returned 429s (LIMITED=$LIMIT_DOWN)"
else
  bad "local fallback returned 0 429s (LIMITED=$LIMIT_DOWN)"
fi

# /actuator still excluded even when Redis is down
ALL_200_DOWN=1
for i in $(seq 1 5); do
  c=$(curl -s -o /dev/null -w "%{http_code}" "$BASE/actuator/health")
  if [ "$c" != "200" ]; then ALL_200_DOWN=0; fi
done
assert_eq "5 health checks all 200 with Redis down" "1" "$ALL_200_DOWN"

# ---------- Scenario 5: Redis recovered -> global limiter resumes ----------
echo
echo "=== Scenario 5: Redis recovered -> global limiter resumes ==="
echo "Starting Redis..."
docker compose start redis > /dev/null 2>&1
echo "Waiting 35s for circuit breaker to close..."
sleep 35

CLIENT_RECOVERED="rl-8d-rec-$(date +%s)"
CODES_REC=$(fire_n "$CLIENT_RECOVERED" 12)
OK_REC=$(count_codes "$CODES_REC" 200)
LIMIT_REC=$(count_codes "$CODES_REC" 429)

assert_eq "after recovery: 10 succeed" "10" "$OK_REC"
assert_eq "after recovery: 2 rate limited" "2" "$LIMIT_REC"

# ---------- Summary ----------
echo
echo "=============================================="
echo "Passed: $PASS"
echo "Failed: $FAIL"
if [ "$FAIL" -ne 0 ]; then
  echo "Failed checks:"
  for t in "${FAILED[@]}"; do echo "  - $t"; done
  exit 1
fi
echo "Rate limiter proof PASSED"
echo "=============================================="
