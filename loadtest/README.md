# Load test — class-time burst vs the `maxTotal=25` pool (roadmap item 16)

This directory holds the k6 load test for the worst realistic traffic shape: a
whole class opens the catalogue at the same minute. The app's JNDI pool is
Tomcat DBCP2 with `maxTotal=25`, `maxIdle=5`, `maxWaitMillis=5000`
(`web/META-INF/context.xml`). The test answers one question: **at what request
rate does the pool saturate, and does saturation fail fast or hang?**

No production code is changed by this item; it is a script, a compose overlay
and this runbook.

## What the script does

`k6.js`:

0. **Preflight** — `GET /healthz` (liveness, no DB access) must answer `200`
   and `GET /readyz` (runs `SELECT 1` through the pool) must answer `200`,
   otherwise `setup` aborts before creating any data.
1. **Warm-up (`setup`)** — creates `READERS` accounts (default 25) through
   `POST /register`, sequentially. `RateLimitFilter` is a per-IP token bucket
   with `BURST=10` and `REFILL_PER_SEC=1`, so registrations after the tenth
   sleep 1.1 s. Re-running against the same database is safe: a duplicate
   username (`302 /register.html?error=dup`) is treated as "account exists".
   Each reader is then logged in **once in setup** (also paced) and the
   `JSESSIONID` is returned to the VUs, which adopt it. This is the "load
   profile" workaround for the per-IP limiter: 500 VUs logging in at once would
   otherwise spend minutes in `429` retries. Set `PREAUTH=0` to make every VU
   log in itself (only sensible when k6 has distinct source IPs or the limiter
   is disabled).
2. **Ramp** — `ramping-vus`: 0 → 100 VUs over 1 min, 100 → 500 over 2 min,
   hold 500 for 5 min, ramp down over 1 min.
3. **Per VU** — adopts the pre-authenticated session from `setup` (or, with
   `PREAUTH=0`, logs in once: `GET /index.html` for the CSRF token, then
   `POST /login`; a `429` is retried after 1.2 s because every VU in the k6
   container shares one source IP), then loops:
   - `GET /home.html?q=&genre=&available_only=&page=` with randomized values,
     which exercises catalogue search + facets + loans + events + RSVP reads;
   - 5 % `GET /book?id=…` (detail page);
   - 3 % `POST /loan` `action=checkout` with the page's CSRF token;
   - 2 % `POST /event` `action=rsvp` with the page's CSRF token.
4. **Thresholds** — `p95 < 500 ms` for home/book reads, `http_req_failed < 1 %`,
   `server_errors < 1 %` (set `STRICT_5XX=1` for `rate==0`), and
   `slow_server_errors == 0`: a 5xx slower than 6 s means the pool wait hung
   past `maxWaitMillis=5000` instead of failing fast.

### Two behaviours that shape the numbers

- **`HomeServlet` caches upcoming events for 90 s** (`EVENTS_TTL`). Event reads
  are therefore mostly served from memory during the run; only the first
  request per 90 s window (and any request after an RSVP/cancel invalidates the
  cache) touches the `events` table. Catalogue search, facets, loans, profile
  and notifications are still per-request queries.
- **`/metrics` and `/healthz` are excluded from the request counters** by
  `MetricsFilter`, so scraping during the run does not pollute
  `http_requests_total` or the latency histogram.

## Run it

### With compose (recommended)

```sh
cp .env.example .env          # once; dev defaults are fine
docker compose -f docker-compose.yml -f docker-compose.loadtest.yml \
    up --abort-on-container-exit k6
```

or, with the app already running:

```sh
docker compose -f docker-compose.yml -f docker-compose.loadtest.yml \
    run --rm k6
```

The overlay mounts `./loadtest` at `/scripts` and writes
`./loadtest/results/summary.json`. Tune with environment variables:

```sh
READERS=50 STRICT_5XX=1 docker compose -f docker-compose.yml \
    -f docker-compose.loadtest.yml run --rm k6
```

### With a local k6

```sh
BASE_URL=http://localhost:8080 k6 run loadtest/k6.js
```

### Watch the pool while it runs

`/metrics` is a plain Prometheus scrape; no exporter is needed:

```sh
watch -n 2 'curl -s http://localhost:8080/metrics | grep -E "db_pool_(active|idle|waiters|max)"'
```

`db_pool_waiters` climbing while `db_pool_active` sits at 25 is the saturation
signal. Correlate it with `http_request_duration_seconds_bucket{le="5"}` and
the first `5xx` in `http_requests_total`.

If `METRICS_TOKEN` is set on the app, add
`-H "Authorization: Bearer $METRICS_TOKEN"` to the curl.

## Reading the result

| Signal | Meaning |
|--------|---------|
| `db_pool_active` pinned at 25, `db_pool_waiters` > 0 | Pool saturated; requests are queueing for a connection. |
| p95 climbing but < 500 ms | Pool is the bottleneck but still keeping up. |
| First 5xx with duration ≈ 5000 ms | `maxWaitMillis` expired — the failure mode this test exists to catch. |
| 5xx with duration < 5000 ms | Fast failure (e.g. a query error), not a pool hang. |
| `http_req_failed` > 1 % | SLO breach; record the VU count at which it started. |

Record the **saturation point** as the VU count / RPS where
`db_pool_waiters` first stays above zero for more than a scrape interval.

## Results report template

Copy `RESULTS_TEMPLATE.md` into `loadtest/results/` (git-ignored) and fill it
in after a run. Keep the raw `summary.json` next to it.

## Notes and limits

- The k6 container has one source IP, so the credential rate limiter is the
  reason for the paced registration/logins and the pre-authenticated session
  profile (`PREAUTH=1`, the default). Running k6 from several source IPs (or
  behind a proxy that preserves distinct client addresses) lets you use
  `PREAUTH=0` and per-VU logins.
- The test creates `loadtest_1..N` reader accounts and checks books out. Use a
  disposable database (`docker compose down -v`) or accept the state.
- `podman kube play` cannot run this overlay; use compose for the load test, or
  run k6 locally against the pod's published `localhost:8080`.
- The app image has no `curl`; scrape `/metrics` from the host, not from inside
  the app container.
