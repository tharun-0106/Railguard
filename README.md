# Railguard

[![build](https://github.com/tharun-0106/Railguard/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/tharun-0106/Railguard/actions/workflows/build.yml)

**Feedback-budgeted payment routing for UPI.** Railguard is a multi-PSP payment router (Java 21, Spring Boot) that treats NPCI's status-check limits as the router's *learning budget*. It decides where to route each payment and which pending payments to spend scarce status checks on, without breaking NPCI limits or charging anyone twice. Every claim is backed by a deterministic simulator with held-out outage scenarios and 95% bootstrap confidence intervals. The headline table reproduces with three commands.

## The problem

A payment router learns which PSP and bank path works by watching outcomes. On UPI, many outcomes arrive late: a payment can sit in **pending** for seconds or hours. The only way to learn those outcomes early is a **status check**. Status checks are capped by regulation (NPCI circular OC-215: no check before 90 s, at most 3 checks per transaction in 2 hours, rate limits in peak hours) and by each bank's API capacity.

Today, routing and pending resolution are separate systems:

- The **resolver** spends the check budget on a fixed schedule to close transactions.
- The **router** waits for whatever outcomes happen to arrive.

During an incident, the router keeps sending traffic into a failing path because the evidence is stuck in pending. Meanwhile the resolver either polls too hard or leaves users waiting. Public reporting traced the April 2025 UPI disruption to a flood of status-check calls. A second problem follows: logs used to evaluate a new routing policy are full of outcomes still pending when the log was cut.

**Research question.** Given a fixed, regulated status-check budget, how should a PSP decide where to route new payments and which pending payments to check? The goal is to maximise success rate and resolution speed, without violating NPCI limits or charging anyone twice. And how can it evaluate a new policy from logs whose outcomes are partly still pending?

## Contributions

| # | Contribution |
| --- | --- |
| C1 | **Value-of-information status-check allocator.** Chooses which pending payments to check. It trades user urgency against how much the result would teach the router, weighted by how close that PSP is to being the best choice and how suspicious the outage detector is of it. Hard NPCI and bank-capacity limits always apply. To our knowledge, a novel formulation of check allocation as a learning budget. |
| C2 | **Pending-aware, feedback-cost-aware routing.** Thompson sampling whose posteriors count still-pending attempts fractionally, using survival curves of how pending payments resolve. A score θ̃ₚ − κ·ĉₚ penalises PSPs that consume the check budget. |
| C3 | **Censoring-aware off-policy evaluation** for routing logs with pending outcomes (IPCW + doubly robust, with outcome-conditional censoring), validated against simulator ground truth. |
| C4 | **Open, reproducible benchmark.** To our knowledge, the first open benchmark of this kind: a UPI-style discrete-event simulator, train/holdout outage scenarios including an approximate March 2025 replay, baselines, an equal-budget protocol and an invariant auditor. |
| C5 | **TLA+ model** of cascade and pending resolution, model-checked for no double charge and no NPCI-limit violation, with a broken variant that TLC rejects. |

It also includes CUSUM outage detection per PSP and per (PSP, bank), and a **safe cascade**. A technical decline retries once at an untried PSP within the user's time budget. A business decline never retries. A pending or timed-out attempt never cascades.

## Headline chart

![Success rate over time during the March 2025 replay: schedule resolver + Thompson sampling vs VOI allocator + pending-aware Thompson sampling, at equal status-check budget](docs/charts/headline-holdout-upi_2025_03_replay.png)

The chart shows success rate over time on the approximate March 2025 replay (holdout, 50 seeds). Both lines spend the same status-check budget. The two curves almost coincide: when every PSP is hit, smarter checking and routing can't help. The gains come from the cascade (below).

## Results

All numbers are on **held-out scenarios** never used for tuning: holdout, 9 scenarios, 50 seeds, 100,000 intents per run, 2,700 audited runs. Each cell is the mean over seeds with a 95% bootstrap CI over seeds. Success and fee are pooled over all scenarios. Replay columns are on the approximate March 2025 replay. Every row except `ts+naive` passes the NPCI gate. Budgeted (`voi`) rows spend the same number of status checks as `ts+schedule` on the same seed, within ±1%.

| Policy | Success % | Incident-window success % | Replay incident-window success % | Replay peak status calls/s, one bank | Replay resolution p90 (min) | NPCI violations / run | Fee / intent (paise) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` (baseline) | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.22] | 59.08 [58.93, 59.24] | 2.0 [2.0, 2.1] | 31.4 [30.5, 32.3] | 0 | 140.80 [140.62, 140.98] |
| `ts+naive` † | 93.52 [93.50, 93.54] | 85.15 [85.09, 85.21] | 59.04 [58.88, 59.21] | 7.2 [7.0, 7.5] | 26.8 [26.2, 27.4] | 197,387 | 141.06 [140.84, 141.29] |
| `ts-pa+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.12, 85.23] | 59.06 [58.90, 59.20] | 2.1 [2.0, 2.1] | 30.6 [29.7, 31.5] | 0 | 141.17 [140.93, 141.39] |
| `ts-pa+voi` | 93.52 [93.51, 93.54] | 85.22 [85.17, 85.28] | 59.08 [58.91, 59.25] | 1.4 [1.3, 1.5] | 37.0 [35.8, 38.2] | 0 | 141.22 [141.09, 141.35] |
| `ts-pa+schedule+cascade` | 94.54 [94.53, 94.56] | 90.33 [90.28, 90.37] | 74.38 [74.24, 74.52] | 2.3 [2.2, 2.4] | 30.0 [29.3, 30.7] | 0 | 142.97 [142.76, 143.17] |
| `ts-pa+voi+cascade` (as deployed) | 94.54 [94.52, 94.56] | 90.28 [90.23, 90.33] | 74.31 [74.17, 74.44] | 1.3 [1.2, 1.4] | 41.7 [40.5, 42.9] | 0 | 142.91 [142.77, 143.04] |

Policy names are `routing+resolver[+cascade]`:
- `ts` is Thompson sampling, and `ts-pa` its pending-aware version.
- `schedule` checks at 90 s, ~10 min and ~60 min.
- `voi` is the value-of-information allocator.
- † `naive` polls every 10 s and ignores NPCI limits. It is a reference, not a budget-matched comparison.

What the numbers say, including the negative results:

- **Cascading technical declines is the biggest win.**
  - Success: +1.03 pts [+1.02, +1.04].
  - Incident-window success: +5.16 pts [+5.10, +5.21], and +15.3 pts on the replay.
  - Cost: +1.8 paise per payment in fees; about 1.2% of payments cascade.
  - The auditor found zero double charges and zero cascades from pending or timed-out attempts in every run.
- **NPCI limits hold where naive polling breaks them.** Every Railguard row has 0 violations. On the replay, the VOI allocator peaks at 1.3–1.4 status calls/s per bank, against 2.0 for the schedule resolver and 7.2 for naive polling, which breaks the limits about 234,000 times per run.
- **The VOI allocator adds little at equal budget.**
  - Incident-window success: +0.06 pts [−0.00, +0.11] (+0.31 on the pending-surge scenario).
  - Detection is not faster (H1 not supported): pooled delay +1.3 min [−0.8, +3.5], and 19 min slower on the pending surge.
  - 90th-percentile resolution is 5.7 min slower [+4.4, +6.9].
- **Railguard as deployed (`ts-pa+voi+cascade`) is a new result.**
  - It matches the cascade's success gain (+1.02 pts [+1.01, +1.03]) at the schedule's check budget, with a lower peak load.
  - Its replay p90 resolution is 10.3 min slower [+9.2, +11.5] than the baseline. The check budget is earned per first attempt only, so cascades spread it thinner (0.83 checks per pending payment on the replay, against 0.92).
- **The feedback-cost term is mostly a fee cost.** At κ = 2, checks fall by 2% while fees rise by 5%, and outage detection drops from 97% to 83% of incidents. No κ is recommended.
- **Other results.**
  - Outage detection: tuned on train only; on holdout it catches 100% of detectable incidents in 11.1 min with 0.47 false alarms per day. Routing around unhealthy PSPs hurts Thompson sampling because recovery is too slow.
  - Censoring-aware OPE: incident-window RMSE 0.07 pts against 0.15 (drop) and 0.34 (as-failure), on-policy at a 1-min cutoff. The effect is small, because few rows are still pending.
  - TLA+: TLC checks 727,856 states with no error and rejects the cascade-on-timeout variant with a 5-step double charge.
  - Live service: 40 intents/s sustained, at route p50 / p99 of 7.6 / 15.6 ms on a laptop.

Full tables, per-scenario breakdowns and the exact command behind every table are in [`docs/RESULTS.md`](docs/RESULTS.md). The method, setup and discussion are in the technical report, [`docs/report.md`](docs/report.md).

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
| `sim-core/` | Discrete-event engine, virtual clock, PSP/bank world, status API with capacity, scenarios, auditor (no Spring) |
| `router-core/` | Routing policies, pending-aware posteriors, outage detector, `StatusCheckGate`, check allocators, cascade rules (pure Java, no I/O) |
| `ope/` | Decision-log format, censoring model, DM / IPS / SNIPS / DR estimators (pure Java) |
| `experiments/` | Runner: seeds × scenarios × policies → CSV, `docs/RESULTS.md`, charts, bootstrap CIs |
| `service/` | Spring Boot live router: REST API v1, Postgres (Flyway, `JdbcClient`), state rebuilt on restart, Micrometer metrics |
| `loadtest/` | Gatling load test: decision latency and max sustainable rate |
| `spec/` | TLA+ model, broken variant and TLC runner scripts |
| `scenarios/`, `config/` | Train/holdout scenario YAML; frozen detector thresholds tuned on train only |
| `ops/`, `docs/` | Prometheus and Grafana config; design, results, report, charts, CSVs |

`router-core` and `ope` have no dependency on Spring, the simulator or I/O, which ArchUnit enforces. The same classes run in the simulator and in the live service. Every status check goes through a single `StatusCheckGate`.

**Safety invariants.** The simulator's auditor checks every run against these. One violation fails the experiment.

| # | Invariant |
| --- | --- |
| R1 | A business decline is never retried or cascaded. |
| R2 | No cascade from an indeterminate (pending or timed-out) attempt. |
| R3 | At most one successful charge per payment intent. |
| R4 | Status checks obey NPCI limits: none before 90 s, at most 3 per payment per 2 h, peak-hour caps. |
| R5 | Per-bank status-call rate stays within its token bucket. |
| R6 | Determinism: same seed + scenario + policy ⇒ byte-identical results. |
| R7 | Every routing decision logs its candidates, scores and propensity > 0. |
| R8 | Policies never read simulator ground truth. |

**Stack:** Java 21, Spring Boot, Maven (wrapper included), JUnit 5, AssertJ, jqwik, ArchUnit, Testcontainers, Apache Commons Math, XChart, Micrometer + Prometheus + Grafana, Postgres 16, Gatling, TLA+ (TLC).

## Reproduce in three commands

Requires JDK 21 and git. No Docker needed.

```bat
git clone https://github.com/tharun-0106/Railguard.git
cd Railguard
scripts\reproduce.cmd
```

On Linux or macOS, the third command is `sh scripts/reproduce.sh`.

`reproduce` builds the experiments jar and reruns the holdout experiment behind the results table (6 policies × 9 scenarios × 50 seeds, 100,000 intents per run; about an hour: 61–68 min on an 8-thread laptop). Every run is audited. It then checks with `git diff` that the regenerated section of `docs/RESULTS.md` and its CSVs are identical to the committed ones, and prints `REPRODUCED` or the lines that differ. Charts are rewritten but not compared, because font rendering differs between machines.

**Everything else**

- `mvnw.cmd verify`: unit, property, architecture and integration tests. Testcontainers needs Docker.
- `scripts\experiments.cmd --set holdout --policies <list> --seeds 50 --intents 100000 [--report <name>]`: any other experiment. Each table in `RESULTS.md` prints the exact command that made it.
  - Routing: `static`, `wrr`, `swsr`, `ts`, `ts-pa`, `ts-lambda`. Add `-k<κ>` for the check-cost term and `-elim` for outage elimination.
  - Resolver: `schedule`, `naive`, or `voi` / `voi-u` at equal budget (`@<percent>` to scale it).
  - Add `+cascade` to cascade technical declines.
- `scripts\experiments.cmd --set train --tune`: re-tune the outage detector on train scenarios only.
- `spec\run-tlc.cmd`: model-check the TLA+ spec. It downloads a pinned `tla2tools.jar`.
- `docker compose up -d`, then `mvnw.cmd -q install -DskipTests` and `mvnw.cmd -pl service spring-boot:run`: the live router on `:8080` with Grafana on `:3000`.
- `scripts\loadtest.cmd`: the Gatling latency ladder (needs Docker). Set `RAILGUARD_PORT` / `RAILGUARD_DB_PORT` if 8080 / 5432 are taken.

On Linux or macOS, use `./mvnw` and `scripts/*.sh`.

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

## Limitations

- **Simulated data.** The data is simulated and calibrated to public aggregates. Real PSP and bank behaviour is messier and correlated. PSP and bank identities are synthetic, and no real institution is modelled.
- **NPCI rules** are modelled from public reporting of OC-215. Real integrations have bank-specific rules.
- **Scenario dependence.** Gains depend on the scenario assumptions, and the March 2025 replay is an approximation. Holdout scenarios reduce overfitting but don't remove it.
- **VOI allocator.** It does not detect outages faster at equal budget, and its 90th-percentile resolution time is about 6 minutes slower than the schedule's. The pending-aware posterior does no better than a crude penalty.
- **Outage detection.** Its recovery threshold is too strict, so routing around unhealthy PSPs hurts Thompson sampling. The live service runs the detector as a shadow.
- **Off-policy evaluation** is validated only against the simulator's ground truth. Plain IPS is biased by the Monte Carlo propensities.
- **TLA+ model.** It covers 1–2 intents, 2 PSPs and 1 bank, with abstract time.
- **Live service.** It is a single instance and bound by Postgres: 40 intents/s sustained on a laptop.
- **Determinism.** Results are byte-identical across thread counts. Byte identity across operating systems and CPU architectures has not been verified. The reproduce check was run on Windows 11, x86-64 only, and the simulator uses `Math` (not `StrictMath`) functions, which Java allows to differ in the last bit between platforms.
