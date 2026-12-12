#!/usr/bin/env bash
set -euo pipefail
umask 077
export PGPASSWORD=$(cat /run/secrets/pg-root-password)
mkdir -p /backups
while true; do
  stamp=$(date -u +%Y%m%dT%H%M%SZ)
  for database in fitnessanalyzer keycloak; do
    target="/backups/fa-${database}-${stamp}.dump.gpg"
    pg_dump -Fc "$database" | gpg --batch --yes --pinentry-mode loopback \
      --passphrase-file /run/secrets/backup-passphrase --symmetric --cipher-algo AES256 \
      --output "${target}.tmp"
    mv -- "${target}.tmp" "$target"
    (cd /backups && sha256sum "$(basename "$target")" > "$(basename "$target").sha256")
  done
  date -u +%FT%TZ > /backups/last-success.txt
  # Only this job's generated encrypted snapshots in the fixed backup directory.
  find /backups -maxdepth 1 -type f -name 'fa-*.dump.gpg*' -mtime +30 -delete
  sleep 86400
done
