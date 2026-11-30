# Observability: Micrometer, Prometheus, Grafana

## What it is
Metrics are numerical signals exposed over time. Instead of reading logs
to guess "is it working?", you query a metric and see: 42 cache hits/sec,
3 checkouts/sec, 0 rate-limit rejections.

## Stack
- Micrometer: instrumentation library. The app increments counters via
  Micrometer's API.
- Spring Boot Actuator: exposes /actuator/prometheus in Prometheus text
  format.
- Prometheus: time-series database. Scrapes the app every 5s, stores
  samples, queried with PromQL.
- Grafana: dashboards. Reads Prometheus and renders time series.

## Custom metrics
| Metric | Type | Incremented in |
|---|---|---|
| flashscale_cache_hits_total | Counter | ProductController.get (cache present) |
| flashscale_cache_misses_total | Counter | ProductController.get (cache absent) |
| flashscale_checkout_success_total | Counter | FlashSaleService.checkout (success) |
| flashscale_checkout_soldout_total | Counter | FlashSaleService.checkout (SoldOut) |
| flashscale_ratelimit_rejections_total | Counter | RateLimitFilter (allowed == 0) |

## Why counters
A counter is monotonically increasing, perfect for "how many times did X
happen". PromQL's rate(counter[1m]) converts it to throughput per second.
Gauges are for "current value"; histograms are for "distribution".

## End to end
1. Request -> metrics.cacheHit() increments the Micrometer counter.
2. Micrometer registers the counter in the registry.
3. /actuator/prometheus renders the registry in Prometheus text format.
4. Prometheus scrapes the endpoint every 5s.
5. Grafana queries Prometheus and renders the time series.

## How to verify
  curl -s localhost:8080/actuator/prometheus | grep flashscale
  -> five flashscale_* counters

  Open http://localhost:9090/targets -> flashscale UP
  Open http://localhost:3000 -> dashboard panels update live

## Trade-offs
- Counting cache hits in the controller adds one extra cache.get per request
  (~0.5ms). A custom CacheInterceptor would avoid it but needs more code.
- Scrape interval 5s. Production would use 15-30s to reduce load.
- Grafana dashboard is manual. Production would use provisioning YAML.

## Interview talking points
- "Micrometer counters expose business metrics; /actuator/prometheus is the
  text-format endpoint Prometheus scrapes."
- "rate(counter[1m]) is throughput per second, which is what I graph."
- "The dashboard shows the same numbers I assert in tests: cache hit/miss,
  checkout success/sold-out, rate-limit rejections."
