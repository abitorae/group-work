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

**Success**

`302 Location: /home.html?user=<url-encoded username>`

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

**Password policy** (server-side, mirrors the client checklist in `web/register.html`):

1. At least **8 characters**.
2. At most **72 UTF-8 bytes** — BCrypt only consumes the first 72 bytes, so longer
   input is rejected rather than silently truncated. NUL bytes are rejected.
3. At least one **uppercase** letter (`A`–`Z`).
4. At least one **lowercase** letter (`a`–`z`).
5. At least one **digit** (`0`–`9`). Symbols are allowed.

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
| `weak`       | Password fails the policy above. | `reg_err_weak` — "密码需为 8 个字符以上（UTF-8 不超过 72 字节），且包含大写字母、小写字母和数字" / "Password must be at least 8 characters (no more than 72 UTF-8 bytes) and include an uppercase letter, a lowercase letter, and a number" |
| `match`      | `password` ≠ `confirm_password`. | `reg_err_match` — "两次输入的密码不一致！" / "Passwords do not match!" |
| `db`         | Database error during INSERT (non-duplicate). | `reg_err_db` — "服务暂时不可用，请稍后再试" / "Service temporarily unavailable. Please try again later." |

`GET /register` redirects to `/register.html`.

## Notes

- Both servlets set `request.setCharacterEncoding("UTF-8")` before reading
  parameters so non-ASCII usernames are decoded correctly.
- Error codes are surfaced to the user via the i18n string table in
  `web/assets/i18n.js`; the mapping lives in the page scripts
  (`web/index.html`, `web/register.html`).
