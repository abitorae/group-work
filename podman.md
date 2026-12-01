# Podman-native deployment (pod.yaml)

`pod.yaml` is the **podman-native equivalent** of `docker-compose.yml`. It is a
Kubernetes Pod spec consumed by `podman kube play`. It defines the same two
containers (`db` = MariaDB, `app` = Tomcat WAR) in a single pod, with the same
image names, environment variables, ports, and volume.

> **Keep them in sync.** `pod.yaml` and `docker-compose.yml` describe the same
> deployment. When you change image names, env, ports, or volumes in one, update
> the other.

## Docker users

```sh
docker compose up -d --build
# down:
docker compose down
```

## Podman users

Build the two images (same Dockerfiles, same tags as compose):

```sh
podman build -f Dockerfile -t groupwork-app:latest .
podman build -f Dockerfile.db -t groupwork-db:latest .
```

Create and start the pod from the YAML spec:

```sh
podman kube play pod.yaml
```

Stop and remove:

```sh
podman kube down pod.yaml
# or, by pod name:
podman pod stop groupwork
podman pod rm groupwork
```

## Key difference: DB_URL

- **docker-compose.yml** uses `DB_URL=jdbc:mariadb://db:3306/groupwork` — the
  compose service name `db` resolves on the compose network.
- **pod.yaml** uses `DB_URL=jdbc:mariadb://127.0.0.1:3306/groupwork` — containers
  in a pod share the pod's network namespace (via the infra container), so the
  app reaches the db on loopback.

## Start ordering

A Kubernetes Pod has no `depends_on`. `pod.yaml` expresses "db before app" with
an **init container** (`wait-for-db`) that pings MariaDB on `127.0.0.1:3306`
until it is ready; the app container only starts after the init container
succeeds.

Everything else (image names, DB_NAME/DB_USER/DB_PASSWORD, port 8080, and the
`db-data:/var/lib/mysql` volume) matches `docker-compose.yml`. Note: the
compose healthcheck is intentionally not ported to a Kubernetes probe, because
`podman kube play` does not support `startupProbe`; the `wait-for-db` init
container already handles start ordering.
