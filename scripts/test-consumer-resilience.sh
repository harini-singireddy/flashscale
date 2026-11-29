#!/usr/bin/env bash
set -uo pipefail

BASE="${BASE_URL:-http://localhost:8080}"
PG="docker compose exec -T postgres-primary psql -U flashscale -d flashscale -tAc"
REDIS="docker compose exec -T redis redis-cli"
KAFKA_BIN="/opt/kafka/bin"
TOPIC="orders.created"
DLT="orders.created.DLT"
GROUP="flashscale-order-consumer"

PASS=0
FAIL=0
FAILED=()

ok()  { echo "  PASS: $1"; PASS=$((PASS+1)); }
bad() { echo "  FAIL: $1"; FAIL=$((FAIL+1)); FAILED+=("$1"); }

assert_eq() {
  local label="$1" expected="$2" actual="$3"
  if [ "$expected" = "$actual" ]; then ok "$label"; else bad "$label (expected=$expected actual=$actual)"; fi
}

wait_for_log() {
  local label="$1" needle="$2" file="$3" timeout="${4:-15}"
  local end=$(( $(date +%s) + timeout ))
  while [ "$(date +%s)" -lt "$end" ]; do
    if tail -n +$START_LINE "$file" 2>/dev/null | grep -q "$needle"; then
      ok "$label"; return 0
    fi
    sleep 0.5
  done
  bad "$label (not found in $file within ${timeout}s)"; return 1
}

lag_nonzero_count() {
  docker compose exec -T kafka $KAFKA_BIN/kafka-consumer-groups.sh \
    --bootstrap-server localhost:9092 --describe --group "$GROUP" 2>/dev/null \
    | awk '$1 == "'"$GROUP"'" && $6 ~ /^[0-9]+$/ && $6 != 0 {c++} END {print c+0}'
}

wait_for_lag_zero() {
  local timeout="${1:-20}"
  local end=$(( $(date +%s) + timeout ))
  while [ "$(date +%s)" -lt "$end" ]; do
    local nonzero
    nonzero=$(lag_nonzero_count)
    if [ "$nonzero" = "0" ]; then return 0; fi
    sleep 1
  done
  return 1
}

dlt_message_count() {
  docker compose exec -T kafka $KAFKA_BIN/kafka-get-offsets.sh \
    --bootstrap-server localhost:9092 --topic "$DLT" --time -1 2>/dev/null \
    | awk -F: '{sum += $3} END {print sum+0}'
}

LOG="${APP_LOG:-/tmp/flashscale-app.log}"
if [ ! -f "$LOG" ]; then
  echo "ERROR: log $LOG not found. Restart the app with:"
  echo "  ./mvnw spring-boot:run 2>&1 | tee $LOG"
  exit 1
fi
START_LINE=$(wc -l < "$LOG")

echo "=== Reset ==="
curl -s -X POST "$BASE/admin/stock/1/reset?value=100" > /dev/null
$PG "DELETE FROM orders;" > /dev/null

echo
echo "=== Scenario 1: Valid event ==="
R=$(curl -s -H "Idempotency-Key: res-valid-1" -X POST "$BASE/flash-sale/1/checkout")
OID1=$(echo "$R" | grep -o '"orderId":"[^"]*"' | head -1 | sed 's/"orderId":"//;s/"//' || true)
if wait_for_log "order persisted log" "Order persisted: orderId=$OID1" "$LOG" 15; then
  EID1=$(tail -n +$START_LINE "$LOG" | grep "Order persisted: orderId=$OID1" | grep -o 'eventId=[^ ]*' | head -1 | sed 's/eventId=//' || true)
else
  EID1=""
fi
wait_for_lag_zero 15 || bad "lag did not reach 0 after scenario 1"
DBC=$(echo "$($PG "SELECT count(*) FROM orders WHERE order_id='$OID1';")" | tr -d '[:space:]')
assert_eq "DB has 1 row for ORD-1" "1" "$DBC"
if [ -n "$EID1" ]; then
  DEDUP_VAL=$($REDIS GET "processed:event:$EID1" 2>/dev/null | tr -d '\r' || true)
  assert_eq "dedup key set" "1" "${DEDUP_VAL:-}"
else
  bad "dedup key set (no eventId from log)"
fi

echo
echo "=== Scenario 2: Malformed event -> DLT ==="
DLT_BEFORE=$(dlt_message_count)
docker compose exec -T kafka sh -c "
  echo 'this is not valid json' | $KAFKA_BIN/kafka-console-producer.sh \
    --bootstrap-server localhost:9092 --topic $TOPIC
" > /dev/null
wait_for_lag_zero 20 || bad "lag did not reach 0 after malformed event"
DLT_AFTER=$(dlt_message_count)
if [ "$DLT_AFTER" -gt "$DLT_BEFORE" ]; then
  ok "malformed event reached DLT (count $DLT_BEFORE -> $DLT_AFTER)"
else
  bad "malformed event did NOT reach DLT (count stayed $DLT_BEFORE)"
fi

echo
echo "=== Scenario 3: Duplicate event (same eventId) ==="
if [ -n "$EID1" ]; then
  docker compose exec -T kafka sh -c "
    echo '{\"eventId\":\"$EID1\",\"orderId\":\"$OID1\",\"productId\":1,\"qty\":1,\"idempotencyKey\":\"res-valid-1\",\"occurredAt\":\"2025-11-29T14:00:00Z\"}' | $KAFKA_BIN/kafka-console-producer.sh \
      --bootstrap-server localhost:9092 --topic $TOPIC
  " > /dev/null
  wait_for_lag_zero 15 || bad "lag did not reach 0 after duplicate"
  wait_for_log "duplicate skipped by Redis dedup" "eventId already processed, skipping" "$LOG" 10 || true
else
  bad "duplicate skipped (no eventId from scenario 1)"
fi

echo
echo "=== Scenario 4: Same order, different eventId -> DB constraint ==="
if [ -n "$OID1" ]; then
  MANUAL_EID="manual-different-$(date +%s%N)"
  docker compose exec -T kafka sh -c "
    echo '{\"eventId\":\"$MANUAL_EID\",\"orderId\":\"$OID1\",\"productId\":1,\"qty\":1,\"idempotencyKey\":\"res-valid-1\",\"occurredAt\":\"2025-11-29T14:00:00Z\"}' | $KAFKA_BIN/kafka-console-producer.sh \
      --bootstrap-server localhost:9092 --topic $TOPIC
  " > /dev/null
  wait_for_lag_zero 15 || bad "lag did not reach 0 after different-eventid"
  wait_for_log "DB constraint caught duplicate" "Duplicate OrderEvent ignored at DB" "$LOG" 10 || true
else
  bad "DB constraint check (no orderId from scenario 1)"
fi

echo
echo "=== Scenario 5: Valid event after all failures ==="
R2=$(curl -s -H "Idempotency-Key: res-after-fail-1" -X POST "$BASE/flash-sale/1/checkout")
OID2=$(echo "$R2" | grep -o '"orderId":"[^"]*"' | head -1 | sed 's/"orderId":"//;s/"//' || true)
wait_for_log "valid event processed after failures" "Order persisted: orderId=$OID2" "$LOG" 15 || true
wait_for_lag_zero 15 || bad "lag did not reach 0 after valid event"

echo
echo "=== Final checks ==="
wait_for_lag_zero 10
NONZERO=$(lag_nonzero_count)
assert_eq "consumer lag is 0 in all partitions" "0" "$NONZERO"

TOTAL=$($PG "SELECT count(*) FROM orders;" | tr -d '[:space:]')
assert_eq "exactly 2 rows in orders" "2" "$TOTAL"

echo
echo "=============================================="
echo "Passed: $PASS"
echo "Failed: $FAIL"
if [ "$FAIL" -ne 0 ]; then
  echo "Failed checks:"
  for t in "${FAILED[@]}"; do echo "  - $t"; done
  exit 1
fi
echo "Resilience proof PASSED"
echo "=============================================="
