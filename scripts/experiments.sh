#!/usr/bin/env sh
# Builds the experiments jar and runs it. Arguments are passed through, e.g.
#   scripts/experiments.sh --set holdout --policies all --seeds 50
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
"$ROOT/mvnw" -q -B -f "$ROOT/pom.xml" -pl experiments -am package -DskipTests
cd "$ROOT" # default --scenarios and --out paths are relative to the repository root
exec java -jar "$ROOT/experiments/target/railguard-experiments.jar" "$@"
