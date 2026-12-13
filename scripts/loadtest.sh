#!/usr/bin/env sh
# Reproduces the live latency table in docs/RESULTS.md (and docs/results/live-loadtest.csv):
# builds the service, starts Postgres with compose, then the Gatling simulation starts a fresh
# service on its own "loadtest" schema, runs the rate ladder, stops the service and writes the table.
# Ports: RAILGUARD_PORT (service, default 8080), RAILGUARD_DB_PORT (compose Postgres, default 5432).
# Extra -D options pass through, e.g.
#   scripts/loadtest.sh -Dlevels=10,20,40 -DholdSeconds=30
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
"$ROOT/mvnw" -q -B -f "$ROOT/pom.xml" -pl service,loadtest -am install -DskipTests
docker compose -f "$ROOT/docker-compose.yml" up -d --wait postgres
exec "$ROOT/mvnw" -B -f "$ROOT/pom.xml" -pl loadtest gatling:test -Dmanaged=true "$@"
