#!/usr/bin/env sh
# Builds the experiments jar and runs one simulation, e.g.
#   scripts/simulate.sh --scenario scenarios/baseline.yaml --seed 1
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
"$ROOT/mvnw" -q -B -f "$ROOT/pom.xml" -pl experiments -am package -DskipTests
exec java -cp "$ROOT/experiments/target/railguard-experiments.jar" io.railguard.experiments.SimulateMain "$@"
