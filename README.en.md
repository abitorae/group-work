# Campus Library — Reader Services Portal

> This README is in English. 中文版本见 [README.md](README.md).
>
> ADRs and API reference live in [docs/](docs/).

**Campus Library / 校园图书馆** — a library service portal for faculty and students

A Java login/registration servlet app (Jakarta Servlet 6.0, Tomcat 10) backed by MariaDB 11,
containerized and deployable with **docker-compose** or **podman kube play**. The UI uses a warm
paper + library-green theme, serif display type, and a catalogue-card brand mark.

## Features

- Login form (`web/index.html`) + login servlet (`/login`) validating against MariaDB
- Registration form (`web/register.html`) + servlet (`/register`) with a server-side NIST 800-63B-aligned password policy (>=8 chars, rejects common breached passwords, no composition rules, no 72-byte cap) and BCrypt hashing (long passwords are SHA-256 pre-hashed)
- Reader home page (`/home.html`) reached after a successful login, server-rendered by `HomeServlet` and guarded by `AuthFilter`
- Shared error page (`web/error.html`, mapped in `web/WEB-INF/web.xml` for 404 / 500 / uncaught exceptions)
- Maven WAR build (`target/ROOT.war`, deployed as `/` on Tomcat 10)
- Two images: app (`Dockerfile`, Tomcat + headless JRE) and db (`Dockerfile.db`, MariaDB 11 + seeded schema)
- Two equivalent deployment paths: `docker-compose.yml` and `pod.yaml`
- CI: GitHub Actions builds and pushes the app image to GHCR

## Logging

The app uses SLF4J + logback to emit **structured JSON logs** (one JSON object per line, with fields such as `event`, `username`, `client_ip`, and `error_code`). Auth events (login success/failure, account lockout, logout, CSRF validation failure, registration) include the client IP so they can feed future rate-limiting. Config: `src/main/resources/logback.xml`.

## UI / Design

All static assets live under `web/`, which is also the WAR's webcontent root (see
`warSourceDirectory` in `pom.xml`):

```
web/
├── index.html register.html home.html error.html   # the 4 pages (login / register / reader home / error)
├── favicon.ico                                     # site icon
├── css/main.css                                    # page styles (warm paper + library green)
├── assets/system.css                               # design-system base styles
├── assets/motion.css / motion.js                   # entrance + micro-motion
└── WEB-INF/web.xml                                 # error-page mapping
```

**Theme**: warm paper background (`#f3ede0`), library-green primary, serif display type, catalogue
cards and book-spine ornament; the brand mark is an open book ("校园图书馆 / Campus Library").

## Repository layout

```
group-work/
├── src/groupwork/auth/    # Servlets (LoginServlet, RegisterServlet)
├── src/groupwork/db/      # DB helper (Dao)
├── web/                   # 4 pages + css/ + assets/ (design kit) + favicon.ico + WEB-INF/web.xml
├── db/schema.sql          # Idempotent schema (no login account seeded; create the first via /register)
├── Dockerfile             # App image: Maven build → Tomcat 10 + headless JRE 21
├── Dockerfile.db          # DB image: mariadb:11 + db/schema.sql
├── docker-compose.yml     # db + app, healthcheck, DB_URL=jdbc:mariadb://db:3306/groupwork
├── pod.yaml               # podman-native equivalent (Pod spec; podman kube play supports only livenessProbe)
├── entrypoint.sh          # Container entrypoint: export DB env, wait for DB (optional), exec catalina.sh run
├── .env.example           # Environment variable template (the Compose CLI reads .env for ${VAR} interpolation)
├── .dockerignore          # Build-context exclusions
├── pom.xml                # Maven (war, Java 21, jakarta.servlet-api, mariadb-java-client, jbcrypt)
├── podman.md              # Podman usage notes (Chinese)
└── .github/workflows/build.yml   # Build + push to GHCR (push to main + nightly)
```

> **`target/` is the Maven build-output directory — do not commit it and do not serve it as static
> content.** Its `ROOT/` and `ROOT.war` may be stale. Deploy by building the image with `Dockerfile`,
> or run `mvn clean package` locally first.

## Prerequisites

- **Local build:** Java 21 (JDK) and Maven 3.9+
- **Containerized run:** Docker (with `docker compose`) **or** Podman (with `podman kube play`)

## Local build (non-container)

```sh
mvn clean package  # -> target/ROOT.war (and exploded target/ROOT)
```

The app connects to the **external** MariaDB through a Tomcat **JNDI DataSource** (a
container-managed connection pool) instead of calling `DriverManager` per request. The
connection settings live in `web/META-INF/context.xml` under
`<Resource name="jdbc/groupwork">` (dev defaults below); `src/groupwork/db/Dao.java` does a
single cached `java:comp/env/jdbc/groupwork` lookup, and all SQL stays parameterized.

`DB_URL` / `DB_USER` / `DB_PASSWORD` are still used by the container entrypoint's
"wait for the DB port" probe (`mvn package` itself does not need them; defaults shown below):

```sh
export DB_URL="jdbc:mariadb://127.0.0.1:3306/groupwork"
export DB_USER="groupwork"
export DB_PASSWORD="groupwork_pw"
```

**Overriding connection settings in production (bare Tomcat / non-container only):** JNDI
resources cannot read environment variables. For a non-container deploy, redeclare the same
`<Resource name="jdbc/groupwork">` in a host-level
`$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` (Tomcat prefers it over the WAR's
`META-INF/context.xml`) with the real `url` / `username` / `password`. Never ship real
secrets in the WAR or commit them. Example:

```xml
<!-- $CATALINA_BASE/conf/Catalina/localhost/ROOT.xml -->
<Context>
    <Resource name="jdbc/groupwork" auth="Container"
              type="javax.sql.DataSource"
              driverClassName="org.mariadb.jdbc.Driver"
              url="jdbc:mariadb://db:3306/groupwork"
              username="groupwork" password="REAL_PASSWORD"
              maxTotal="10" maxIdle="5" maxWaitMillis="5000"/>
</Context>
```

> Note: the WAR default `url` is `localhost:3306`, which suits a local Tomcat. **Container
> deploys need no manual `ROOT.xml`**: both `docker-compose.yml` and `pod.yaml` set
> `DB_JNDI_RESOURCE=1`, and `entrypoint.sh` generates
> `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` from `DB_URL` / `DB_USER` /
> `DB_PASSWORD` before starting Tomcat (host `db` in compose, `127.0.0.1` inside the
> Podman pod). Only stand-alone Tomcat deploys need the manual override above.

The app expects a `groupwork` database with a `users` table. Initialize it from `db/schema.sql`:

```sh
mariadb -u root -p < db/schema.sql
```

Then deploy `target/ROOT.war` to a local Tomcat 10 and open <http://localhost:8080/>.

## Run with Docker (compose)

```sh
docker compose up -d --build
# schema.sql seeds no login account. On a fresh deploy, register one first
# (choose your own password; it must satisfy the NIST 800-63B policy), then log
# in. Both /register and /login validate CSRF. The token is server-rendered
# into the page (the <!--CSRF--> marker), so first GET the page with a cookie
# jar, keep the session cookie, extract the hidden csrf value, and send it with
# each POST:
BASE=http://localhost:8080
JAR=$(mktemp)
CSRF=$(curl -s -c "$JAR" "$BASE/register.html" | sed -n 's/.*name="csrf" value="\([^"]*\)".*/\1/p')

curl -i -b "$JAR" -c "$JAR" \
  --data-urlencode "username=alice" \
  --data-urlencode "password=Choose-A-Strong-Secret-123" \
  --data-urlencode "confirm_password=Choose-A-Strong-Secret-123" \
  --data-urlencode "csrf=$CSRF" \
  "$BASE/register"
# expect: 302 Location: /index.html?registered=1

CSRF=$(curl -s -b "$JAR" -c "$JAR" "$BASE/index.html" | sed -n 's/.*name="csrf" value="\([^"]*\)".*/\1/p')
curl -i -b "$JAR" -c "$JAR" -L \
  --data-urlencode "username=alice" \
  --data-urlencode "password=Choose-A-Strong-Secret-123" \
  --data-urlencode "csrf=$CSRF" \
  "$BASE/login"
# expect: 302 Location: /home.html, then a 200 home page rendered for alice
# This smoke test sends only four requests, well under RateLimitFilter's per-IP
# burst of 10. The session cookie is SameSite=Lax (web/META-INF/context.xml),
# which is fine here because every request uses the same origin.
```

Teardown:

```sh
docker compose down        # add -v to also drop the db-data volume
```

**Database credentials** come from `docker-compose.yml` (and `Dockerfile.db`): database/user `groupwork`, password `groupwork_pw`. **schema.sql no longer seeds any login account** (the old built-in `admin` / `ChangeMe-Strong-2026!` was removed so no deployment ships a publicly known credential); create the first account via `/register`, or with a one-off migration that writes a BCrypt hash. `docker-compose.yml` reads DB/app passwords from `.env` via `${VAR}` interpolation: run `cp .env.example .env` first (defaults work for dev); override in production and keep real secrets out of version control. The database is published on host port **3307** (`3307:3306`), so a local client can connect to `localhost:3307`.

## Run with Podman (kube play)

```sh
podman build -f Dockerfile    -t groupwork-app:latest .
podman build -f Dockerfile.db -t groupwork-db:latest .
podman kube play pod.yaml
```

Teardown:

```sh
podman kube down pod.yaml
```

A Pod has no `depends_on`; `podman kube play` supports only `livenessProbe` (`startupProbe` / `readinessProbe` are silently dropped), so `pod.yaml` declares no probes and db readiness is handled app-side: the `app` container sets `WAIT_FOR_DB=1`, and the app image ships `netcat-openbsd` so `entrypoint.sh`'s `nc` probe actually waits for the DB port before starting Tomcat. The db is reached at `127.0.0.1:3306` **inside the pod** (containers share the pod network namespace), so `pod.yaml` sets `DB_URL=jdbc:mariadb://127.0.0.1:3306/groupwork`, unlike the compose service name `db`. The Podman `db-data` volume is a `persistentVolumeClaim` (`claimName: groupwork-db-data`): `podman kube play` backs it with a Podman-managed named volume, so rootless users need no sudo, no pre-created directory, and no path edits — it just works out of the box. The data survives pod stop and `podman kube down`; only `podman volume rm groupwork-db-data` removes it (see `podman volume ls`). For production / real Kubernetes, switch to a `hostPath` (e.g. root-owned `/var/lib/groupwork/db-data`, requires sudo) or a real PV/PVC — see `podman.md` for details.

## Configuration

| Variable      | Default                                       | Used by      | Notes                              |
|---------------|-----------------------------------------------|--------------|------------------------------------|
| `DB_URL`      | `jdbc:mariadb://127.0.0.1:3306/groupwork`     | Entrypoint / JNDI | Used by `entrypoint.sh` to wait for the DB port and as the generated JNDI `ROOT.xml` `url` (compose uses `db:3306`, Podman `127.0.0.1:3306`) |
| `DB_NAME`     | `groupwork`                                   | Informational | Exported by `entrypoint.sh`; read by neither the app nor the db image |
| `DB_USER`     | `groupwork` (compose: from `.env`)            | Entrypoint / Db / JNDI | MariaDB application user and JNDI `username`; compose interpolates `${DB_USER:?}` / `${MARIADB_USER:?}` |
| `DB_PASSWORD` | `groupwork_pw` (compose: from `.env`)         | Entrypoint / Db / JNDI | MariaDB application user password and JNDI `password`; compose interpolates `${DB_PASSWORD:?}` / `${MARIADB_PASSWORD:?}` and fails if `.env` is missing |
| `DB_JNDI_RESOURCE` | `1` (compose / pod.yaml); unset = off    | Entrypoint   | When `1`, `entrypoint.sh` generates `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml`; standalone `docker run` / `podman run` need not set it (WAR `context.xml` applies) |
| `CATALINA_BASE` | `/etc/tomcat10` (image ENV)                | Tomcat / Entrypoint | Where the generated ROOT.xml is written; compose / pod.yaml set it explicitly to match the Dockerfile |
| `WAIT_FOR_DB` | `1` (compose / pod.yaml); unset = no wait     | Entrypoint   | Set to `1` to `nc`-wait for the DB port before starting Tomcat; standalone `docker run` / `podman run` must set it |

`docker compose` maps the database to host port `3307` (`3307:3306`), so a local DB client can connect to `localhost:3307`; containers still talk to each other over the service name `db:3306`. The Compose CLI reads `.env` for `${VAR}` interpolation: `docker-compose.yml` references all DB/app passwords as `${VAR:?…}`, so run `cp .env.example .env` first; `.env.example` ships working dev defaults.

## Testing

The Maven test suite (`mvn test`) covers the auth code path:

- **Unit tests** (no container, always run): `PasswordPolicyTest` exercises every
  password rule (min length, NUL/whitespace rejection, breached-blocklist
  case-insensitivity, and the BCrypt 72-byte pre-hash boundary); `UserDAOUnitTest`
  uses Mockito to verify the DAO SQL and the lockout math against a mocked
  connection.
- **Integration tests** (Testcontainers, need Docker): `UserDAOIT` runs the DAO
  against a real MariaDB pulled by Testcontainers — insert/find round-trip,
  duplicate-key rejection, lockout after N failures, and reset. These are
  **container-gated**: without a Docker daemon they are skipped (via a JUnit
  assumption), never failed. CI has Docker and runs them; a local machine may not.
- **Servlet-level auth-flow tests** are a documented TODO (`AuthFlowServletIT`,
  disabled) — they need reflection-injected DAOs or an embedded servlet container.

Run the suite with the portable toolchain:

```sh
mvn -o clean test -DfailIfNoTests=false
```

Container-based tests require Docker (Testcontainers pulls `mariadb:11`); the
pure unit tests do not.

## CI

`.github/workflows/build.yml` builds the app image and pushes it to GHCR on every push to `main` and on a nightly cron (`0 2 * * *`):

```
ghcr.io/abitorae/group-work:latest
```

## Feature roadmap

> What the portal does today and its single biggest gap: the `loans` table is **read-only** in code — `LoanDAO` only queries, never inserts or updates — so the portal displays loans it can never create, return, or renew, and the UI copy already promises renewal.

**MUST (the portal cannot circulate books yet)**

1. **Checkout flow.** A reader sees available copies but has no way to borrow; loan rows only come from the schema seed. New `CheckoutServlet`, `LoanDAO` insert with `due_date` and an active-loan guard, decrement `books.available_count`, home-page rows, i18n keys. Medium.
2. **Return flow.** `returned_at` exists but nothing sets it, so availability never recovers. `LoanDAO` update plus a return servlet, increment `available_count`. Small-medium, depends on 1.
3. **Renewal.** The UI already promises it but no code exists. `LoanDAO` due-date update with a not-overdue and once-only guard. Small, depends on 1.
4. **Overdue handling.** `due_date` is displayed but never evaluated; an overdue loan shows no state and renewal is not blocked. Small, depends on 1.
5. **Password reset via email.** `users.email` is never collected and there is no recovery path. Register email field, a reset servlet with a token, and an SMTP dependency. Medium, shares email infra with 11.

**SHOULD**

6. **Holds/reservations for out-of-stock titles.** New `holds` table and `HoldDAO`. Large, depends on 1.
7. **Book detail page** with cover, ISBN, and holdings. New `BookServlet` plus book page, `CatalogDAO` lookup, `cover_url` column. Medium.
8. **Search pagination and subject facets**; the current search is limited to 50 rows with no offset. Medium.
9. **ISBN exact lookup**; the unique `isbn` column is seeded but never matched by search. Small.
10. **Event RSVP with capacity.** New `event_registrations` table and `capacity` column. Medium.
11. **Notification channel**, in-app first and email later. New `notifications` table and home-page badge. Medium to large, depends on 4, 6, 10.
12. **Admin/staff console** to add books, create events, and process returns, plus a staff-action audit log. The currently unused `role` column is its natural consumer. Large, depends on 1 and 2.
13. **Health/readiness endpoint** for the app, since `podman kube play` drops Kubernetes probes. Small.
14. **Content-Security-Policy header**, blocked today only by inline scripts that should move to external files. Medium.
15. **Session hardening**: explicit timeout, absolute cap, and Secure flag at the TLS terminator. Small.
16. **Load test** for the class-time burst profile against the 25-connection pool. Small.

**NICE TO HAVE**

17. **TOTP two-factor auth** for staff, once the admin console exists. Medium, depends on 12.
18. **Reading history** derived from returned loans. Small, depends on 2.
19. **Profile page** that gives the dead `display_name` and `email` columns a consumer. Small-medium, depends on 5.
20. **Metrics endpoint and structured log shipping** so ops can see pool exhaustion and burst latency. Medium, depends on 13.

**Rejected (one line each):** a REST/JSON API layer (ADR 0002 rejects frameworks at this scale; no external consumer); an English i18n toggle (already complete in `web/assets/i18n.js`); a full-text search engine such as Elasticsearch (indexed LIKE plus pagination is sufficient at this scale); fines/fees (no billing channel in this repo); external cover-image APIs (a `cover_url` column populated via the admin console is simpler); the Secure cookie flag (intentionally off for the plain-HTTP dev toolchain, documented in `web/META-INF/context.xml`).

**Contradiction note:** an earlier audit claimed the unused `role` column was removed, but `db/schema.sql` still declares it; item 12 is its natural consumer, or it should be dropped in a migration. Verified against the current `db/schema.sql`: the `role` column is still present.

**References:** circulation and OPAC behavior follow the Koha circulation and OPAC manual; authentication and session hardening follow the OWASP authentication and session-management cheat sheets.

## Notes / known gaps

- Passwords are stored as **BCrypt** hashes (`cost=10`); plaintext rows left by older builds are transparently upgraded on the first successful login.
- Database connections use a **JNDI DataSource pool** (Tomcat DBCP2, `maxTotal=10`) instead of a new `DriverManager` connection per request. Connection settings live in `web/META-INF/context.xml`; container deploys (compose / podman) auto-generate `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` via `entrypoint.sh` when `DB_JNDI_RESOURCE=1`, while bare Tomcat deploys still create it manually.
- `web/WEB-INF/web.xml` only declares error pages (servlets are registered via `@WebServlet`).
- `home.html` is the reader home page, guarded by `AuthFilter` and server-rendered by `HomeServlet`: the username is read from the session (never a query parameter), and the page shows catalogue search (`?q=`), the reader's active loans, and upcoming events. An unauthenticated request is redirected to `/index.html?auth=required`.
- `target/` must not be committed or served directly (see the warning above).
