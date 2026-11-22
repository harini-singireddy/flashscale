import http from 'k6/http';
import {Counter} from 'k6/metrics';

const successCount = new Counter('flash_sale_success');
const soldOutCount = new Counter('flash_sale_sold_out');
const errorCount = new Counter('flash_sale_error');

export const options = {
    scenarios: {
        flash_sale: {
            executor: 'per-vu-iterations',
            vus: 1000,
            iterations: 1,
            maxDuration: '30s',
        },
    },
    thresholds: {
        'flash_sale_success': ['count==100'],
        'flash_sale_sold_out': ['count==900'],
        'flash_sale_error': ['count==0'],
    },
};

const BASE = 'http://host.docker.internal:8080';

export function setup() {
    const res = http.post(`${BASE}/admin/stock/1/reset?value=100`);
    if (res.status !== 200) {
        throw new Error(`Setup failed: reset returned ${res.status}`);
    }
}

export default function () {
    const res = http.post(`${BASE}/flash-sale/1/checkout`);
    if (res.status === 200) successCount.add(1);
    else if (res.status === 409) soldOutCount.add(1);
    else errorCount.add(1);
}

export function teardown() {
    const res = http.get(`${BASE}/admin/stock/1`);
    const stock = JSON.parse(res.body).stock;
    if (stock !== 0) throw new Error(`Expected stock 0 but got ${stock}`);
}