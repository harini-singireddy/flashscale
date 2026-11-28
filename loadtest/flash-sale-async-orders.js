import http from 'k6/http';
import { sleep, check } from 'k6';
import { Counter } from 'k6/metrics';

const successCount = new Counter('checkout_success');
const soldOutCount = new Counter('checkout_sold_out');
const errorCount   = new Counter('checkout_error');

export const options = {
  scenarios: {
    async_orders: {
      executor: 'per-vu-iterations',
      vus: 500,
      iterations: 1,
      maxDuration: '60s',
    },
  },
  thresholds: {
    'checkout_success':  ['count==500'],
    'checkout_sold_out': ['count==0'],
    'checkout_error':    ['count==0'],
  },
};

const BASE = 'http://host.docker.internal:8080';
const UNITS = 500;

export function setup() {
  const del = http.del(`${BASE}/admin/orders`);
  if (del.status !== 200) {
    throw new Error(`Setup failed: clear orders returned ${del.status}`);
  }
  const reset = http.post(`${BASE}/admin/stock/1/reset?value=${UNITS}`);
  if (reset.status !== 200) {
    throw new Error(`Setup failed: reset stock returned ${reset.status}`);
  }
  console.log(`Setup: cleared orders, stock reset to ${UNITS}`);
}

export default function () {
  const key = `async-test-${__VU}`;
  const res = http.post(`${BASE}/flash-sale/1/checkout`, null,
    { headers: { 'Idempotency-Key': key } });

  if (res.status === 200) {
    successCount.add(1);
  } else if (res.status === 409) {
    soldOutCount.add(1);
  } else {
    errorCount.add(1);
    console.error(`unexpected ${res.status} for ${key}: ${res.body}`);
  }

  check(res, {
    'status is 200':  (r) => r.status === 200,
    'no server error': (r) => r.status < 500,
  });
}

export function teardown() {
  console.log('Teardown: waiting 5s for the Kafka consumer to drain...');
  sleep(5000);

  const res = http.get(`${BASE}/admin/orders/count`);
  const count = JSON.parse(res.body).count;
  console.log(`Final order count in Postgres: ${count}`);

  if (count !== UNITS) {
    throw new Error(`Expected ${UNITS} orders but found ${count}`);
  }
}
