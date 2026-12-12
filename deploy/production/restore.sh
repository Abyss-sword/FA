#!/usr/bin/env bash
set -euo pipefail
umask 077
snapshot=${1:?Encrypted snapshot filename required}
target=${2:?Disposable restore database required}
[[ "$snapshot" =~ ^fa-(fitnessanalyzer|keycloak)-[0-9TZ]+\.dump\.gpg$ ]] || exit 2
[[ "$target" =~ ^fa_restore_[a-z0-9_]+$ ]] || { echo 'Only disposable fa_restore_* databases are accepted' >&2; exit 2; }
export PGPASSWORD=$(cat /run/secrets/pg-root-password)
(cd /backups && sha256sum -c "$snapshot.sha256")
createdb "$target"
gpg --batch --pinentry-mode loopback --passphrase-file /run/secrets/backup-passphrase \
  --decrypt "/backups/$snapshot" | pg_restore --exit-on-error --single-transaction -d "$target"
psql -v ON_ERROR_STOP=1 -d "$target" -c 'SELECT count(*) AS restored_tables FROM information_schema.tables WHERE table_schema = '\''public'\'';'
