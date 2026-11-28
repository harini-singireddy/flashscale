import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';

const firstRequests = new Counter('idempotency_first_requests');
const replays       = new Counter('idempotency_replays');
const inFlight      = new Counter('idempotency_in_flight');
const serverErrors  = new Counter('idempotency_server_errors');

export const options = {
  scenarios: {
    idempotency: {
      executor: 'per-vu-iterations',
      vus: 1000,
      iterations: 1,
      maxDuration: '90s',     // extended to allow retries
    },
  },
  thresholds: {
    'idempotency_first_requests': ['count==500'],
    'idempotency_replays':        ['count==500'],    // after retries
    'idempotency_server_errors':  ['count==0'],
  },
};

const BASE = 'http://host.docker.internal:8080';
const UNIQUE_KEYS = 500;

export function setup() {
  const res = http.post(`${BASE}/admin/stock/1/reset?value=${UNIQUE_KEYS}`);
  if (res.status !== 200) throw new Error(`Setup failed: ${res.status}`);
  console.log(`Setup: stock reset to ${UNIQUE_KEYS}`);
}

export default function () {
  const keyIndex = (__VU - 1) % UNIQUE_KEYS;
  const idempotencyKey = `key-${keyIndex}`;

  let res = http.post(`${BASE}/flash-sale/1/checkout`, null,
    { headers: { 'Idempotency-Key': idempotencyKey } });

  // If in-flight, retry once after Retry-After
  if (res.status === 409) {
    inFlight.add(1);
    const retryAfter = parseInt(res.headers['Retry-After'] || '2', 10);
    sleep(retryAfter);
    res = http.post(`${BASE}/flash-sale/1/checkout`, null,
      { headers: { 'Idempotency-Key': idempotencyKey } });
  }

  const isReplay = res.headers['Idempotent-Replay'] === 'true';

  if (res.status === 200 && !isReplay) {
    firstRequests.add(1);
  } else if (res.status === 200 && isReplay) {
    replays.add(1);
  } else if (res.status >= 500) {
    serverErrors.add(1);
    console.error(`server error ${res.status} for key ${idempotencyKey}: ${res.body}`);
  } else {
    console.error(`unexpected ${res.status} for key ${idempotencyKey}: ${res.body}`);
  }

  check(res, {
    'status is 200':  (r) => r.status === 200,
    'no server error': (r) => r.status < 500,
  });
}

export function teardown() {
  const res = http.get(`${BASE}/admin/stock/1`);
  const stock = JSON.parse(res.body).stock;
  console.log(`Final stock: ${stock}`);
  if (stock !== 0) throw new Error(`Expected final stock 0 but got ${stock}`);
}
