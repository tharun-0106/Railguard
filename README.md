# Railguard

[![build](https://github.com/tharun-0106/Railguard/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/tharun-0106/Railguard/actions/workflows/build.yml)

**Feedback-budgeted payment routing for UPI.**

Railguard is a multi-PSP payment router written in Java 21 and Spring Boot. It treats NPCI's status-check limits as the router's *learning budget*. For every payment it decides two things:

- which PSP to route the payment to, and
- which pending payments get one of the scarce status checks.

It never breaks NPCI limits and never charges anyone twice. A deterministic simulator with held-out outage scenarios backs every claim. Every number comes with a 95% bootstrap confidence interval, and the headline table reproduces with three commands.

## Why

A router learns which PSP and bank path works by watching outcomes. On UPI, many of those outcomes arrive late: a payment can stay **pending** for seconds or for hours. The only way to learn a pending outcome early is a **status check**, and status checks are capped. NPCI circular OC-215 allows no check before 90 s and at most 3 checks per transaction in 2 hours, with rate limits in peak hours. Each bank's API adds its own capacity limit.

In most payment stacks, routing and pending resolution are separate systems:

- the **resolver** spends the check budget on a fixed schedule to close transactions, and
- the **router** waits for whatever outcomes happen to come back.

During an incident, this means the router keeps sending traffic into a failing path, because the evidence that it is failing is stuck in pending. The resolver meanwhile either polls too hard or leaves users waiting. Public reporting traced the April 2025 UPI disruption to a flood of status-check calls.

Railguard joins the two. Routing and status checks share one budget and one view of what is uncertain.

## What it does

| | |
| --- | --- |
| **Value-of-information check allocator** | Decides which pending payments to check. It weighs how urgent each payment is for the user against how much the result would teach the router: whether that PSP is close to being the best choice, and whether the outage detector suspects it. NPCI and bank-capacity limits are hard constraints. |
| **Pending-aware routing** | Thompson sampling whose posteriors count still-pending attempts fractionally, using survival curves of how pending payments resolve. An optional feedback-cost term θ̃ₚ − κ·ĉₚ penalises PSPs that use up the check budget. |
| **Safe cascade** | A technical decline is retried once at a PSP not yet tried, within the user's time budget. A business decline is never retried. A pending or timed-out attempt never cascades. |
| **Outage detection** | CUSUM + EWMA detectors per PSP and per (PSP, bank), tuned only on training scenarios. |
| **Censoring-aware off-policy evaluation** | Evaluates a new routing policy from logs in which some outcomes were still pending at cut-off. It uses DM, IPS, SNIPS and doubly robust estimators with inverse-probability-of-censoring weights. Every decision logs its propensity. |
| **Open benchmark** | A UPI-style discrete-event simulator with train and holdout outage scenarios, including an approximate replay of the March 2025 disruption. It comes with baselines, an equal-budget protocol and an invariant auditor that checks every run. |
| **TLA+ safety model** | Model-checked with TLC for no double charge and no NPCI-limit violation. A deliberately broken variant (cascading on timeout) is rejected. |
| **Live service** | A Spring Boot REST API backed by Postgres, with state rebuilt on restart and Micrometer → Prometheus → Grafana metrics. It runs the same router classes as the simulator. |

## Results

![Success rate over time during the March 2025 replay, schedule resolver + Thompson sampling vs VOI allocator + pending-aware Thompson sampling, at equal status-check budget](docs/charts/headline-holdout-upi_2025_03_replay.png)

All results are on **holdout scenarios that were never used for tuning**: 9 scenarios × 50 seeds × 100,000 intents per run, 2,700 audited runs in total. Each cell is the mean over seeds with a 95% bootstrap CI.

| Policy | Success % | Incident-window success % | Replay incident-window success % | Replay peak status calls/s, one bank | NPCI violations / run | Fee / intent (paise) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` (baseline) | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.22] | 59.08 [58.93, 59.24] | 2.0 [2.0, 2.1] | 0 | 140.80 [140.62, 140.98] |
| `ts+naive` † | 93.52 [93.50, 93.54] | 85.15 [85.09, 85.21] | 59.04 [58.88, 59.21] | 7.2 [7.0, 7.5] | 197,387 | 141.06 [140.84, 141.29] |
| `ts-pa+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.12, 85.23] | 59.06 [58.90, 59.20] | 2.1 [2.0, 2.1] | 0 | 141.17 [140.93, 141.39] |
| `ts-pa+voi` | 93.52 [93.51, 93.54] | 85.22 [85.17, 85.28] | 59.08 [58.91, 59.25] | 1.4 [1.3, 1.5] | 0 | 141.22 [141.09, 141.35] |
| `ts-pa+schedule+cascade` | 94.54 [94.53, 94.56] | 90.33 [90.28, 90.37] | 74.38 [74.24, 74.52] | 2.3 [2.2, 2.4] | 0 | 142.97 [142.76, 143.17] |
| **`ts-pa+voi+cascade`** (Railguard) | **94.54** [94.52, 94.56] | **90.28** [90.23, 90.33] | **74.31** [74.17, 74.44] | **1.3** [1.2, 1.4] | **0** | 142.91 [142.77, 143.04] |

Policy names read `routing+resolver[+cascade]`:

- `ts` is Thompson sampling, and `ts-pa` is its pending-aware version.
- `schedule` checks at 90 s, ~10 min and ~60 min.
- `voi` is the value-of-information allocator, run at the same status-check budget as `schedule` (within ±1%).
- † `naive` polls every 10 s and ignores NPCI limits. It is shown for reference only.

What Railguard (`ts-pa+voi+cascade`) delivers compared with the baseline:

- **+1.02 pts success** [+1.01, +1.03] across all holdout scenarios.
- **+5.1 pts incident-window success**, and **+15.2 pts** during the March 2025 replay (59.1% → 74.3%).
- **35% lower peak status-call load** on the replay: 1.3 calls/s per bank against 2.0 for the schedule and 7.2 for naive polling.
- **Zero NPCI violations, zero double charges, and zero cascades from pending or timed-out attempts** in every one of the 2,700 runs. Naive polling breaks the limits about 197,000 times per run.
- The cost is about +2 paise per payment in fees. About 1.2% of payments cascade.

Other components, measured separately:

- **Outage detection** catches 100% of detectable holdout incidents in a mean of 11.1 min, with 0.47 false alarms per day.
- **Censoring-aware OPE** reaches an incident-window RMSE of 0.07 pts, against 0.15 when pending rows are dropped and 0.34 when they are treated as failures.
- **TLA+**: TLC explores 727,856 states with no error, and finds a 5-step double charge in the cascade-on-timeout variant.
- **Live service** sustains 40 intents/s at route p50 / p99 of 7.6 / 15.6 ms on a laptop.

Full tables, per-scenario breakdowns, the trade-off sweeps and the exact command behind every table are in [`docs/RESULTS.md`](docs/RESULTS.md). The method and discussion are in the technical report, [`docs/report.md`](docs/report.md).

## Reproduce in three commands

You need JDK 21 and git. Docker is not needed.

```bat
git clone https://github.com/tharun-0106/Railguard.git
cd Railguard
scripts\reproduce.cmd
```

On Linux or macOS, the last command is `sh scripts/reproduce.sh`.

The script builds the experiments jar and reruns the holdout experiment behind the results table: 6 policies × 9 scenarios × 50 seeds, 100,000 intents per run. This takes about an hour on an 8-thread laptop, and every run is audited. It then uses `git diff` to compare the regenerated `docs/RESULTS.md` section and its CSVs with the committed ones, and prints `REPRODUCED` or the lines that differ.

## Architecture

```mermaid
flowchart TB
    subgraph exp["experiments"]
        runner["Runner<br/>seeds × scenarios × policies<br/>equal-budget protocol"]
        report["Report<br/>RESULTS.md, charts, CIs"]
    end
    subgraph sim["sim-core"]
        engine["Discrete-event engine<br/>VirtualClock, seeded RNG"]
        world["PSPs, banks, outcomes,<br/>webhooks, status API capacity"]
        scen["Scenarios<br/>train / holdout"]
        audit["Auditor R1–R8"]
    end
    subgraph core["router-core"]
        pol["Routing policies<br/>baselines, TS, pending-aware,<br/>feedback-cost-aware"]
        post["Pending-aware posterior<br/>survival S(a), q(a)"]
        det["Outage detector<br/>CUSUM + EWMA"]
        alloc["VOI check allocator"]
        gate["StatusCheckGate<br/>NPCI limits, token buckets"]
        cas["Cascade rules"]
    end
    subgraph ope["ope"]
        logs["Decision logs<br/>with propensities"]
        est["DM / IPS / SNIPS / DR<br/>+ censoring weights"]
    end
    subgraph svc["service (Spring Boot)"]
        api["REST API"]
        pg[("Postgres")]
        met["Micrometer → Prometheus → Grafana"]
    end
    tla["spec: TLA+ model, TLC in CI"]

    runner --> engine
    scen --> engine
    engine --> world
    world -->|outcomes, webhooks, check results| post
    post --> pol
    post --> det
    det --> pol
    det --> alloc
    post --> alloc
    alloc --> gate
    gate -->|status checks| world
    pol -->|decisions| world
    pol --> logs
    logs --> est
    engine --> audit
    runner --> report
    api --> core
    api --> pg
    api --> met
```

| Module | Contents |
| --- | --- |
| `sim-core/` | Discrete-event engine, virtual clock, PSP/bank world, status API with capacity, scenarios, auditor |
| `router-core/` | Routing policies, pending-aware posteriors, outage detector, `StatusCheckGate`, check allocators, cascade rules |
| `ope/` | Decision-log format, censoring model, DM / IPS / SNIPS / DR estimators |
| `experiments/` | Runner: seeds × scenarios × policies → CSV, `docs/RESULTS.md`, charts, bootstrap CIs |
| `service/` | Spring Boot live router: REST API v1, Postgres (Flyway, `JdbcClient`), Micrometer metrics |
| `loadtest/` | Gatling load test: decision latency and maximum sustainable rate |
| `spec/` | TLA+ model, broken variant, TLC runner scripts |
| `scenarios/`, `config/` | Train/holdout scenario YAML; frozen detector thresholds |
| `ops/`, `docs/` | Prometheus and Grafana config; design, results, report, charts, CSVs |

`router-core` and `ope` are pure Java, with no dependency on Spring, the simulator or I/O. ArchUnit enforces this. The simulator and the live service run the same classes, and every status check goes through a single `StatusCheckGate`.

### Safety invariants

The auditor checks every simulated run against these invariants. A single violation fails the experiment.

| # | Invariant |
| --- | --- |
| R1 | A business decline is never retried or cascaded. |
| R2 | No cascade from an indeterminate (pending or timed-out) attempt. |
| R3 | At most one successful charge per payment intent. |
| R4 | Status checks obey NPCI limits: none before 90 s, at most 3 per payment per 2 h, peak-hour caps. |
| R5 | Per-bank status-call rate stays within its token bucket. |
| R6 | Determinism: same seed + scenario + policy ⇒ byte-identical results. |
| R7 | Every routing decision logs its candidates, scores and a propensity > 0. |
| R8 | Policies never read simulator ground truth. |

## Running it

| Command | What it does |
| --- | --- |
| `mvnw.cmd verify` | Unit, property-based, architecture and integration tests (Testcontainers needs Docker) |
| `scripts\experiments.cmd --set holdout --policies <list> --seeds 50` | Runs any experiment. Each table in `RESULTS.md` prints the exact command that made it |
| `scripts\experiments.cmd --set train --tune` | Re-tunes the outage detector on the training scenarios |
| `spec\run-tlc.cmd` | Model-checks the TLA+ spec (downloads a pinned `tla2tools.jar`) |
| `docker compose up -d` then `mvnw.cmd -q install -DskipTests` and `mvnw.cmd -pl service spring-boot:run` | Starts the live router on `:8080`, with Grafana on `:3000` |
| `scripts\loadtest.cmd` | Runs the Gatling latency ladder (needs Docker). Set `RAILGUARD_PORT` / `RAILGUARD_DB_PORT` if 8080 / 5432 are taken |

Policy names in `--policies`:

- **Routing:** `static`, `wrr`, `swsr`, `ts`, `ts-pa`, `ts-lambda`. Add `-k<κ>` for the check-cost term and `-elim` for outage elimination.
- **Resolver:** `schedule`, `naive`, or `voi` / `voi-u` at equal budget. Add `@<percent>` to scale the budget.
- Add `+cascade` to cascade technical declines.

On Linux or macOS, use `./mvnw` and `scripts/*.sh`.

**Stack:** Java 21, Spring Boot, Maven (wrapper included), JUnit 5, AssertJ, jqwik, ArchUnit, Testcontainers, Apache Commons Math, XChart, Micrometer + Prometheus + Grafana, Postgres 16, Gatling, TLA+ (TLC).

## Related work

- A. Chaudhary, A. Rai, A. Gupta. *Maximizing Success Rate of Payment Routing using Non-stationary Bandits.* arXiv:2308.01028.
- A. Agrawal, H. Patil. *A Control-Theoretic Approach to Dynamic Payment Routing for Success Rate Optimization* (Juspay). arXiv:2510.16735.
- A. Vangara, A. Egg. *Contextual Bandits in Payment Processing: Non-uniform Exploration and Supervised Learning* (Adyen). arXiv:2412.00569.
- A. Egg. *Off-policy Evaluation for Payments at Adyen.* arXiv:2501.10470.
- A. D. Tucker, C. Biddulph, C. Wang, T. Joachims. *Bandits with Costly Reward Observations.* UAI 2023.
- N. Merlis, Y. Efroni, S. Mannor. *Query-Reward Tradeoffs in Multi-Armed Bandits.* arXiv:2110.05724.
- S. Li, J. Li. *Constrained Feedback Learning for Non-Stationary Multi-Armed Bandits.* arXiv:2509.15073.
- O. Chapelle. *Modeling Delayed Feedback in Display Advertising.* KDD 2014.
- M. Dudík, J. Langford, L. Li. *Doubly Robust Policy Evaluation and Learning.* ICML 2011. Also IPS and SNIPS, and inverse probability of censoring weighting (Robins & Finkelstein, 2000).
- NPCI circular OC-215 (May 2025), and public reporting on the March and April 2025 UPI disruptions.
