# group-work

> This README is in English. 中文版本见 [README.md](README.md)。

A small Java login servlet (Jakarta Servlet 6.0, Tomcat 10) backed by MariaDB,
containerized and deployable with **docker-compose** or **podman kube play**.

## Features

- Login form (`web/index.html`) + login servlet (`/login`) validating against MariaDB
- Welcome page (`web/home.html`) reached after a successful login
- Maven WAR build (`ROOT.war`, deployed as `/` on Tomcat 10)
- Two images: app (`Dockerfile`, Tomcat + headless JRE) and db (`Dockerfile.db`, MariaDB 11 + seeded schema)
- Two equivalent deployment paths: `docker-compose.yml` and `pod.yaml`
- CI: GitHub Actions builds and pushes the app image to GHCR

## Repository layout

```
group-work/
├── src/groupwork/login/   # Servlet (LoginServlet) + DB helper (DbUtil)
├── web/                   # index.html, home.html, WEB-INF/web.xml
├── db/schema.sql          # Idempotent schema + seed user (admin / 123456)
├── Dockerfile             # App image: Maven build → Tomcat 10 + headless JRE 21
├── Dockerfile.db          # DB image: mariadb:11 + db/schema.sql
├── docker-compose.yml     # db + app, healthcheck, DB_URL=jdbc:mariadb://db:3306/groupwork
├── pod.yaml               # podman-native equivalent (Pod spec, init container waits for db)
├── entrypoint.sh          # Execs catalina.sh run
├── pom.xml                # Maven (war, Java 21, jakarta.servlet-api, mariadb-java-client)
├── podman.md              # Podman usage notes
└── .github/workflows/build.yml   # Build + push to GHCR (push to main + nightly)
```

## Prerequisites

- **Local build:** Java 21 (JDK) and Maven 3.9+
- **Containerized run:** Docker (with `docker compose`) **or** Podman (with `podman kube play`)

## Local build (non-container)

```sh
mvn package        # -> target/ROOT.war
```

The app connects to an **external** MariaDB configured via environment variables:

```sh
export DB_URL="jdbc:mariadb://127.0.0.1:3306/groupwork"
export DB_USER="groupwork"
export DB_PASSWORD="groupwork_pw"
mvn package
```

The app expects a `groupwork` database with a `users` table. Initialize it from `db/schema.sql`:

```sh
mariadb -u root -p < db/schema.sql
```

Then deploy `target/ROOT.war` to a local Tomcat 10 and open <http://localhost:8080/>.

## Run with Docker (compose)

```sh
docker compose up -d --build
curl -i -X POST -d "username=admin&password=123456" http://localhost:8080/login
# expect: 302 Location: /home.html?user=admin
```

Teardown:

```sh
docker compose down        # add -v to also drop the db-data volume
```

**Credentials** come from `docker-compose.yml` (and `Dockerfile.db`): database/user `groupwork`, password `groupwork_pw`, seeded login `admin` / `123456`. Override via the env vars in the Configuration section.

## Run with Podman (kube play)

`pod.yaml` mirrors `docker-compose.yml` as a single Pod (with an init container that waits for the db).

```sh
podman build -f Dockerfile    -t groupwork-app:latest .
podman build -f Dockerfile.db -t groupwork-db:latest .
podman kube play pod.yaml
```

Teardown:

```sh
podman kube down pod.yaml
```

The db is reached at `127.0.0.1:3306` **inside the pod** (containers share the pod network namespace), so `pod.yaml` sets `DB_URL=jdbc:mariadb://127.0.0.1:3306/groupwork`, unlike the compose service name `db`. The Podman `db-data` volume is an `emptyDir` — ephemeral unless you switch it to a persistent volume claim. See `podman.md` for details.

## Configuration

| Variable      | Default                                       | Used by      | Notes                              |
|---------------|-----------------------------------------------|--------------|------------------------------------|
| `DB_URL`      | `jdbc:mariadb://127.0.0.1:3306/groupwork`     | App          | Compose uses `db:3306` instead     |
| `DB_NAME`     | `groupwork`                                   | Db image     | MariaDB database name              |
| `DB_USER`     | `groupwork`                                   | App / Db     | MariaDB application user           |
| `DB_PASSWORD` | `groupwork_pw`                                | App / Db     | MariaDB application user password  |

## CI

`.github/workflows/build.yml` builds the app image and pushes it to GHCR on every push to `main` and on a nightly cron (`0 2 * * *`):

```
ghcr.io/abitorae/group-work:latest
```

## Notes / known gaps

- Passwords are stored **in plaintext** (`users.password VARCHAR(255)`, seed `admin/123456`) — should be hashed (e.g. BCrypt).
- No connection pooling; each login opens a `DriverManager` connection.
- `web/WEB-INF/web.xml` is empty (servlet is registered via `@WebServlet`).
- `home.html` is a placeholder welcome page; no session/authorization is enforced after login.
