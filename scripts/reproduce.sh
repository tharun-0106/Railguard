#!/usr/bin/env sh
# Reproduces the README's key results: reruns the holdout experiment behind them
# (6 policies x 9 scenarios x 50 seeds, 100,000 intents per run), then checks that the
# regenerated RESULTS.md section and CSVs are identical to the committed ones.
# Needs JDK 21 and git; takes no arguments.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "$#" -gt 0 ]; then
    echo "reproduce takes no arguments; it always reruns the published command." >&2
    exit 2
fi
sh "$ROOT/scripts/experiments.sh" --set holdout \
    --policies ts-pa+schedule,ts-pa+schedule+cascade,ts+schedule,ts-pa+voi,ts-pa+voi+cascade,ts+naive \
    --seeds 50 --intents 100000 --report key-results
cd "$ROOT"
if ! git ls-files --error-unmatch docs/results/key-results-holdout-runs.csv \
        docs/results/key-results-holdout-summary.csv >/dev/null 2>&1; then
    echo "NOT CHECKED: the published key-results CSVs are not tracked by git here; clone the repository with git." >&2
    exit 1
fi
echo
echo "Comparing with the committed results (charts are not compared: fonts differ between machines)..."
if git diff --ignore-cr-at-eol --exit-code --stat -- docs/RESULTS.md \
        docs/results/key-results-holdout-runs.csv docs/results/key-results-holdout-summary.csv; then
    echo "REPRODUCED: docs/RESULTS.md and docs/results/key-results-holdout-*.csv are identical to the published files."
else
    git diff --ignore-cr-at-eol -- docs/RESULTS.md docs/results/key-results-holdout-summary.csv
    echo "NOT REPRODUCED: the lines above differ from the published results." >&2
    exit 1
fi
