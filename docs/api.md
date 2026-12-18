# API Reference

Campus Library exposes the HTTP endpoints below, implemented as Jakarta Servlets
under `src/groupwork/auth/`, `src/groupwork/home/`, and `src/groupwork/security/`.
Most responses are HTTP 302 redirects back to the HTML pages; there is no JSON
API. Request bodies are `application/x-www-form-urlencoded`.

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
| GET | `/book` | `BookServlet` | Render a book detail page. |
| GET | `/isbn` | `IsbnServlet` | ISBN exact lookup, redirecting to `/book`. |

## POST /login

Authenticates a reader against the `users` table.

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

Starts a password reset. Given a username OR email, issues a
single-use, 30-minute reset token and delivers the reset link.

**Parameters**

| Name         | Required | Notes |
|--------------|----------|-------|
| `identifier` | yes      | A username or email; matched against `users.username` OR `users.email`. |
| `csrf`       | yes      | Session CSRF token, server-rendered into `web/reset.html`. |

**Security**

- Only the SHA-256 hash of the token is stored (`password_reset_tokens.token_hash`);
  the raw token travels only in the reset link.
- The response is identical whether or not the account exists
  (`/reset.html?sent=1`), so this endpoint cannot enumerate readers. The
  unknown-identifier branch still pays one BCrypt check to equalize timing.
- **Delivery is config-gated and not implemented as SMTP.** When
  `MAIL_SMTP_HOST` (env) or `mail.smtp.host` (system property) is unset, the
  servlet logs the reset URL via structured `kv(...)` logging (dev mode) and
  returns a generic message. Wiring a real sender behind `MailConfig.smtpHost()`
  is the only change a deployment needs to actually deliver mail; no mail SDK
  is added to `pom.xml`.

**Success** — `302 Location: /reset.html?sent=1` (generic, always).

**Failure** — `302 Location: /reset.html?error=<code>` with `empty` (blank
identifier) or `db` (database outage).

## POST /reset/confirm

Completes a password reset. Verifies the token (exists, unexpired, unused),
applies the same `PasswordPolicy` as register/login, stores the BCrypt hash,
and marks the token single-use.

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
| `event_not_found` | The event id does not exist. |
| `already_rsvp` | The reader already registered for this event. |
| `not_rsvp` | Cancel requested without an existing registration. |
| `invalid` | Unknown action or invalid `event_id`, or a CSRF failure. |
| `db` | Database error. |

Capacity `0` means unlimited. A successful RSVP/cancel invalidates the
home-page events cache so `registered_count` refreshes immediately.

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

## Page mappings and filters

`CsrfTokenPageServlet` serves GET on `/index.html`, `/register.html`,
`/reset.html`, and `/reset_confirm.html`, replacing the `<!--CSRF-->` marker
with a per-session token and setting `Cache-Control: no-store`. These pages do
not require authentication.

`web/WEB-INF/web.xml` declares `SecurityHeadersFilter` and `RateLimitFilter`
on `/*` (web.xml-declared filters run before annotation filters such as
`AuthFilter`). The rate limiter applies to POST `/login`, `/register`, `/reset`,
and `/reset/confirm`, answering `429 Too Many Requests` when a client IP's
bucket is empty.

## Notes

- The POST servlets set `request.setCharacterEncoding("UTF-8")` before reading
  parameters so non-ASCII usernames are decoded correctly.
- Error codes are surfaced to the user via the i18n string table in
  `web/assets/i18n.js`; the mappings live in the page scripts
  (`web/index.html`, `web/register.html`, `web/home.html`).
