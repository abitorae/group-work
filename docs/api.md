# API Reference

Campus Library exposes the HTTP endpoints below, implemented as Jakarta Servlets
under `src/groupwork/auth/`, `src/groupwork/home/`, `src/groupwork/health/`, and
`src/groupwork/security/`.
Most responses are HTTP 302 redirects back to the HTML pages; the only JSON
responses are the `/healthz` and `/readyz` probes, and `/metrics` is the only
Prometheus text response. Request bodies are
`application/x-www-form-urlencoded`.

## Endpoint summary

| Method | Path | Servlet | Purpose |
|--------|------|---------|---------|
| GET | `/index.html`, `/register.html`, `/reset.html`, `/reset_confirm.html` | `CsrfTokenPageServlet` | Serve the page shell with a per-session CSRF token injected at `<!--CSRF-->`. |
| GET | `/login` | `LoginServlet` | Redirect to `/index.html`. |
| POST | `/login` | `LoginServlet` | Authenticate a reader. |
| GET | `/register` | `RegisterServlet` | Redirect to `/register.html`. |
| POST | `/register` | `RegisterServlet` | Create a reader account. |
| GET/POST | `/logout` | `LogoutServlet` | Invalidate the session and redirect to `/index.html`. |
| GET | `/reset` | `ResetPasswordRequestServlet` | Redirect to `/reset.html`. |
| POST | `/reset` | `ResetPasswordRequestServlet` | Start a password reset. |
| GET | `/reset/confirm` | `ResetPasswordServlet` | Redirect to `/reset_confirm.html`. |
| POST | `/reset/confirm` | `ResetPasswordServlet` | Complete a password reset. |
| GET | `/home.html` | `HomeServlet` (`AuthFilter`-protected) | Render the reader home page. |
| POST | `/loan` | `LoanServlet` (`AuthFilter`-protected) | Checkout / return / renew / hold / release. |
| POST | `/event` | `EventServlet` (`AuthFilter`-protected) | RSVP / cancel an RSVP. |
| GET | `/history` | `HistoryServlet` (`AuthFilter`-protected) | Render the reader's returned-loan history. |
| GET | `/profile` | `ProfileServlet` (`AuthFilter`-protected) | Render the reader's own profile. |
| POST | `/profile` | `ProfileServlet` (`AuthFilter`-protected) | Update display name / email. |
| GET | `/login/totp` | `TotpVerifyServlet` | Render the TOTP challenge for a pending staff login. |
| POST | `/login/totp` | `TotpVerifyServlet` | Verify a TOTP code and promote the pending session. |
| GET | `/admin` | `AdminServlet` (`StaffFilter`-protected) | Render one console section (`books`, `events`, `loans`, `audit`). |
| POST | `/admin` | `AdminServlet` (`StaffFilter`-protected) | `add_book`, `create_event` or `return_loan`. |
| GET | `/admin/totp` | `TotpEnrollServlet` (`StaffFilter`-protected) | Render TOTP enrollment (secret only while pending). |
| POST | `/admin/totp` | `TotpEnrollServlet` (`StaffFilter`-protected) | Confirm a code and enable TOTP. |
| GET | `/notifications` | `NotificationsServlet` (`AuthFilter`-protected) | List unread and recent notifications. |
| POST | `/notifications` | `NotificationsServlet` (`AuthFilter`-protected) | Mark one or all notifications read. |
| GET | `/book` | `BookServlet` | Render a book detail page. |
| GET | `/isbn` | `IsbnServlet` | ISBN exact lookup, redirecting to `/book`. |
| GET | `/healthz` | `HealthServlet` | Liveness probe: `200 {"status":"UP"}`, no database access. |
| GET | `/readyz` | `HealthServlet` | Readiness probe: `SELECT 1`; `200` or `503` JSON. |
| GET | `/metrics` | `MetricsServlet` | Prometheus text exposition (counters, latency histogram, pool/JVM gauges). |

## POST /login

Authenticates a reader against the `users` table. Five consecutive failures
lock the account for one minute. Failures during a lock do not extend it;
the first failure after expiry starts a new count. A completed sign-in
(after TOTP if required) updates `last_login_at` on a best-effort basis.

**Parameters**

| Name       | Required | Notes |
|------------|----------|-------|
| `username` | yes      | Matched against `users.username` (case-insensitive `_ci` collation). |
| `password` | yes      | Checked against the stored BCrypt hash, or the legacy plaintext row (which is transparently rehashed on success). |
| `csrf`     | yes      | Session CSRF token. The login page ships it server-rendered in the hidden `csrf` input (no JS needed); a client must send the session cookie jar set on the page render along with this field. |

**Success**

`302 Location: /home.html` — the username is server-rendered from the session, so no `?user=` param is needed.

**Failure**

`302 Location: /index.html?error=<code>&user=<echoed username>`

The username is echoed back so the form is not wiped; the password is never echoed.

| `error` code | Meaning | Page message (i18n key) |
|--------------|---------|--------------------------|
| `db`         | Database outage (`SQLException`); deliberately NOT reported as a wrong password. | `msg_service_unavailable` — zh: "服务暂时不可用，请稍后再试" / en: "Service temporarily unavailable. Please try again later." |
| `1`          | Bad credentials (unknown username or wrong password). The servlet sends `"1"` for any non-DB failure. | `msg_bad_credentials` — zh: "用户名或密码错误" / en: "Wrong username or password" |

> Note: the servlet emits `error=1` for bad credentials (not a literal
> `bad-credentials` string). `web/index.html` treats any non-`db` code as bad
> credentials. `GET /login` redirects to `/index.html`.

## POST /register

Creates a reader account. Passwords are hashed with BCrypt (cost 10) before
insert; the plaintext never reaches the database.

**Parameters**

| Name               | Required | Notes |
|--------------------|----------|-------|
| `username`         | yes      | Trimmed; must be non-empty and ≤ 64 characters (`users.username` is `VARCHAR(64)`). |
| `password`         | yes      | Must satisfy the password policy (below). |
| `confirm_password` | yes      | Must equal `password`. |
| `csrf`             | yes      | Session CSRF token. The register page ships it server-rendered in the hidden `csrf` input (no JS needed); a client must send the session cookie jar set on the page render along with this field. |

**Password policy** (NIST SP 800-63B aligned, implemented once in
`src/groupwork/auth/PasswordPolicy.java` and mirrored by the client checklist in
`web/register.html`; the servlet hash and the login verification share the same
transformation):

1. At least **8 characters**.
2. **NUL bytes** are rejected, and **all-whitespace** passwords are rejected.
3. Passwords on the vendored **breached-password blocklist** are rejected
   **case-insensitively** (`breached-passwords.txt`, shipped in the WAR).
4. There is **no composition requirement** (no uppercase/lowercase/digit rule)
   and **no 72-byte cap**. Passwords longer than BCrypt's 72-byte input limit
   are SHA-256 pre-hashed to a 64-character hex string before BCrypt, so every
   byte contributes instead of being truncated. See
   `docs/adr/0004-why-prehash-long-passwords.md`.

**Success**

`302 Location: /index.html?registered=1` — the login page shows
`msg_registered_ok` ("注册成功，请登录" / "Registration successful. Please sign in.").

**Failure**

`302 Location: /register.html?error=<code>&user=<echoed username>`

| `error` code | Meaning | Page message (i18n key) |
|--------------|---------|--------------------------|
| `dup`        | Username already taken (MariaDB duplicate-entry error 1062 on `uq_users_username`). | `reg_err_dup` — "该用户名已被注册" / "This username is already taken" |
| `empty`      | Username or password empty. | `reg_err_empty` — "用户名和密码不能为空" / "Username and password cannot be empty" |
| `invalid`    | Username > 64 characters. | `reg_err_invalid` — "用户名不能超过 64 个字符" / "Username cannot exceed 64 characters" |
| `weak`       | Password fails a generic policy rule (too short, NUL byte, or all whitespace). | `reg_err_weak` — "密码至少需要 8 个字符，且不能是常见弱密码" / "Password must be at least 8 characters and not be a commonly used weak password" |
| `breached`   | Password is on the breached-password blocklist (checked case-insensitively). | `reg_err_breached` — "该密码属于常见弱密码，已被禁用，请更换一个" / "This password is on a list of commonly breached passwords and has been rejected; please choose another" |
| `match`      | `password` ≠ `confirm_password`. | `reg_err_match` — "两次输入的密码不一致！" / "Passwords do not match!" |
| `db`         | Database error during INSERT (non-duplicate). | `reg_err_db` — "服务暂时不可用，请稍后再试" / "Service temporarily unavailable. Please try again later." |

`GET /register` redirects to `/register.html`.

## POST /reset

Starts a password reset. Given a username, issues a
single-use, 30-minute reset token for a matching account.

**Parameters**

| Name         | Required | Notes |
|--------------|----------|-------|
| `identifier` | yes      | A username; matched only against `users.username`. Email is collected for future delivery but is neither unique nor verified, so it cannot select a reset-token owner. |
| `csrf`       | yes      | Session CSRF token, server-rendered into `web/reset.html`. |

**Security**

- Only the SHA-256 hash of the token is stored (`password_reset_tokens.token_hash`);
  neither the token nor a reset URL is logged or returned.
- The response is identical whether or not the account exists
  (`/reset.html?sent=1`), so this endpoint cannot enumerate readers. The
  unknown-identifier branch still pays one BCrypt check to equalize timing.
- **Delivery is pending.** There is no mail sender or developer link display.
  Setting an SMTP host alone does not enable delivery. When delivery is added,
  links must use the configured `PUBLIC_BASE_URL` HTTPS origin, never the
  request `Host`/`X-Forwarded-*` headers. `sent=1` acknowledges the request,
  not delivery.

**Success** — `302 Location: /reset.html?sent=1` (generic, always).

**Failure** — `302 Location: /reset.html?error=<code>` with `empty` (blank
identifier) or `db` (database outage).

## POST /reset/confirm

Applies the same `PasswordPolicy` as register/login, then consumes the unused,
unexpired token and writes the BCrypt hash in one database transaction.

**Parameters**

| Name               | Required | Notes |
|--------------------|----------|-------|
| `token`            | yes      | The raw token from the reset link (`web/reset_confirm.html?token=...`). Hashed before lookup; never stored or queried raw. |
| `password`         | yes      | Must satisfy the password policy. |
| `confirm_password` | yes      | Must equal `password`. |
| `csrf`             | yes      | Session CSRF token, server-rendered into `web/reset_confirm.html`. |

**Success** — `302 Location: /index.html?reset=1` (login page shows
`msg_reset_ok`).

**Failure** — `302 Location: /reset_confirm.html?error=<code>`:

| `error` code | Meaning |
|--------------|---------|
| `invalid`    | Token unknown, expired, or already used (one generic outcome). |
| `weak`       | Password fails a generic policy rule. |
| `breached`   | Password is on the breached-password blocklist. |
| `match`      | `password` ≠ `confirm_password`. |
| `db`         | Database error. |

> Session invalidation: the repo keeps no session registry, so the servlet
> cannot enumerate and invalidate every session for a user; the password change
> is enforced on the next login.

## GET/POST /logout

Invalidates the current session (if any) and logs a `logout` event with the
username and client IP. An unsigned or already-invalid session is a no-op.
Both methods are accepted so a plain link works and a form POST also works; no
CSRF token is required.

**Success** — `302 Location: /index.html`.

## GET /home.html

Guarded by `AuthFilter`; an unauthenticated request is redirected to
`/index.html?auth=required`. Renders the reader home page server-side.

**Parameters**

| Name             | Required | Notes |
|------------------|----------|-------|
| `q`              | no       | Catalogue search term (matched against title / author / subject / call number). |
| `genre`          | no       | Facet filter on `books.subject`. |
| `author`         | no       | Facet filter on `books.author`. |
| `available_only` | no       | `1` shows only titles with `available_count > 0`. |
| `page`           | no       | 1-based page number; default `1`. |
| `per_page`       | no       | Page size; default `CatalogDAO.DEFAULT_PER_PAGE` (20), capped at 100. |

The page renders catalogue rows with links to `/book?id=…`, genre/author facet
dropdowns, available-only filter, and prev/next pagination, plus the reader's
active loans (checkout/return/renew forms posting to `/loan`), holds/release
forms, and upcoming events with RSVP/cancel forms posting to `/event`. Success
and error notices come from the `?ok=` / `?error=` redirects issued by those
servlets.

## POST /loan

Circulation and hold actions for the signed-in reader. Requires a session user
and a valid CSRF token; otherwise redirects to `/index.html?auth=required` or
`/home.html?error=invalid`.

**Parameters**

| Name      | Required | Notes |
|-----------|----------|-------|
| `action`  | yes      | One of `checkout`, `return`, `renew`, `hold`, `release_hold`. |
| `book_id` | yes      | Positive `books.id`. |
| `csrf`    | yes      | Session CSRF token, rendered into the home page forms. |

**Success** — `302 Location: /home.html?ok=<action>`.

**Failure** — `302 Location: /home.html?error=<code>`:

| `error` code | Meaning |
|--------------|---------|
| `already_active` | The reader already has an active loan for this title. |
| `no_availability` | No copy is currently available. |
| `not_on_loan` | Return/renew requested for a loan the reader does not hold. |
| `overdue` | Renewal rejected because the loan is overdue. |
| `already_renewed` | The loan was already renewed once. |
| `already_holding` | The reader already has a hold on this title. |
| `queue_full` | The hold queue reached `HoldDAO.MAX_HOLDS_PER_BOOK` (10). |
| `not_holding` | Release requested without an existing hold. |
| `not_found` | The book id does not exist. |
| `invalid` | Unknown action or invalid `book_id`, or a CSRF failure. |
| `db` | Database error. |

## POST /event

RSVP actions for the signed-in reader. Requires a session user and a valid CSRF
token; otherwise redirects to `/index.html?auth=required` or
`/home.html?error=invalid`.

**Parameters**

| Name       | Required | Notes |
|------------|----------|-------|
| `action`   | yes      | `rsvp` or `cancel_rsvp`. |
| `event_id` | yes      | Positive `events.id`. |
| `csrf`     | yes      | Session CSRF token, rendered into the home page forms. |

**Success** — `302 Location: /home.html?ok=rsvp` or
`/home.html?ok=cancel_rsvp`.

**Failure** — `302 Location: /home.html?error=<code>`:

| `error` code | Meaning |
|--------------|---------|
| `rsvp_full` | `capacity` is non-zero and `registered_count` has reached it. |
| `event_not_found` | The event does not exist or has already started. |
| `already_rsvp` | The reader already registered for this event. |
| `not_rsvp` | Cancel requested without an existing registration. |
| `invalid` | Unknown action or invalid `event_id`, or a CSRF failure. |
| `db` | Database error. |

Capacity `0` means unlimited. A successful RSVP/cancel invalidates the
home-page events cache so `registered_count` refreshes immediately.

## GET /history

Reading history (roadmap item 18), guarded by `AuthFilter`. Renders the
reader's returned loans (`loans.returned_at IS NOT NULL`) joined to the
catalogue title/author, ordered by `returned_at DESC` (then `id DESC` for a
stable order). The reader id comes from the session, never a parameter.

**Parameters**

| Name   | Required | Notes |
|--------|----------|-------|
| `page` | no       | 1-based page number; default `1`. Clamped in `LoanDAO.findReturnedByUserId` to `1..totalPages` exactly like the catalogue search. |

Page size is `CatalogDAO.DEFAULT_PER_PAGE` (20). Each row links its title to
`/book?id=…` and shows the borrowed/returned dates and a "returned" badge; an
empty history renders the `history_empty` state. Prev/next links are
`/history?page=N` and are omitted when there is a single page. The page is
read-only, so no CSRF token is required.

## GET /profile

Renders the signed-in reader's own profile (roadmap item 19): username,
display name, email, role, registration time and last sign-in. The reader id
is read from the session only, so the page cannot be pointed at another
account. The form carries the session CSRF token.

## POST /profile

Updates the reader's display name and email. Requires a session user and a
valid CSRF token; otherwise redirects to `/index.html?auth=required` or
`/profile?error=csrf`.

**Parameters**

| Name           | Required | Notes |
|----------------|----------|-------|
| `display_name` | no       | Trimmed; ≤ 128 characters (`users.display_name`). Blank clears the column (stored as `NULL`), so the home greeting falls back to the username. |
| `email`        | no       | Trimmed; ≤ 255 characters and must match `RegisterServlet.EMAIL_PATTERN` (the same permissive syntactic check as registration). Blank clears the column. |
| `csrf`         | yes      | Session CSRF token, rendered into `web/profile.html`. |

**Success** — `302 Location: /profile?ok=saved` (`profile_ok`).

**Failure** — `302 Location: /profile?error=<code>`:

| `error` code | Meaning | i18n key |
|--------------|---------|----------|
| `name`       | Display name longer than 128 characters. | `profile_err_name` |
| `email`      | Email longer than 255 characters or syntactically invalid. | `profile_err_email` |
| `csrf`       | Missing/mismatched CSRF token. | `profile_err_csrf` |
| `db`         | Database error. | `profile_err_db` |

## GET /notifications

In-app notifications (roadmap item 11), guarded by `AuthFilter`. Renders the
reader's total unread count, up to 50 unread notifications and up to 20 recent
notifications, newest first. Each unread row has a CSRF-protected "mark read"
form; the page also offers "mark all read". The home page calls
`NotificationDAO.ensureOverdueAndCountUnread(userId)` once per render. The
idempotent overdue sweep and unread count share one connection. Public
catalogue facets and the upcoming list are cached for up to 90 seconds.

## POST /notifications

Marks notifications read. Requires a session user and a valid CSRF token;
otherwise redirects to `/index.html?auth=required` or
`/notifications?error=csrf`.

**Parameters**

| Name              | Required | Notes |
|-------------------|----------|-------|
| `action`          | yes      | `read` or `read_all`. |
| `notification_id` | for `read` | Positive `notifications.id`. Ownership is part of the UPDATE's WHERE clause, so another reader's id is a no-op. |
| `csrf`            | yes      | Session CSRF token, rendered into `web/notifications.html`. |

**Success** — `302 Location: /notifications?ok=read` or
`/notifications?ok=read_all`.

**Failure** — `302 Location: /notifications?error=<code>` with `csrf`,
`invalid` (unknown action or no matching unread notification for this reader) or `db`.

## GET /book

Renders a book detail page. No authentication is required to view it; borrow and
hold controls are rendered only for signed-in readers and post to `/loan` with a
CSRF token.

**Parameters**

| Name      | Required | Notes |
|-----------|----------|-------|
| `id`      | yes      | Positive `books.id`. Missing or invalid → `302 Location: /home.html`. |
| `isbn`    | no       | Displayed when the page is in its "not in catalogue" state. |
| `missing` | no       | When present, renders the "not in catalogue" state instead of looking up an id. |

The detail view shows title, author, ISBN, edition, call number, genre,
availability, the hold queue, related titles, and the borrow/hold/release
controls. An unknown `id` renders the same "not in catalogue" state.

## GET /isbn

Exact ISBN lookup. The value is validated as an ISBN-10/ISBN-13; a match
redirects to the book detail page.

**Parameters**

| Name   | Required | Notes |
|--------|----------|-------|
| `isbn` | yes      | Raw scanned or typed ISBN. |

**Success** — `302 Location: /book?id=<id>` when the ISBN is valid and found.

**Not found / invalid** — `302 Location: /book?isbn=<value>&missing=1`
(plus `invalid=1` for a malformed ISBN).

**Failure** — `302 Location: /home.html?error=db` on a database error.

## GET /healthz

Liveness probe (roadmap item 13). Answers `200` with
`{"status":"UP"}` and `Cache-Control: no-store`. It performs **no database
access**, so a database outage never makes the process look dead and never
triggers a container restart. Not rate-limited (the rate limiter only applies
to the credential paths). `pod.yaml` declares this endpoint as the app
container's `livenessProbe`, and `docker-compose.yml` probes it with `nc`
(the runtime image has no `curl`).

## GET /readyz

Readiness probe (roadmap item 13). Runs `SELECT 1` through the shared `Dao`
with a 3-second query timeout:

| Outcome | Status | Body |
|---------|--------|------|
| Pool hands out a connection and the query returns `1` | `200` | `{"status":"UP","db":"UP"}` |
| Pool exhausted / connection refused / query timeout | `503` | `{"status":"DOWN","db":"DOWN"}` |

`Cache-Control: no-store` is set on both outcomes. Not rate-limited. Use this
endpoint as a Kubernetes/load-balancer readiness probe; `podman kube play`
drops readiness probes, so `pod.yaml` relies on the app-side `WAIT_FOR_DB=1`
wait instead.

## GET /metrics

Prometheus text exposition (roadmap item 20), served by `MetricsServlet` with
`Content-Type: text/plain; version=0.0.4; charset=utf-8` and
`Cache-Control: no-store`. No metrics library is added; the body is written by
hand.

**Series**

| Series | Type | Labels / meaning |
|--------|------|------------------|
| `http_requests_total` | counter | `route` (bounded bucket), `status` (`1xx`…`5xx`, `other`). |
| `http_request_duration_seconds_bucket` | histogram | `le` = `0.01`, `0.025`, `0.05`, `0.1`, `0.25`, `0.5`, `1`, `2.5`, `5`, `+Inf`; plus `_count` and `_sum`. |
| `db_pool_active` | gauge | Connections checked out of the JNDI pool. |
| `db_pool_idle` | gauge | Idle pooled connections. |
| `db_pool_waiters` | gauge | Threads waiting for a connection. |
| `db_pool_max` | gauge | Configured `maxTotal` (25). |
| `app_uptime_seconds` | gauge | JVM/process uptime. |
| `jvm_memory_used_bytes{area="heap"}` | gauge | Heap used. |
| `jvm_memory_max_bytes{area="heap"}` | gauge | Heap max (`-1` when undefined). |
| `jvm_threads_live_threads` | gauge | Live threads. |

**Route labels are bounded.** `MetricsFilter` uses
`HttpServletRequest.getServletPath()` reduced to the application's known
routes, `/assets/*` for the static tree, and `/other` for anything else. The
full URI, query string and path parameters are never labels, so scanner 404s
cannot grow cardinality. Requests to `/metrics`, `/healthz` and `/readyz` are
excluded from the counters so scraping/probing does not dominate them.

**Pool gauges are best-effort.** Tomcat DBCP2 is in Tomcat's `lib/`, not the
WAR classpath, so the servlet reflects `getNumActive()`, `getNumIdle()`,
`getNumWaiters()` and `getMaxTotal()` on the looked-up `DataSource`. A missing
JNDI resource or a non-DBCP pool yields `NaN` for those gauges instead of
failing the scrape.

**Access control.** The endpoint is unauthenticated by default, like the
probes. Restrict it at the reverse proxy (allow only the Prometheus scraper,
deny everything else) **or** set `METRICS_TOKEN` on the app: when set, a
request must send `Authorization: Bearer <token>` (constant-time comparison)
or it receives `401` with `WWW-Authenticate: Bearer`. The token is never
logged. Do not expose `/metrics` on the public listener.

Example scrape:

```sh
curl -s http://localhost:8080/metrics | grep -E 'db_pool_(active|waiters|max)'
```

## Page mappings and filters

`CsrfTokenPageServlet` serves GET on `/index.html`, `/register.html`,
`/reset.html`, and `/reset_confirm.html`, replacing the `<!--CSRF-->` marker
with a per-session token and setting `Cache-Control: no-store`. These pages do
not require authentication. `HomeServlet`, `BookServlet`, `HistoryServlet`,
`ProfileServlet`, and `NotificationsServlet` render their templates the same
way (marker substitution on a fresh string per request).

`AuthFilter` protects `/home.html`, `/loan`, `/event`, `/history`, `/profile`,
and `/notifications`. `StaffFilter` protects `/admin` and `/admin/*`: a
signed-in session whose `role` is `staff` or `admin` passes, an unauthenticated
request is redirected to `/index.html?auth=required`, and any other role gets
`403` (mapped to `/error.html` in `web.xml`). Every other route above is public.

`web/WEB-INF/web.xml` declares `SecurityHeadersFilter` and `RateLimitFilter`
on `/*` (web.xml-declared filters run before annotation filters such as
`AuthFilter`). `/login`, `/login/totp`, `/register`, `/reset` and `/reset/confirm`
share one per-IP bucket (burst 10, refill 1 request/second). An empty bucket
returns `429 Too Many Requests`.

By default only the socket address is used. Behind a reverse proxy, set
`TRUSTED_PROXIES` or `-Dtrusted.proxies` to comma-separated proxy IP literals
(e.g. `10.0.0.2,10.0.0.3`). The public edge must replace incoming
`X-Forwarded-For` with the observed client IP and internal proxies must append
their peer IP. Only a trusted peer enables the right-to-left scan, which stops
at the first untrusted hop. Limit access to Tomcat to the proxies. With multiple
JVMs, enforce the same combined per-client limit at the shared edge before load
balancing: the application's buckets are per process.

`MetricsFilter` (`@WebFilter("/*")`) records the request
counters and latency histogram exposed at `/metrics`; it skips `/metrics`,
`/healthz` and `/readyz`.

`SecurityHeadersFilter` sends the same strict Content-Security-Policy on every
response (including short-circuited ones):

```
default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:;
font-src 'self'; connect-src 'self'; form-action 'self'; base-uri 'none';
object-src 'none'; frame-ancestors 'none'
```

`img-src data:` is required for the `data:image/svg+xml` backgrounds in the
stylesheets. All page scripts live in `web/assets/*.js` (including the
pre-paint `enter.js` loaded in `<head>`), so no `'unsafe-inline'` is needed;
`X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, and
`Referrer-Policy: no-referrer` are kept alongside.

Session hardening (`web.xml` + `SessionAgeFilter`):

- `<session-config>` sets a 30-minute idle timeout, `tracking-mode COOKIE`
  (no URL rewriting), `http-only true`, and `secure false` — the Secure flag is
  intentionally off for the plain-HTTP dev toolchain and **must be flipped at
  the TLS terminator** (it cannot be env-driven in `web.xml`).
- `SessionAgeFilter` (`@WebFilter("/*")`) enforces an absolute cap on top of
  the idle timeout. `LoginServlet` stores `login_at` (`Instant`) on successful
  login; an authenticated session older than `SESSION_MAX_AGE_MINUTES`
  (default `480` = 8 hours, read once at startup) is invalidated and the
  request is redirected to `/index.html?auth=expired`
  (`msg_auth_expired`). Unauthenticated requests pass through; an
  authenticated session missing `login_at` fails closed (expired).

## Notes

- The POST servlets set `request.setCharacterEncoding("UTF-8")` before reading
  parameters so non-ASCII usernames are decoded correctly.
- Error codes are surfaced to the user via the i18n string table in
  `web/assets/i18n.js`; the mappings live in the external page scripts
  (`web/assets/login.js`, `web/assets/register.js`,
  `web/assets/reset_confirm.js`, and the server-rendered home page).

## POST /login (staff two-factor branch)

Roadmap item 17 changes the success path for privileged accounts. After the
username/password and lockout checks pass, if the account's `role` is `staff`
or `admin` **and** `users.totp_enabled = 1`, no authenticated session is
created. Instead the pre-login session is invalidated, a fresh session carries
only `pending_2fa_user_id` and `pending_2fa_at`, and the response is
`302 Location: /login/totp`. A reader, or a staff account without confirmed
TOTP, still gets the normal `/home.html` redirect with `user`, `user_id`,
`role` and `login_at` on the session.

## GET /login/totp

Renders `web/totp.html` (CSRF token injected) when a live pending state exists
(younger than 5 minutes). Without a pending state it redirects to
`/index.html?auth=required`; an expired one is cleared and redirects to
`/index.html?auth=expired`; an already-authenticated session goes to
`/home.html`. The route is rate-limited like the other credential endpoints.

## POST /login/totp

**Parameters**

| Name     | Required | Notes |
|----------|----------|-------|
| `code`   | yes      | 6-digit TOTP code from the authenticator app. |
| `action` | no       | `cancel` clears the pending state and redirects to `/index.html`. |
| `csrf`   | yes      | Session CSRF token, rendered into `web/totp.html`. |

The code is verified with RFC 6238 HMAC-SHA1, 6 digits, 30-second steps and a
±1 step window. The matched counter is persisted to
`users.totp_last_used_step`; a code at or below the stored counter is rejected
as a replay (the conditional UPDATE also makes two concurrent submissions
safe). On success the pending session is invalidated and a fresh session gets
`user`, `user_id`, `role` and `login_at`, then the response is
`302 Location: /home.html`.

**Failure** — `302 Location: /login/totp?error=<code>`:

| `error` code | Meaning | i18n key |
|--------------|---------|----------|
| `1`          | Wrong or malformed code. | `totp_err_code` |
| `replay`     | Code already used (counter not advanced). | `totp_err_replay` |
| `csrf`       | Missing/mismatched CSRF token. | `totp_err_csrf` |
| `db`         | Database error. | `totp_err_db` |

An expired pending state redirects to `/index.html?auth=expired`
(`msg_auth_expired`). Codes and secrets are never logged.

## GET /admin

Staff console (roadmap item 12), guarded by `StaffFilter` and re-checked in the
servlet. Renders `web/admin.html` for one section:

| `section` | Content |
|-----------|---------|
| `books` (default) | The 50 most recent catalogue rows plus the add-book form. |
| `events` | Upcoming events plus the create-event form. |
| `loans` | Up to 50 active loans (loan id, reader username, title, due date) plus the staff-return form. |
| `audit` | The 50 most recent `audit_log` rows. |

Unknown section values fall back to `books`. The page is `Cache-Control:
no-store` and carries the session CSRF token in every form.

## POST /admin

**Parameters**

| Name      | Required | Notes |
|-----------|----------|-------|
| `action`  | yes      | `add_book`, `create_event` or `return_loan`. |
| `csrf`    | yes      | Session CSRF token. |
| `title` / `author` / `isbn` / `call_number` / `subject` / `edition` / `total_count` | for `add_book` | Title (≤255) and author (≤128) required; ISBN ≤32, call number ≤64, subject ≤128, edition ≤64; copies default 1. `available_count` starts equal to `total_count`. |
| `title` / `body` / `starts_at` / `capacity` | for `create_event` | Title ≤255 required; body ≤2000; `starts_at` is a future `yyyy-MM-ddTHH:mm` in `APP_TIME_ZONE` (default `Asia/Shanghai`); capacity 0 means unlimited. |
| `loan_id` | for `return_loan` | Positive `loans.id`; the return runs the same availability/hold-reservation branch as a reader return. |

Set `APP_TIME_ZONE` to the same IANA zone on every app instance. Event
`DATETIME` values are campus wall times, not UTC. Choose the zone matching
existing rows before deploying; changing it reinterprets those rows. Skipped
or repeated daylight-saving times are rejected. Event comparisons, notification
times and audit times use the campus zone regardless of JVM or DB defaults.
A committed `create_event` invalidates the home-page events cache on that instance.

Each mutation and its `audit_log` row share one transaction where practical
(`book.create`, `event.create`, `loan.return`); an audit failure is logged and
never rolls the business action back. The actor id and role come from the
session, never from a parameter.

**Success** — `302 Location: /admin?section=<section>&ok=<book|event|returned>`.

**Failure** — `302 Location: /admin?section=<section>&error=<code>` (or
`/admin?error=csrf` / `/admin?error=invalid`):

| `error` code | Meaning |
|--------------|---------|
| `title`, `author`, `isbn`, `call_number`, `subject`, `edition`, `count` | Add-book validation. |
| `body`, `starts`, `capacity` | Create-event validation. |
| `dup` | Duplicate ISBN (`uq_books_isbn`). |
| `not_on_loan` | The loan id is unknown or already returned. |
| `csrf`, `invalid`, `db` | CSRF failure, unknown action, database error. |

## GET/POST /admin/totp

TOTP enrollment for staff (roadmap item 17), guarded by `StaffFilter`. GET
renders `web/admin_totp.html`: while `totp_enabled = 0` it shows the
`otpauth://totp/...` provisioning URI and the Base32 secret generated for this
session, plus a confirmation form. Once enabled it shows only the enabled
notice — the stored secret is never rendered again. POST `action=confirm` with
`code` and `csrf` verifies one code before setting `totp_secret` and
`totp_enabled = 1`; the audit row is `totp.enroll` (no secret, no code).

**Success** — `302 Location: /admin/totp?ok=enabled`.

**Failure** — `302 Location: /admin/totp?error=<code>` with `code` (wrong
code), `expired` (no pending secret), `invalid`, `csrf` or `db`.
