# API Reference

Campus Library exposes two HTTP endpoints, both implemented as Jakarta Servlets
(`src/groupwork/auth/`). All responses are HTTP 302 redirects back to the HTML
pages; there is no JSON API. Request bodies are `application/x-www-form-urlencoded`.

## POST /login

Authenticates a reader against the `users` table.

**Parameters**

| Name       | Required | Notes |
|------------|----------|-------|
| `username` | yes      | Matched against `users.username` (case-insensitive `_ci` collation). |
| `password` | yes      | Checked against the stored BCrypt hash, or the legacy plaintext row (which is transparently rehashed on success). |
| `csrf`     | yes      | Session CSRF token. The login page ships it server-rendered in the hidden `csrf` input (no JS needed); a client must send the cookie jar from `GET /csrf` (or the server-rendered token) along with this field. |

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
| `csrf`             | yes      | Session CSRF token. The register page ships it server-rendered in the hidden `csrf` input (no JS needed); a client must send the cookie jar from `GET /csrf` (or the server-rendered token) along with this field. |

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

## Notes

- Both servlets set `request.setCharacterEncoding("UTF-8")` before reading
  parameters so non-ASCII usernames are decoded correctly.
- Error codes are surfaced to the user via the i18n string table in
  `web/assets/i18n.js`; the mapping lives in the page scripts
  (`web/index.html`, `web/register.html`).
