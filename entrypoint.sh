#!/bin/sh
set -eu

# 知微馆 / Zhiwei Library — app container entrypoint.
#
# The application connects to an external MariaDB instance configured through
# DB_URL / DB_USER / DB_PASSWORD (see src/groupwork/db/Dao.java). This image
# only runs Tomcat; the defaults below match Dockerfile / docker-compose.yml /
# pod.yaml so a bare `docker run` / `podman run` still works.
#
# POSIX sh only (Debian slim images use dash): no bashisms.

: "${DB_URL:=jdbc:mariadb://127.0.0.1:3306/groupwork}"
: "${DB_NAME:=groupwork}"
: "${DB_USER:=groupwork}"
: "${DB_PASSWORD:=groupwork_pw}"
export DB_URL DB_NAME DB_USER DB_PASSWORD

echo "知微馆 app: DB_URL=${DB_URL} DB_USER=${DB_USER} DB_NAME=${DB_NAME}"

# Wait for the database when running outside compose/pod (which already order
# startup via healthcheck / probes). Opt in with WAIT_FOR_DB=1.
if [ "${WAIT_FOR_DB:-0}" = "1" ]; then
    # jdbc:mariadb://<host>:<port>/<db> -> <host>:<port> (default port 3306)
    hostport=$(printf '%s' "$DB_URL" | sed -n 's#^jdbc:mariadb://\([^/]*\)/.*#\1#p')
    host=${hostport%:*}
    port=${hostport##*:}
    [ -n "$host" ] || host=127.0.0.1
    [ "$port" != "$hostport" ] || port=3306

    echo "Waiting for database at ${host}:${port} ..."

    # Pick a TCP probe that actually exists in this image. The app image has no
    # netcat and /dev/tcp is a bashism (this script is POSIX sh / dash), so only
    # use /dev/tcp when running under bash. If nothing usable is present we say
    # so and proceed instead of burning the full timeout.
    have_probe=0
    if command -v nc >/dev/null 2>&1; then
        probe_db() { nc -z -w1 "$1" "$2" 2>/dev/null; }
        have_probe=1
    elif command -v ncat >/dev/null 2>&1; then
        probe_db() { ncat -z -w1 "$1" "$2" 2>/dev/null; }
        have_probe=1
    elif [ -n "${BASH_VERSION:-}" ] && command -v timeout >/dev/null 2>&1; then
        probe_db() { timeout 1 bash -c "exec 3<>/dev/tcp/$1/$2" 2>/dev/null; }
        have_probe=1
    elif [ -n "${BASH_VERSION:-}" ]; then
        probe_db() { (exec 3<>/dev/tcp/$1/$2) 2>/dev/null; }
        have_probe=1
    fi

    if [ "$have_probe" -eq 1 ]; then
        i=0
        # `! probe_db` keeps a failed probe from tripping `set -e`.
        while ! probe_db "$host" "$port"; do
            i=$((i + 1))
            if [ "$i" -ge 60 ]; then
                echo "Database not reachable at ${host}:${port} after ~120s; continuing anyway." >&2
                break
            fi
            sleep 2
        done
        echo "Database reachable at ${host}:${port}; starting Tomcat."
    else
        echo "No DB probe tool available (nc/ncat/timeout+bash); skipping wait and starting Tomcat." >&2
    fi
fi

# Sensible default if the image does not export it.
: "${CATALINA_HOME:=/usr/share/tomcat10}"

echo "Starting Tomcat (catalina.sh run) ..."
exec "$CATALINA_HOME/bin/catalina.sh" run
