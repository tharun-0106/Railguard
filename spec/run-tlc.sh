#!/usr/bin/env sh
# Model-checks the TLA+ spec with TLC.
#   spec/run-tlc.sh            both models
#   spec/run-tlc.sh main       Railguard.tla only, safety (Railguard.cfg) and liveness
#                              (Railguard_liveness.cfg): TLC must find no error
#   spec/run-tlc.sh broken     Railguard_broken.tla only: TLC must report a double charge
# Downloads the pinned tla2tools.jar into spec/lib on first use, verifies its SHA-256,
# and writes TLC's output to spec/out/<config>.log. Exit code 0 only if every model
# behaves as expected.
set -eu

TLC_VERSION=v1.7.4
TLC_SHA256=936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88
TLC_URL="https://github.com/tlaplus/tlaplus/releases/download/$TLC_VERSION/tla2tools.jar"
# TLC's exit code when an invariant is violated
EXIT_SAFETY_VIOLATION=12

SPEC="$(cd "$(dirname "$0")" && pwd)"
JAR="$SPEC/lib/tla2tools.jar"
OUT="$SPEC/out"
WHICH="${1:-all}"
case "$WHICH" in
  all|main|broken) ;;
  *) echo "usage: $0 [all|main|broken]" >&2; exit 2 ;;
esac

mkdir -p "$SPEC/lib" "$OUT"
if [ ! -f "$JAR" ]; then
  echo "Downloading tla2tools.jar $TLC_VERSION"
  curl -fsSL -o "$JAR.part" "$TLC_URL"
  mv "$JAR.part" "$JAR"
fi
actual="$(sha256sum "$JAR" | cut -d' ' -f1)"
if [ "$actual" != "$TLC_SHA256" ]; then
  echo "tla2tools.jar SHA-256 mismatch: expected $TLC_SHA256, got $actual; deleted it" >&2
  rm -f "$JAR"
  exit 1
fi

# run_tlc <module> <name> <workers>: runs TLC on <module>.tla with <name>.cfg, writes out/<name>.log,
# sets $code
run_tlc() {
  log="$OUT/$2.log"
  echo "== TLC $TLC_VERSION: $1.tla with $2.cfg"
  set +e
  (cd "$SPEC" && java -XX:+UseParallelGC -cp "$JAR" tlc2.TLC -workers "$3" -cleanup \
      -metadir "$OUT/states-$2" -config "$2.cfg" "$1.tla") > "$log" 2>&1
  code=$?
  set -e
  grep -E "states generated|depth of the complete state graph|Finished in" "$log" || true
}

# expect_pass <name> <what>: TLC must have exited 0 with no error
expect_pass() {
  if [ "$code" -eq 0 ] && grep -q "No error has been found" "$OUT/$1.log"; then
    echo "PASS: $2"
  else
    echo "FAIL: $1.cfg (TLC exit $code), see $OUT/$1.log" >&2
    tail -n 40 "$OUT/$1.log" >&2
    failed=1
  fi
}

failed=0

if [ "$WHICH" = all ] || [ "$WHICH" = main ]; then
  run_tlc Railguard Railguard auto
  expect_pass Railguard "two intents satisfy every safety invariant"
  run_tlc Railguard Railguard_liveness auto
  expect_pass Railguard_liveness "one intent satisfies the safety invariants and EventuallyFinal"
fi

if [ "$WHICH" = all ] || [ "$WHICH" = broken ]; then
  # one worker: breadth-first, so the counterexample is a shortest one, the same every run
  run_tlc Railguard_broken Railguard_broken 1
  if [ "$code" -eq "$EXIT_SAFETY_VIOLATION" ] \
      && grep -q "Invariant NoDoubleCharge is violated" "$OUT/Railguard_broken.log"; then
    echo "PASS: TLC rejects Railguard_broken.tla with a NoDoubleCharge counterexample"
  else
    echo "FAIL: Railguard_broken.tla was not rejected with NoDoubleCharge (TLC exit $code)," \
         "see $OUT/Railguard_broken.log" >&2
    tail -n 40 "$OUT/Railguard_broken.log" >&2
    failed=1
  fi
fi

exit "$failed"
