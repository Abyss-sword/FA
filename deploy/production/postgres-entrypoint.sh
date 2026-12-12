#!/usr/bin/env bash
set -euo pipefail
install -o postgres -g postgres -m 600 /run/secrets/postgres-key /var/lib/postgresql/server.key
install -o postgres -g postgres -m 644 /run/secrets/postgres-cert /var/lib/postgresql/server.crt
exec /usr/local/bin/docker-entrypoint.sh "$@"
