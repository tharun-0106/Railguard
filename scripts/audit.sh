#!/usr/bin/env sh
# Builds the experiments jar and audits every scenario with a trivial router, e.g.
#   scripts/audit.sh --set all --seeds 3
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
"$ROOT/mvnw" -q -B -f "$ROOT/pom.xml" -pl experiments -am package -DskipTests
exec java -cp "$ROOT/experiments/target/railguard-experiments.jar" io.railguard.experiments.AuditMain --dir "$ROOT/scenarios" "$@"
