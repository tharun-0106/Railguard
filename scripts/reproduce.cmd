@echo off
rem Reproduces the README's key results: reruns the holdout experiment behind them
rem (6 policies x 9 scenarios x 50 seeds, 100,000 intents per run), then checks that the
rem regenerated RESULTS.md section and CSVs are identical to the committed ones.
rem Needs JDK 21 and git; takes no arguments.
setlocal
set "ROOT=%~dp0.."
if not "%~1"=="" (
    echo reproduce takes no arguments; it always reruns the published command. 1>&2
    exit /b 2
)
call "%ROOT%\scripts\experiments.cmd" --set holdout --policies ts-pa+schedule,ts-pa+schedule+cascade,ts+schedule,ts-pa+voi,ts-pa+voi+cascade,ts+naive --seeds 50 --intents 100000 --report key-results
if errorlevel 1 exit /b %errorlevel%
cd /d "%ROOT%"
git ls-files --error-unmatch docs/results/key-results-holdout-runs.csv docs/results/key-results-holdout-summary.csv >nul 2>&1
if errorlevel 1 (
    echo NOT CHECKED: the published key-results CSVs are not tracked by git here; clone the repository with git. 1>&2
    exit /b 1
)
echo.
echo Comparing with the committed results (charts are not compared: fonts differ between machines)...
git diff --ignore-cr-at-eol --exit-code --stat -- docs/RESULTS.md docs/results/key-results-holdout-runs.csv docs/results/key-results-holdout-summary.csv
if errorlevel 1 goto differ
echo REPRODUCED: docs/RESULTS.md and docs/results/key-results-holdout-*.csv are identical to the published files.
exit /b 0

:differ
git diff --ignore-cr-at-eol -- docs/RESULTS.md docs/results/key-results-holdout-summary.csv
echo NOT REPRODUCED: the lines above differ from the published results. 1>&2
exit /b 1
