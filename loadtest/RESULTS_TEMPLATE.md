# Load-test results — class-time burst (roadmap item 16)

Copy this file to `loadtest/results/YYYY-MM-DD.md` after a run and fill it in.
Keep the k6 `summary.json` from the same run beside it.

## Run metadata

| Field | Value |
|-------|-------|
| Date / commit | |
| App image / tag | |
| Host (CPU / RAM) | |
| Database | MariaDB 11, pool `maxTotal=25`, `maxWaitMillis=5000` |
| k6 profile | 0→100 (1 min), 100→500 (2 min), hold 500 (5 min), ramp down (1 min) |
| Readers (`READERS`) | |
| `STRICT_5XX` | |

## Headline numbers

| Metric | Value | Threshold | Pass |
|--------|-------|-----------|------|
| p95 `GET /home.html` | ms | < 500 ms | |
| p95 `GET /book` | ms | < 500 ms | |
| Peak RPS (all requests) | req/s | — | |
| `http_req_failed` | % | < 1 % | |
| 5xx count / rate | | < 1 % (`rate==0` with `STRICT_5XX=1`) | |
| Slowest 5xx | ms | < 6000 ms | |
| `checks` pass rate | % | > 99 % | |

## Pool saturation

| Field | Value |
|-------|-------|
| VU count where `db_pool_waiters` first stayed > 0 | |
| RPS at that point | |
| Peak `db_pool_active` | |
| Peak `db_pool_waiters` | |
| Did saturation produce fast 5xx or hangs? | |
| First 5xx duration (ms) | |

## Observations

- `HomeServlet` caches events for 90 s, so event reads were mostly served from
  memory; catalogue/facets/loans/profile/notifications were per-request.
- `/metrics` and `/healthz` are excluded from the request counters, so scraping
  did not affect the numbers above.
- Rate limiter: registrations were paced (10 burst + 1/s); logins retried on
  429 because all VUs shared one source IP.

## Verdict

- [ ] p95 < 500 ms at 500 VUs
- [ ] error rate < 1 %
- [ ] no 5xx slower than `maxWaitMillis` (no hangs)
- [ ] saturation point documented

Notes / follow-ups:
