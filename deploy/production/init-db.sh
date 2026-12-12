#!/usr/bin/env bash
set -euo pipefail
cloud_password=$(cat /run/secrets/cloud-db-password)
keycloak_password=$(cat /run/secrets/keycloak-db-password)
# psql quoted variables prevent SQL interpolation of operator-supplied secrets.
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
  -v cloud_password="$cloud_password" -v keycloak_password="$keycloak_password" <<'SQL'
CREATE ROLE fitnessanalyzer LOGIN PASSWORD :'cloud_password';
CREATE ROLE keycloak LOGIN PASSWORD :'keycloak_password';
CREATE DATABASE fitnessanalyzer OWNER fitnessanalyzer;
CREATE DATABASE keycloak OWNER keycloak;
REVOKE ALL ON DATABASE fitnessanalyzer FROM PUBLIC;
REVOKE ALL ON DATABASE keycloak FROM PUBLIC;
SQL
unset cloud_password keycloak_password
