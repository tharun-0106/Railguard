# Railguard

**Feedback-budgeted payment routing for UPI.** Railguard is a multi-PSP payment router (Java 21) that treats NPCI's status-check limits as the router's *learning budget*. It decides where to route each payment and which pending payments to spend scarce status checks on, without breaking NPCI limits or charging anyone twice. Every claim is backed by a deterministic simulator with held-out outage scenarios and 95% bootstrap confidence intervals.

## The problem

A payment router learns which PSP and bank path works by watching outcomes. On UPI, many outcomes arrive late: a payment can sit in **pending** for seconds or hours. The only way to learn those outcomes early is a **status check**. Status checks are capped by regulation (NPCI circular OC-215: no check before 90 s, at most 3 checks per transaction in 2 hours, rate limits in peak hours) and by each bank's API capacity.

Today, routing and pending resolution are separate systems:

- The **resolver** spends the check budget on a fixed schedule to close transactions.
- The **router** waits for whatever outcomes happen to arrive.

During an incident, the router keeps sending traffic into a failing path because the evidence is stuck in pending. Meanwhile the resolver either polls too hard or leaves users waiting. The April 2025 UPI disruption was traced to a flood of status-check calls.

**Research question.** Given a fixed, regulated status-check budget, how should a PSP decide where to route new payments and which pending payments to check, to maximise success rate and resolution speed, without violating NPCI limits or charging anyone twice?

## What Railguard does

| Idea | What it means |
| --- | --- |
| **Value-of-information check allocator** | Chooses which pending payments to check. It trades user urgency against how much the result would teach the router, weighted by how close that PSP is to being the best choice and how suspicious the outage detector is of it. Hard NPCI and bank-capacity limits always apply. |
| **Pending-aware routing** | Thompson sampling whose posteriors count still-pending attempts fractionally, using survival curves of how pending payments resolve. A PSP whose payments pile up in pending is penalised before the failures are confirmed. |
| **Feedback-cost-aware routing** | Thompson score θ̃ₚ − κ·ĉₚ, where ĉₚ is the estimated status checks a payment on PSP p will need. |
| **Outage detection** | CUSUM detectors per PSP and per (PSP, bank), with hysteresis. An optional wrapper routes around unhealthy PSPs while still probing them. |
| **Safe cascade** | A technical decline may retry once at a PSP not yet tried for that payment, within the user's time budget. A business decline is never retried. A pending or timed-out attempt never cascades, so a payment can never be charged twice. Each attempt carries an idempotency key. |
| **Open benchmark** | A UPI-style discrete-event simulator with train/holdout outage scenarios, including an approximate replay of the March 2025 disruption. It includes baselines, an equal-budget protocol and an invariant auditor. |

## Safety invariants

The simulator's auditor checks every run against these invariants. One violation fails the experiment.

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

Every status check goes through a single `StatusCheckGate`, which enforces R4 and R5. Comparisons between check strategies run at an equal check budget (within ±1%), enforced by the experiment runner.

## Results

All results are on **held-out scenarios** that were never used for tuning: 50 seeds, 95% bootstrap CIs over seeds. Full tables are in [`docs/RESULTS.md`](docs/RESULTS.md). Negative and mixed results are reported as they came out.

**Cascading technical declines is the biggest win.**

| | Success | Incident-window success | Fee per payment |
| --- | ---: | ---: | ---: |
| Pending-aware TS, no cascade | 93.52% | 85.17% | 141.2 paise |
| Pending-aware TS + safe cascade | 94.54% (+1.03 pts) | 90.33% (+5.16 pts) | 143.0 paise (+1.3%) |

On the March 2025 replay, incident-window success rises from 59.1% to 74.4%. About 1.2% of payments cascade. The auditor found zero double charges across 5,400 runs.

**NPCI limits hold where naive polling breaks them.** On the March 2025 replay, Railguard has 0 violations and peaks at 1.4 status calls/s per bank. The schedule resolver peaks at 2.0 calls/s. A naive 10-second poller peaks at 7.2 calls/s and breaks the limits about 233,000 times per run.

**The value-of-information allocator adds little at equal budget.**
- Incident-window success: +0.06 pts [−0.00, +0.11] pooled, +0.31 pts on the pending-surge scenario.
- Detection delay is not faster than the schedule baseline (the CIs include 0).
- 90th-percentile resolution time is about 6 minutes slower.

**The feedback-cost term is a weak trade-off.** At κ = 2, status checks fall by 2% while fees rise by 5%, because routing shifts toward PSPs with fewer pending payments, which charge more. The success gain is small: +0.05 pts overall, +0.5 pts on the pending surge. Outage detection drops from 97% to 83% of incidents because the detector sees less traffic. No κ is recommended from these results.

![Success rate over time during the March 2025 replay, schedule resolver + Thompson sampling vs VOI allocator + pending-aware Thompson sampling](docs/charts/headline-holdout-upi_2025_03_replay.png)

![Success vs status checks over κ, with and without cascade](docs/charts/feedback-cost-holdout-tradeoff-checks.png)

## Architecture

```
sim-core/      discrete-event engine, VirtualClock, PSP/bank world, status API with capacity,
               scenarios, auditor (no Spring)
router-core/   routing policies, pending-aware posteriors, outage detector, status-check gate,
               check allocators, cascade rules (pure Java, no I/O)
ope/           off-policy evaluation (pure Java; not built yet)
experiments/   runner: seeds × scenarios × policies → CSV, docs/RESULTS.md, charts, bootstrap CIs
service/       Spring Boot service: Actuator, Prometheus metrics, Flyway/Postgres
loadtest/      Gatling load test of the live router: latency and max sustainable rate
scenarios/     YAML scenarios: train/ (tuning) and holdout/ (reporting)
config/        frozen outage-detector thresholds, tuned on train scenarios only
docs/          DESIGN.md (full design), RESULTS.md (generated results), charts/, results/ (CSVs)
```

`router-core` has no dependency on Spring, the simulator or I/O (enforced by ArchUnit). The same classes run in the simulator and in the service. In the simulator, all time comes from a virtual clock and all randomness from seeded streams per component.

**Stack:** Java 21, Spring Boot, Maven (wrapper included), JUnit 5, AssertJ, jqwik, ArchUnit, Testcontainers, Apache Commons Math, XChart, Micrometer + Prometheus + Grafana, Postgres 16.

## Reproduce

Requires JDK 21. Docker is needed only for the service integration tests and `docker compose`.

Windows (Command Prompt):

```bat
mvnw.cmd verify
scripts\experiments.cmd --set holdout --policies all --seeds 50
scripts\experiments.cmd --set holdout --report feedback-cost --seeds 50 --intents 100000 --policies ts-pa+schedule,ts-pa+schedule+cascade
```

Linux / macOS: the same commands as `./mvnw verify` and `scripts/experiments.sh ...`.

The first command builds everything and runs the unit, property, architecture and integration tests. The experiment commands write CSVs, charts and a generated section of `docs/RESULTS.md`. The exact command behind each published table is printed above it in `RESULTS.md`. Output is byte-identical for any thread count.

Useful options:

- **Policies:** `--policies <routing>+<resolver>[+cascade],...`
  - Routing: `static`, `wrr`, `swsr`, `ts`, `ts-pa`, `ts-lambda`. Add `-k<κ>` for the feedback-cost term and `-elim` for outage elimination.
  - Resolver: `schedule`, `naive`, or `voi` / `voi-u` (equal budget; add `@<percent>` to scale it).
- **Scope:** `--only <scenario>`, `--intents N`, `--seeds N`.
- **Detector tuning:** `--set train --tune` re-tunes the outage detector on train scenarios only.
- **Other scripts:** `scripts\simulate.cmd` runs one calibrated simulated day; `scripts\audit.cmd` runs the invariant audit.
- **Load test:** `scripts\loadtest.cmd` (needs Docker) starts Postgres, runs the live service under a Gatling rate ladder and writes the latency table to `docs/RESULTS.md`. Set `RAILGUARD_PORT` / `RAILGUARD_DB_PORT` if 8080 / 5432 are taken.

## Related work

- Chaudhary, Rai, Gupta. *Maximizing Success Rate of Payment Routing using Non-stationary Bandits.* arXiv:2308.01028.
- Adyen. *Contextual Bandits in Payment Processing* (arXiv:2412.00569); *Off-policy Evaluation for Payments at Adyen* (arXiv:2501.10470).
- Juspay's control-theoretic dynamic payment routing (feedback control + bandits).
- Tucker et al. *Bandits with Costly Reward Observations* (UAI 2023); Merlis & Mannor, *Query-Reward Tradeoffs in Multi-Armed Bandits* (arXiv:2110.05724).
- Chapelle. *Modeling Delayed Feedback in Display Advertising* (KDD 2014).
- NPCI circular OC-215 (May 2025) and public reporting on the March/April 2025 UPI disruptions.

## Limitations

- The data is simulated and calibrated to public aggregates. Real PSP and bank behaviour is messier and correlated.
- NPCI rules are modelled from public reporting of OC-215. Real integrations have bank-specific rules.
- PSP and bank identities are synthetic. No real institution is modelled.
- Gains depend on the scenario assumptions. Holdout scenarios reduce overfitting but don't remove it.
- Off-policy evaluation of new routing policies, a TLA+ safety model and the service's routing API are designed in [`docs/DESIGN.md`](docs/DESIGN.md) but not built yet.
