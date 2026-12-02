import http from 'k6/http';
import { sleep, check } from 'k6';
import { Counter } from 'k6/metrics';

const checkoutSuccess = new Counter('checkout_success');
const checkoutSoldOut = new Counter('checkout_sold_out');
const checkoutError   = new Counter('checkout_error');
const idemReplays     = new Counter('idem_replays');
const idemFirsts      = new Counter('idem_firsts');
const rateLimited     = new Counter('rate_limited');

export const options = {
  scenarios: {
    cache_reads: {
      executor: 'shared-iterations',
      vus: 10, iterations: 30, maxDuration: '20s',
      startTime: '0s', exec: 'cacheRead',
    },
    flash_sale_burst: {
      executor: 'per-vu-iterations',
      vus: 1000, iterations: 1, maxDuration: '60s',
      startTime: '25s', exec: 'flashSaleCheckout',
    },
    idempotency: {
      executor: 'per-vu-iterations',
      vus: 1000, iterations: 1, maxDuration: '60s',
      startTime: '90s', exec: 'idempotentCheckout',
    },
    rate_limit: {
      executor: 'per-vu-iterations',
      vus: 30, iterations: 1, maxDuration: '20s',
      startTime: '155s', exec: 'rateLimitBurst',
    },
  },
  thresholds: {
    'checkout_success':   ['count==100'],
    'checkout_sold_out':  ['count==900'],
    'checkout_error':     ['count==0'],
    'idem_firsts':        ['count==500'],
    'idem_replays':       ['count==500'],
    'rate_limited':       ['count>=10'],
  },
};

const BASE = 'http://host.docker.internal:8080';

export function setup() {
  http.del(`${BASE}/admin/orders`);
  const r1 = http.post(`${BASE}/admin/stock/1/reset?value=100`);
  const r2 = http.post(`${BASE}/admin/stock/2/reset?value=500`);
  if (r1.status !== 200 || r2.status !== 200) {
    throw new Error(`setup reset: product1=${r1.status} product2=${r2.status}`);
  }
  console.log('Setup: orders cleared, product1 stock=100 (phase2), product2 stock=500 (phase3)');
}

export function cacheRead() {
  const res = http.get(`${BASE}/products/1`);
  check(res, { 'cache read 200': (r) => r.status === 200 });
  sleep(0.1);
}

export function flashSaleCheckout() {
  const res = http.post(`${BASE}/flash-sale/1/checkout`, null,
    { headers: { 'Idempotency-Key': `burst-${__VU}-${Date.now()}` } });

  if (res.status === 200) checkoutSuccess.add(1);
  else if (res.status === 409) checkoutSoldOut.add(1);
  else { checkoutError.add(1); console.error(`phase2 ${res.status}: ${res.body}`); }

  check(res, {
    'phase2 200 or 409': (r) => r.status === 200 || r.status === 409,
    'phase2 no 500':     (r) => r.status < 500,
  });
}

export function idempotentCheckout() {
  const key = `idem-${(__VU - 1) % 500}`;
  let res = http.post(`${BASE}/flash-sale/2/checkout`, null,
    { headers: { 'Idempotency-Key': key } });

  // If rate-limited, retry once after 2s
  if (res.status === 409) {
    sleep(2);
    res = http.post(`${BASE}/flash-sale/2/checkout`, null,
      { headers: { 'Idempotency-Key': key } });
  }

  const isReplay = res.headers['Idempotent-Replay'] === 'true';
  if (res.status === 200 && isReplay) idemReplays.add(1);
  else if (res.status === 200 && !isReplay) idemFirsts.add(1);
  else console.error(`phase3 ${res.status} for key ${key}: ${res.body}`);

  check(res, { 'phase3 200': (r) => r.status === 200 });
}

export function rateLimitBurst() {
  const res = http.get(`${BASE}/products/1`, {
    headers: { 'X-Client-Id': 'burst-client' },
  });
  if (res.status === 429) rateLimited.add(1);
  check(res, { 'phase4 200 or 429': (r) => r.status === 200 || r.status === 429 });
}

export function teardown() {
  console.log('Teardown: waiting 15s for Kafka consumer...');
  sleep(15);

  const res = http.get(`${BASE}/actuator/prometheus`);
  if (res.status !== 200) return;

  const body = res.body;
  const extract = (name) => {
    const re = new RegExp(`^${name}\\s+([\\d.]+)`, 'm');
    const m = body.match(re);
    return m ? m[1] : 'MISSING';
  };

  console.log('=== Prometheus metrics at end ===');
  console.log(`checkout_success     = ${extract('flashscale_checkout_success_total')}`);
  console.log(`checkout_soldout     = ${extract('flashscale_checkout_soldout_total')}`);
  console.log(`cache_hits           = ${extract('flashscale_cache_hits_total')}`);
  console.log(`cache_misses         = ${extract('flashscale_cache_misses_total')}`);
  console.log(`ratelimit_rejections = ${extract('flashscale_ratelimit_rejections_total')}`);
}
