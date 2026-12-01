#!/bin/bash
set -euo pipefail

# The application connects to an external MariaDB instance configured through
# DB_URL / DB_USER / DB_PASSWORD. This image only runs Tomcat.
echo "Starting Tomcat..."
exec /usr/share/tomcat10/bin/catalina.sh run
