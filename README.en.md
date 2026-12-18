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
- Reader home page (`/home.html`) reached after a successful login, server-rendered by `HomeServlet` and guarded by `AuthFilter`; supports catalogue search, genre/author facets, available-only filtering, and pagination (20 per page by default)
- Circulation (`/loan`): checkout, return, renewal, and overdue state; `LoanRecord.isOverdue()` drives the overdue display and blocks renewal
- Holds/reservations: out-of-stock titles can be queued (`HoldDAO`, `holds` table); `/loan` exposes `hold` / `release_hold`
- Book detail page (`/book`): holdings, availability, related titles, and borrow/hold entry points
- ISBN exact lookup (`/isbn`) redirecting to the book detail page
- Event RSVP (`/event`) with capacity, sign-up, and cancellation
- Email password reset (`/reset` and `/reset/confirm`, single-use 30-minute token)
- Bilingual zh/en toggle (`web/assets/i18n.js`), per-IP rate limiting (`RateLimitFilter`), and security response headers (`SecurityHeadersFilter`)
- Logout (`/logout`)
- Shared error page (`web/error.html`, mapped in `web/WEB-INF/web.xml` for 404 / 500 / uncaught exceptions)
- Maven WAR build (`target/ROOT.war`, deployed as `/` on Tomcat 10)
- Two images: app (`Dockerfile`, Tomcat + headless JRE) and db (`Dockerfile.db`, MariaDB 11 + seeded schema)
- Two equivalent deployment paths: `docker-compose.yml` and `pod.yaml`
- CI: GitHub Actions runs tests, builds both images, Trivy scan, SBOM generation, and GHCR push (details below)

## Logging

The app uses SLF4J + logback to emit **structured JSON logs** (one JSON object per line, with fields such as `event`, `username`, `client_ip`, and `error_code`). Auth events (login success/failure, account lockout, logout, CSRF validation failure, registration) include the client IP so they can feed future rate-limiting. Config: `src/main/resources/logback.xml`.

## UI / Design

All static assets live under `web/`, which is also the WAR's webcontent root (see
`warSourceDirectory` in `pom.xml`):

```
web/
├── index.html                    # login page (CSRF injected by CsrfTokenPageServlet)
├── register.html                 # registration page (includes email field)
├── reset.html                    # request a password reset
├── reset_confirm.html            # set a new password (token from the reset link)
├── home.html                     # reader home page (server-rendered by HomeServlet)
├── book.html                     # book detail page (server-rendered by BookServlet)
├── error.html                    # shared error page (404 / 500 / uncaught exceptions)
├── favicon.ico                   # site icon
├── css/main.css                  # page styles (warm paper + library green)
├── assets/system.css             # design-system base styles
├── assets/motion.css / motion.js # entrance + micro-motion
├── assets/i18n.js                # zh/en string toggle (localStorage + langchange event)
├── META-INF/context.xml          # Tomcat context: SameSite cookie + JNDI DataSource
└── WEB-INF/web.xml               # error-page mappings + SecurityHeadersFilter / RateLimitFilter declarations
```

`index.html`, `register.html`, `reset.html`, and `reset_confirm.html` are server-rendered with a CSRF token by `CsrfTokenPageServlet`; `home.html` and `book.html` are rendered by `HomeServlet` and `BookServlet`; the remaining static assets are served directly by the container.

**Theme**: warm paper background (`#f3ede0`), library-green primary, serif display type, catalogue
cards and book-spine ornament; the brand mark is an open book ("校园图书馆 / Campus Library").

## Repository layout

```
group-work/
├── src/groupwork/auth/     # LoginServlet, RegisterServlet, LogoutServlet, ResetPasswordRequestServlet, ResetPasswordServlet, Csrf, CsrfTokenPageServlet, AuthFilter, ClientIp, PasswordPolicy, MailConfig, ResetToken
├── src/groupwork/db/       # Dao, UserDAO, CatalogDAO, LoanDAO, HoldDAO, EventDAO
├── src/groupwork/home/     # HomeServlet, BookServlet, IsbnServlet, LoanServlet, EventServlet, Isbn
├── src/groupwork/security/ # SecurityHeadersFilter, RateLimitFilter
├── src/test/java/          # 19 test classes (unit + Testcontainers integration)
├── src/main/resources/     # logback.xml + breached-passwords.txt
├── web/                    # 7 pages + css/ + assets/ + favicon.ico + META-INF/context.xml + WEB-INF/web.xml
├── db/schema.sql           # Idempotent schema (users / books / loans / events / holds / event_rsvps / password_reset_tokens; no login account seeded; create the first via /register)
├── db/schema.cnf           # DB client init config (UTF-8)
├── docs/adr/               # Architecture decision records 0001–0004
├── docs/api.md             # HTTP endpoint reference
├── README.en.md            # English README (kept consistent with this file)
├── Dockerfile              # App image: Maven build → Tomcat 10 + headless JRE 21
├── Dockerfile.db           # DB image: mariadb:11 + db/schema.sql
├── docker-compose.yml      # db + app, healthcheck, DB_URL=jdbc:mariadb://db:3306/groupwork
├── pod.yaml                # podman-native equivalent (Pod spec; podman kube play supports only livenessProbe)
├── entrypoint.sh           # Container entrypoint: export DB env, wait for DB (optional), generate JNDI ROOT.xml, exec catalina.sh run
├── .env.example            # Environment variable template (the Compose CLI reads .env for ${VAR} interpolation)
├── .dockerignore           # Build-context exclusions
├── pom.xml                 # Maven (war, Java 21, jakarta.servlet-api, mariadb-java-client, jbcrypt, logback/logstash JSON logging, Jackson BOM; tests JUnit 5 / Mockito / Testcontainers)
├── podman.md               # Podman usage notes (Chinese)
└── .github/workflows/build.yml   # Test, build, Trivy scan, SBOM, GHCR push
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
              maxTotal="25" maxIdle="5" maxWaitMillis="5000"
              removeAbandonedOnBorrow="true" removeAbandonedTimeout="60"
              logAbandoned="true"/>
</Context>
```

> Note: the WAR default `url` is `localhost:3306`, which suits a local Tomcat. **Container
> deploys need no manual `ROOT.xml`**: both `docker-compose.yml` and `pod.yaml` set
> `DB_JNDI_RESOURCE=1`, and `entrypoint.sh` generates
> `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` from `DB_URL` / `DB_USER` /
> `DB_PASSWORD` before starting Tomcat (host `db` in compose, `127.0.0.1` inside the
> Podman pod). Only stand-alone Tomcat deploys need the manual override above.

The app expects a `groupwork` database (`users`, `books`, `loans`, `events`, `holds`, `event_rsvps`, `password_reset_tokens`, and related tables). Initialize it from `db/schema.sql`:

```sh
mariadb -u root -p < db/schema.sql
```

Then deploy `target/ROOT.war` to a local Tomcat 10 and open <http://localhost:8080/>.

## Run with Docker (compose)

```sh
cp .env.example .env
docker compose up -d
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

Both services in `docker-compose.yml` declare only `image:` with `pull_policy: always`, so `docker compose up -d` pulls the GHCR images directly and `--build` has no effect. To build locally, add `build:` to both services, or run `docker build -t ghcr.io/abitorae/group-work:latest .` and `docker build -f Dockerfile.db -t ghcr.io/abitorae/group-work-db:latest .` before `docker compose up -d`.

Teardown:

```sh
docker compose down        # add -v to also drop the db-data volume
```

**Database credentials** come from `docker-compose.yml` (and `Dockerfile.db`): database/user `groupwork`, password `groupwork_pw`. **schema.sql no longer seeds any login account** (the old built-in `admin` / `ChangeMe-Strong-2026!` was removed so no deployment ships a publicly known credential); create the first account via `/register`, or with a one-off migration that writes a BCrypt hash. `docker-compose.yml` reads DB/app passwords from `.env` via `${VAR}` interpolation: run `cp .env.example .env` first (defaults work for dev); override in production and keep real secrets out of version control. The database is published on host port **3307** (`3307:3306`), so a local client can connect to `localhost:3307`.

## Run with Podman (kube play)

```sh
podman kube play pod.yaml   # pulls the GHCR images declared in pod.yaml
```

`pod.yaml` references `ghcr.io/abitorae/group-work:latest` and `ghcr.io/abitorae/group-work-db:latest`, so no local build is needed. To use locally built images, first tag them with those exact names (`podman build -f Dockerfile -t ghcr.io/abitorae/group-work:latest .` and `podman build -f Dockerfile.db -t ghcr.io/abitorae/group-work-db:latest .`), then run `podman kube play pod.yaml`; otherwise the local tags are not referenced.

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
| `MARIADB_USER` | `groupwork` (from `.env`)                    | Db (compose) | Used only by the compose db service; `${MARIADB_USER:?}` fails if unset |
| `MARIADB_PASSWORD` | `groupwork_pw` (from `.env`)             | Db (compose) | Used only by the compose db service; `${MARIADB_PASSWORD:?}` fails if unset |
| `MARIADB_ROOT_PASSWORD` | `root_pw` (from `.env`)              | Db (compose) | Used only by the compose db service; MariaDB root password; `${MARIADB_ROOT_PASSWORD:?}` fails if unset |
| `DB_JNDI_RESOURCE` | `1` (compose / pod.yaml); unset = off    | Entrypoint   | When `1`, `entrypoint.sh` generates `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml`; standalone `docker run` / `podman run` need not set it (WAR `context.xml` applies) |
| `CATALINA_BASE` | `/etc/tomcat10` (image ENV)                | Tomcat / Entrypoint | Where the generated ROOT.xml is written; compose / pod.yaml set it explicitly to match the Dockerfile |
| `WAIT_FOR_DB` | `1` (compose / pod.yaml); unset = no wait     | Entrypoint   | Set to `1` to `nc`-wait for the DB port before starting Tomcat; standalone `docker run` / `podman run` must set it |

`docker compose` maps the database to host port `3307` (`3307:3306`), so a local DB client can connect to `localhost:3307`; containers still talk to each other over the service name `db:3306`. The Compose CLI reads `.env` for `${VAR}` interpolation: `docker-compose.yml` references all DB/app passwords as `${VAR:?…}`, so run `cp .env.example .env` first; `.env.example` ships working dev defaults.

## Testing

The Maven test suite (`mvn test`) contains **19 test classes** (17 unit + 2 integration):

- **Unit tests** (no container, always run): `PasswordPolicyTest`, `CsrfTest`, `ClientIpTest`, `LoginServletTest`, `RegisterServletTest`, `ResetPasswordRequestServletTest`, `ResetPasswordServletTest`, `UserDAOUnitTest`, `LoanDAOUnitTest`, `HoldDAOUnitTest`, `EventDAOUnitTest`, `CatalogDAOPaginationTest`, `HomeServletEscapeTest`, `HomeServletLoanRenderTest`, `LoanServletTest`, `IsbnTest`, `RateLimitFilterTest`. Servlet-level flow tests cover `LoginServletTest`, `RegisterServletTest`, `ResetPassword*Test`, and `LoanServletTest`; there is **no** `AuthFlowServletIT` TODO.
- **Integration tests** (Testcontainers, need Docker): `UserDAOIT` and `LoanDAOIT` run the DAOs against a real `mariadb:11` pulled by Testcontainers — insert/find round-trip, duplicate-key rejection, lockout after N failures, reset, and the checkout/return/renew cycle. Both are **container-gated**: without a Docker daemon they are skipped (via a JUnit assumption), never failed. CI has Docker and runs them; a local machine may not.
- **Surefire config**: Surefire in `pom.xml` includes `**/*IT.java` (`pom.xml:142–147`).

Run the suite with the portable toolchain:

```sh
mvn clean test -DfailIfNoTests=false
```

(`-o` offline mode only works with a complete local `~/.m2` cache; CI builds online.)

Container-based tests require Docker (Testcontainers pulls `mariadb:11`); the pure unit tests do not.

## CI

`.github/workflows/build.yml` (named "Build, Test and Scan Docker Images") runs on every push to `main`, on pull requests, on manual `workflow_dispatch`, and on a nightly cron (`0 2 * * *`):

- **Tests**: `mvn -B -ntp -DfailIfNoTests=false test`, printing and uploading `target/surefire-reports` (the `surefire-reports` artifact).
- **Image builds**: builds the app image (`Dockerfile`) and the database image (`Dockerfile.db`).
- **Security scan and SBOM**: Trivy gates the app image on fixable CRITICAL/HIGH findings, prints and uploads the report (`trivy-app-report`), and generates/uploads a CycloneDX SBOM (`group-work-app-sbom`).
- **Publish**: on non-PR events, pushes to GHCR as `ghcr.io/<owner>/group-work` and `ghcr.io/<owner>/group-work-db`, tagged `:latest` and `:cache-<short-sha>` (this repo uses `ghcr.io/abitorae/...`).

## Feature roadmap

> Status as of 2026-12: items 1–10 are all implemented; the `loans` table is no longer read-only, and readers can check out, return, and renew books and place holds on unavailable titles.

**Completed (2026-12)**

| # | Feature | Delivered |
|---|---------|-----------|
| 1 | Checkout flow | `LoanDAO.checkout()` (`LoanDAO.java:98`), the `/loan` `checkout` action, decrementing `books.available_count`, home-page loan rows |
| 2 | Return flow | `LoanDAO.returnBook()` (`:136`), the `/loan` `return` action, restoring `available_count` |
| 3 | Renewal | `LoanDAO.renew()` (`:174`), the `loans.renewed` column (`db/schema.sql:147`), not-overdue + once-only guard |
| 4 | Overdue handling | `LoanRecord.isOverdue()` (`LoanDAO.java:56`), overdue state on the home page, renewal blocked when overdue |
| 5 | Email password reset | `ResetPasswordRequestServlet` (`/reset`), `ResetPasswordServlet` (`/reset/confirm`), `password_reset_tokens` table (`db/schema.sql:156`), `MailConfig`, email field on the registration page (`web/register.html:90`) |
| 6 | Holds/reservations for out-of-stock titles | `HoldDAO.placeHold()` (`:65`) / `releaseHold()` (`:98`), `holds` table (`db/schema.sql:193`), `/loan` `hold` / `release_hold` actions |
| 7 | Book detail page | `BookServlet` (`/book`), `web/book.html`, `CatalogDAO.findById()` (`:154`) / `findRelated()` (`:191`); only the `cover_url` column is still absent |
| 8 | Search pagination and subject facets | `CatalogDAO.search(term, genre, author, availableOnly, page, perPage)` (`:93`), `DEFAULT_PER_PAGE=20`, `facets()` (`:149`), `CatalogDAOPaginationTest` |
| 9 | ISBN exact lookup | `IsbnServlet` (`/isbn`), `CatalogDAO.findByIsbn()` (`:170`), `IsbnTest` |
| 10 | Event RSVP with capacity | `EventServlet` (`/event`), `EventDAO.rsvp()` (`:92`) / `cancelRsvp()` (`:123`), `event_rsvps` table (`db/schema.sql:215`), `capacity` / `registered_count` columns (`:212–213`) |

**Still to implement**

| # | Feature | Notes |
|---|---------|-------|
| 11 | Notification channel, in-app first and email later | New `notifications` table and home-page badge; depends on 4, 6, 10 |
| 12 | Admin/staff console (add books, create events, process returns) plus a staff-action audit log | The currently unused `role` column is its natural consumer; depends on 1 and 2 |
| 13 | Health/readiness endpoint | `podman kube play` drops Kubernetes probes |
| 14 | Content-Security-Policy header | Still blocked by inline scripts that should move to external files |
| 15 | Session hardening: explicit timeout, absolute cap, and Secure flag at the TLS terminator | |
| 16 | Load test for the class-time burst profile against the `maxTotal=25` pool | |
| 17 | TOTP two-factor auth for staff | Once the admin console exists; depends on 12 |
| 18 | Reading history derived from returned loans | Depends on 2 |
| 19 | Profile page | `display_name` is still unused; `email` is now used for password reset (item 5) |
| 20 | Metrics endpoint and structured log shipping | So ops can see pool exhaustion and burst latency; depends on 13 |

**Rejected (one line each):** a REST/JSON API layer (ADR 0002 rejects frameworks at this scale; no external consumer); an English i18n toggle (already complete in `web/assets/i18n.js`); a full-text search engine such as Elasticsearch (indexed LIKE plus pagination is sufficient at this scale); fines/fees (no billing channel in this repo); external cover-image APIs (a `cover_url` column populated via the admin console is simpler); the Secure cookie flag (intentionally off for the plain-HTTP dev toolchain, documented in `web/META-INF/context.xml`).

**Contradiction note:** an earlier audit claimed the unused `role` column was removed, but `db/schema.sql` still declares it; item 12 is its natural consumer, or it should be dropped in a migration. Verified against the current `db/schema.sql`: the `role` column is still present.

**References:** circulation and OPAC behavior follow the Koha circulation and OPAC manual; authentication and session hardening follow the OWASP authentication and session-management cheat sheets.

## Notes / known gaps

- Passwords are stored as **BCrypt** hashes (`cost=10`); plaintext rows left by older builds are transparently upgraded on the first successful login.
- Database connections use a **JNDI DataSource pool** (Tomcat DBCP2, `maxTotal=25`, `maxIdle=5`, `maxWaitMillis=5000`, with abandoned connections reclaimed on borrow) instead of a new `DriverManager` connection per request. Connection settings live in `web/META-INF/context.xml`; container deploys (compose / podman) auto-generate `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` via `entrypoint.sh` when `DB_JNDI_RESOURCE=1`, while bare Tomcat deploys still create it manually.
- `web/WEB-INF/web.xml` declares error-page mappings plus `SecurityHeadersFilter` / `RateLimitFilter` (filters declared in web.xml run before annotation-registered filters); the remaining Servlets/Filters register via `@WebServlet` / `@WebFilter`.
- `home.html` is the reader home page, guarded by `AuthFilter` and server-rendered by `HomeServlet`: the username is read from the session (never a query parameter), and the page offers catalogue search (`?q=`), genre/author facets, available-only filtering, pagination (`page` / `per_page`, 20 per page by default), the reader's loans (checkout/return/renew), holds/release, upcoming events with RSVP/cancel, and book-detail links. An unauthenticated request is redirected to `/index.html?auth=required`.
- `target/` must not be committed or served directly (see the warning above).
