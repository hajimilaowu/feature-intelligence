#!/usr/bin/env bash
# Runs Feature Intelligence locally with the mock financial-trading demo.
# Needs Java 21, Maven, Node 22 and a PostgreSQL 16 server you can reach.
# Override the database with FI_DB_URL / FI_DB_USER / FI_DB_PASSWORD.
set -euo pipefail
cd "$(dirname "$0")/.."

: "${FI_DB_URL:=jdbc:postgresql://localhost:5432/feature_intelligence}"
: "${FI_DB_USER:=fi}"
: "${FI_DB_PASSWORD:=fi}"
export FI_DB_URL FI_DB_USER FI_DB_PASSWORD

if [[ "${1:-}" == "--create-db" ]]; then
  # Local PostgreSQL only: creates the role and database if missing (needs sudo to the postgres user).
  sudo -u postgres psql -tc "select 1 from pg_roles where rolname = '$FI_DB_USER'" | grep -q 1 \
    || sudo -u postgres psql -c "create role $FI_DB_USER login password '$FI_DB_PASSWORD'"
  sudo -u postgres psql -tc "select 1 from pg_database where datname = 'feature_intelligence'" | grep -q 1 \
    || sudo -u postgres psql -c "create database feature_intelligence owner $FI_DB_USER"
fi

(cd web && npm ci && npm run build)
(cd server && mvn -B -q -Pwith-web -DskipTests package)
exec java -jar server/target/feature-intelligence-server-0.1.0-SNAPSHOT.jar --spring.profiles.active=demo
