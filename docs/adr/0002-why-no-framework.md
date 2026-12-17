# ADR 0002 — Plain Jakarta Servlets + static HTML/CSS/JS (no framework)

- **Status:** Accepted
- **Date:** 2026-12-16

## Decision

The application consists of **five Jakarta Servlets** (`/login`, `/register`,
`/logout`, `/home.html`, and the `/index.html` + `/register.html` CSRF-token
page shell), plus static HTML/CSS/JS under `web/`, packaged as a Maven WAR and
deployed into a container-managed Tomcat 10. No Spring, no dependency-injection
container, no frontend framework or bundler.

## Why

- **Minimal dependencies.** `pom.xml` carries only the Jakarta Servlet API
  (provided), the MariaDB JDBC driver, and jbcrypt. Every added framework is
  another CVE surface, upgrade cadence, and WAR size.
- **The UI is plain by design.** The design kit in `web/assets/` is hand-written
  HTML/CSS/JS; i18n is a ~200-line vanilla module (`web/assets/i18n.js`) using
  `data-i18n` attributes and a `langchange` event. There is no JSX, SSR, or build
  step for a framework to manage.
- **Container-managed deployment.** Servlets are discovered via `@WebServlet`
  annotations; the container handles request routing, sessions, and error mapping
  (`web/WEB-INF/web.xml`). A framework would duplicate this.
- **Scale.** Two endpoints and four pages do not justify framework weight.
  Remembering the routing surface is trivial.

## Consequences

- Things a framework would give for free (parameter binding, validation,
  templating, CSRF helpers) are written explicitly and must be reviewed manually.
  At the current size that is a few dozen lines per servlet.
- If the app grows to many endpoints, real-time UI, or complex auth/roles, revisit
  this decision and consider a framework — an incremental migration, not a
  rewrite, because the current pages are self-contained static assets.

## Alternatives considered

- **Spring Boot** — batteries included, but heavy for two endpoints and changes the
  deployment story (embedded server vs. Tomcat WAR).
- **Frontend SPA (React/Vue/Angular)** — adds a build toolchain and client-side
  routing for four mostly-static pages; worse no-JS fallback.
- **JSP** — server-side templating is available in Tomcat but would re-introduce a
  second rendering model; the static pages already deliver the design.
