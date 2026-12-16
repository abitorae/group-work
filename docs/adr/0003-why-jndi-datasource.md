# ADR 0003 — JNDI DataSource (container-managed pool) instead of HikariCP

- **Status:** Accepted
- **Date:** 2026-12-16

## Decision

Database connections are obtained from a **Tomcat JNDI DataSource** declared in the
per-app `web/META-INF/context.xml` (`java:comp/env/jdbc/groupwork`), instead of
`DriverManager.getConnection(...)` per request and instead of adding a HikariCP
dependency. `src/groupwork/db/Dao.java` looks the DataSource up once (lazily, cached)
and hands out pooled connections.

## Why

- **Zero new runtime dependencies.** The pool is instantiated by Tomcat's built-in
  DBCP2 factory; the MariaDB driver is already on the WAR classpath
  (`WEB-INF/lib/mariadb-java-client-*.jar`). This matches the project's "no framework /
  minimal deps" stance (ADR 0002): no HikariCP jar, no extra CVE surface, no WAR bloat.
- **Standard Tomcat practice.** A per-app `context.xml` inside the WAR is the canonical
  way to declare a JNDI resource; it ships with the WAR and works for any Tomcat base
  without a Dockerfile change.
- **Container-managed lifecycle.** Tomcat owns pool sizing, validation, and reaping
  (`maxTotal`, `maxIdle`, `maxWaitMillis`, abandoned-connection cleanup), so the app
  code stays a thin `getConnection()`.

## Consequences

- Connection parameters (`url` / `username` / `password`) now live in the JNDI
  `<Resource>` in `context.xml`, **not** in environment variables. JNDI resources cannot
  read env vars, so production overrides them via a host-level
  `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` (Tomcat prefers it over the WAR copy).
  The WAR ships dev defaults only; real secrets must not be committed.
- A missing DataSource is a container misconfiguration and fails loudly (an
  `IllegalStateException` with an actionable message) — there is deliberately **no**
  `DriverManager` fallback, which would hide the misconfig and defeat pooling.
- `DB_URL` / `DB_USER` / `DB_PASSWORD` remain meaningful only to the container entrypoint's
  "wait for the DB port" probe; the app no longer reads them for connections.

## Alternatives considered

- **HikariCP** — a mature pool, but a new runtime dependency and a new CVE surface for
  two endpoints; rejected to keep `pom.xml` minimal (ADR 0002).
- **Keep `DriverManager` per request** — simplest, but opens a fresh connection on every
  login/register and was the pre-P0 behavior; rejected for P0 #6 (pooling).
- **Env-var substitution in `context.xml`** — not supported by Tomcat for JNDI resource
  attributes; rejected in favor of the documented `ROOT.xml` override path.

## Addendum (2026-12-16): deploy-path override mechanism

The `ROOT.xml` override is now generated automatically for the container deploy paths
instead of being a manual step.

- `entrypoint.sh` writes `$CATALINA_BASE/conf/Catalina/localhost/ROOT.xml` before starting
  Tomcat when `DB_JNDI_RESOURCE=1`, deriving `url` / `username` / `password` from
  `DB_URL` / `DB_USER` / `DB_PASSWORD` (XML-escaped, file mode `0600`). Because a
  container-level ROOT.xml replaces the whole app context, it also redeclares the
  `CookieProcessor sameSiteCookies="lax"` so the SameSite behavior from
  `web/META-INF/context.xml` is preserved.
- `docker-compose.yml` and `pod.yaml` both set `DB_JNDI_RESOURCE=1` (and an explicit
  `CATALINA_BASE=/etc/tomcat10` matching the Dockerfile `ENV`), so compose (`db:3306`) and
  Podman (`127.0.0.1:3306`) get the correct in-pod DB host with no manual file.
- The Dockerfile creates and `chown`s `/etc/tomcat10/conf/Catalina/localhost` so the
  non-root `tomcat` user can write the generated file.
- Bare (non-container) Tomcat deploys still override manually via the same ROOT.xml path.
