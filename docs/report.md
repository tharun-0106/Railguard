# Railguard: feedback-budgeted payment routing for UPI

*Technical report.* All results come from a deterministic simulator on held-out scenarios. Each one has a 95% bootstrap confidence interval over seeds. Full tables, and the exact command behind each one, are in [`RESULTS.md`](RESULTS.md). The design, including every implementation choice fixed before a run, is in [`DESIGN.md`](DESIGN.md).

## Abstract

On UPI, a payment can stay *pending* for minutes or hours. The only way to learn its outcome early is a status check, and status checks are capped by NPCI (circular OC-215) and by each bank's API capacity. Railguard is a multi-PSP router that treats this capped check budget as the router's *learning budget*. It decides where to route each payment and which pending payments to check.

It combines five parts:
- a value-of-information (VOI) check allocator;
- Thompson sampling with pending-aware posteriors, built on survival curves of resolution time;
- a status-check cost term;
- CUSUM outage detection;
- a cascade that can never charge a customer twice.

A censoring-aware off-policy estimator evaluates new policies from logs whose outcomes are partly still pending. A TLA+ model checks the cascade and status-check rules.

On 9 held-out scenarios with 50 seeds, the results are mixed:
- **Cascade.** Cascading technical declines safely is the largest gain: +1.03 pts success and +5.16 pts incident-window success, with no double charge in any audited run.
- **NPCI limits.** Railguard keeps NPCI violations at zero. On the March 2025 replay its peak per-bank status load is 30% below a schedule resolver's.
- **Hypotheses.** At equal check budget, the VOI allocator does not detect outages faster (H1 not supported). It adds only +0.06 pts of incident-window success (H2), and its tail resolution is slower (H3 mixed). Censoring-aware OPE reduces bias where censoring is the only error source, but the effect is small (H4).
- **As deployed.** The live service's configuration, VOI checks with pending-aware routing and the cascade, matches the cascade's gain at the same check budget, but resolves the slowest 10% of pending payments 10 min later.

We report these results as they came out, negative ones included.

## 1. Problem

A payment router learns which PSP and bank path works by watching outcomes. On UPI, a meaningful share of outcomes arrives late. In our calibrated baseline world, 2.1% of attempts go pending, with a pending-to-final delay of p50 2.5 min, p90 33 min and p99 3.3 h. The outcome can be learned early only by a status check, and OC-215, as publicly reported, constrains those checks:
- none earlier than 90 s after the transaction;
- at most 3 per transaction within 2 hours;
- rate limits on checks the customer did not start during peak hours (10:00–13:00 and 17:00–21:30).

Each bank's status API also has a finite capacity.

Routing and pending resolution are usually separate systems. The resolver spends the check budget on a fixed schedule to close transactions. The router waits for whatever outcomes arrive. During an incident, the router keeps sending traffic into a failing path because the evidence is stuck in pending. Meanwhile the resolver either polls too hard (public reporting traced the April 2025 UPI disruption to a flood of status-check calls) or leaves users waiting.

A second gap follows from the first. Before switching routing policy, a PSP wants to estimate from logs whether the new policy would do better. Standard off-policy evaluation (OPE) assumes every logged outcome is known. Routing logs are full of rows still pending when the log was cut, and the bias from that censoring is largest during incidents.

**Research question.** Given a fixed, regulated status-check budget, how should a PSP decide where to route new payments, and which pending payments to check, to maximise success rate and resolution speed? It must not violate NPCI limits or charge anyone twice. And how can it evaluate a new policy from logs with censored outcomes?

**Hypotheses**, fixed before any experiment:
- **H1.** At equal check budget, the VOI allocator detects degradations faster than a schedule-based resolver.
- **H2.** At equal budget, VOI + pending-aware routing yields higher incident-window success than schedule + standard Thompson sampling.
- **H3.** Railguard has zero NPCI-limit violations and lower peak per-bank status calls than naive polling on the March 2025 replay. It also resolves pending payments no slower than the schedule baseline.
- **H4.** Censoring-aware OPE has lower bias and RMSE than naive OPE (drop pending rows, or treat them as failures). The gap is largest during incidents.

## 2. Method

### 2.1 Simulator

`sim-core` is a single-threaded discrete-event simulator. It keeps a priority queue of timestamped events, a virtual clock and one seeded random stream per component, derived from (run seed, component name).

The world:
- 4 PSPs, each with a fee per attempt, log-normal latency and a base success rate per segment.
- 8 banks, each with a traffic share, technical-decline and pending rates, a pending-resolution delay mixture (most resolve in minutes, a tail in hours) and a status-API capacity.
- Segments: method (UPI collect, UPI intent, card, netbanking) × amount band × bank × hour.
- Arrivals: non-homogeneous Poisson, with a daily shape and peak windows.
- Outcomes form a sealed type: `Success`, `BusinessDecline`, `TechnicalDecline`, `Pending` (true outcome revealed after a sampled delay) and `Timeout` (outcome hidden).
- On resolution, a webhook arrives with probability 0.9; otherwise it is lost.
- The status API returns the current true state. Calls above a bank's capacity raise that bank's decline and timeout rates for a while, which models retry storms.

Calibration is to public aggregates: overall technical declines 0.9%, two weaker banks at 1.7–2.3%, business declines 4.4%, pending 2.1%, timeouts 0.13% (RESULTS.md, "Simulator calibration"). PSP and bank identities are synthetic.

**Scenarios.** There are eight outage scenarios, each with a *train* and a *holdout* variant that differ in timing, length, magnitude and the PSP or bank affected:
- `psp_partial_outage` and `psp_latency_spike`;
- `bank_degradation` (routing can't fix it; the resolver must not storm it);
- `flapping` and `slow_drift`;
- `peak_rush`;
- `pending_surge` (a PSP's attempts go pending instead of failing);
- `upi_2025_03_replay`, an approximation of the March 2025 disruption, with UPI success near 50–60% for about an hour.

Each set also has an incident-free `quiet_day` for false-alarm rates. All tuning uses train only, and all reported results are on holdout.

**Invariants.** An auditor checks every run against R1–R8:
- no business-decline retry;
- no cascade from an indeterminate attempt;
- at most one successful charge per intent;
- NPCI limits, and per-bank token buckets;
- determinism;
- every decision logged with a propensity > 0;
- policies never read ground truth.

One violation fails the experiment. Seed 1 of every (scenario, policy) runs twice, and the SHA-256 of the two results must match.

### 2.2 Status-check gate

`StatusCheckGate` is the only path to a status API, which an architecture test enforces. It enforces the 90 s minimum delay, 3 checks per attempt per 2 h, a peak-hour cap on non-customer checks and a token bucket per bank. A request the gate refuses is deferred, never dropped. Property tests (jqwik, 10,000 tries) cover every rule at its boundary.

### 2.3 Pending-aware posterior (C2)

Routing uses Thompson sampling with Beta posteriors per (PSP, segment), pooled hierarchically (PSP → method → bank) and decayed with a 15-min half-life.

A decayed actuarial life table per (PSP, bank, pending/timeout) estimates two curves:
- **S(a):** the probability that an attempt's outcome is still unknown to the router at age a;
- **q(a):** the probability that it eventually succeeds, given it is still unknown at age a.

The table has a 60-min half-life and right-censors open attempts. Its cells shrink toward a PSP curve, which shrinks toward a global curve. Each open attempt at least 30 s old adds q(a) of a success and (1 − q(a)) of a failure to the posterior (fractional imputation):

Beta(α + Σᵢ q(aᵢ), β + Σᵢ (1 − q(aᵢ))).

So a PSP whose attempts pile up in pending, at ages where pending usually ends in failure, is penalised before any failure is confirmed. The ablation `ts-lambda` adds a flat 0.5 failures per attempt unresolved after 90 s.

### 2.4 Feedback-cost term (C2)

The Thompson score for PSP p is θ̃ₚ − κ·ĉₚ. Here ĉ(p, b) = r̂(p, b)·k̂(p) is the estimated number of status checks a payment on p from bank b will need:
- r̂ is the decayed rate of indeterminate responses;
- k̂ is the decayed number of checks sent per indeterminate response.

The penalty also applies to the Monte Carlo draws that estimate the logged propensity, so the propensity stays exact. κ ∈ {0, 0.1, 0.25, 0.5, 1, 2} is swept and none is selected.

### 2.5 Value-of-information check allocator (C1)

Every simulated second, the allocator scores each open attempt the gate would allow now:

score(i) = w_u·U(i) + w_v·P_resolved(i)·V(p, seg).

- **Urgency U.** Is the customer still waiting, how old is the payment relative to a 10-min SLA, and how many checks are left before the cap.
- **P_resolved.** 1 − S(a)/S(a_last): the chance a check now returns a final state, compared with the last check.
- **Information value V.** The expected drop in the routing posterior's variance from one more outcome. It is weighted by:
  - *decision relevance*: the probability, from 64 Thompson draws, that p is within 0.01 of the best PSP for the segment;
  - *suspicion*: the CUSUM statistic of p or (p, b), relative to the alarm threshold.

V is normalised over the tick's candidates. Weights are w_u = w_v = 1, fixed a priori. The ablation `voi-u` uses w_v = 0. The allocator picks greedily until the bank's tokens or the credit run out. A check result reaches the posterior, the detectors and the survival estimator in the same event.

**Equal-budget protocol.** A budgeted run earns x·B/N check credits per routed intent, where B is the number of checks `ts+schedule` sent over N intents on the same (scenario, seed). The experiment fails if the total sent differs from x·B by more than 1%.

### 2.6 Outage detection

A Bernoulli log-likelihood CUSUM runs per PSP and per (PSP, bank) on a technical-failure indicator. Technical declines and timeouts count as 1, successes as 0, and a pending attempt counts when its outcome is learned. The detector tests the reference rate p₀ (a decayed EWMA, frozen while alarmed) against p₀ + δ.

- S ≥ h₁ ⇒ `DEGRADED`; S ≥ 2h₁ ⇒ `DOWN`.
- Recovery needs a reverse CUSUM reaching h_r = 3 after a 5-min cool-down.
- δ and h₁ were tuned on train only, with the rule: the lowest delay at ≤ 1 false alarm per day. The result, δ = 0.02 and h₁ = 12, is frozen in `config/detector.yaml`.
- An optional `-elim` wrapper routes among healthy PSPs and probes unhealthy ones at ρ = 0.05, keeping propensities exact.

### 2.7 Cascade

`IntentCascade` moves each intent through CREATED → ATTEMPTING → SUCCEEDED | FAILED_DEFINITE | INDETERMINATE.
- A business decline stops the intent.
- A technical decline may cascade once to an untried PSP, if it arrives within 60 s of the first attempt.
- A pending or timed-out attempt never cascades, even if it later resolves as failed.

Each attempt carries the idempotency key `<intentId>-<n>`. The cascade is routed by the policy restricted to untried PSPs, so its logged propensity is the restricted one.

### 2.8 Censoring-aware off-policy evaluation (C3)

The logging policy (`ts+schedule`) records, for every decision:
- the context and candidates;
- the chosen PSP and its propensity;
- the PSP's response;
- when, if ever, a webhook or status check revealed the final outcome.

Each evaluation window (an incident, or a quiet hour) is estimated from a log snapshot taken 1 min, 10 min or 1 h after the window ends. Rows not yet resolved at that point are *pending at cutoff*.

Four estimators (DM, IPS, SNIPS, DR) are each combined with three treatments of pending rows:
- *drop*;
- *as-failure*;
- *aware*:
  - DM imputes q(a);
  - IPS and SNIPS weight observed rows by 1 / P(observed by the cutoff | PSP, bank, kind, outcome), from the router's life table learned from the log only;
  - DR combines both.

Conditioning the observe probability on the outcome is necessary. Failures resolve more slowly than successes, so without it IPCW reduces to dropping pending rows. The truth is each target policy run online on the same seeds.

### 2.9 TLA+ model (C5)

`spec/Railguard.tla` models intents, two PSPs, pending and timeouts with hidden bank state, lost webhooks, the gate's rules and the cascade rules. Routing and check allocation are left arbitrary, so the properties hold for every policy and allocator. Time is in saturating ticks, and the NPCI constants are scaled down to them.

- Safety: `NoDoubleCharge`, `NoBusinessRetry`, `NoCascadeFromIndeterminate`, `ChecksWithinLimits`.
- Liveness: every intent eventually ends, under strong fairness of status checks.
- `Railguard_broken.tla` also cascades on a timeout, and TLC must reject it.

### 2.10 Live service

The Spring Boot service runs the same `router-core` classes:
- `ts-pa` routing, `voi` checks at 0.025 per routed intent, cascade on;
- the outage detector as a shadow;
- REST API v1, with Postgres persistence of every decision, including its propensity and candidate scores;
- on restart, the router replays the last 4 h, rebuilding the posteriors, detector, survival curves, gate windows and check credit;
- Micrometer metrics and a Grafana dashboard.

## 3. Experimental setup

- **Data.** Holdout scenarios (9 including `quiet_day`), seeds 1–50. Each run is one simulated day with 100,000 intents for the allocator, cascade and OPE experiments, and 200,000 for the baselines, pending-aware posterior and detection experiments. Arrivals come from the world's own random stream, so every policy sees the same intents on a given (scenario, seed).
- **Metrics.**
  - *Success*: intents that eventually moved money, by ground truth with pending included.
  - *Incident-window success*: the same, over intents that arrived during an incident in the segments it covers.
  - *Detection delay*: incident start to the first unhealthy target key, with a miss counted as the incident's length in the H1 tables.
  - *Peak calls/s*: the most status calls one bank received in one second.
  - *Resolution time*: attempt creation until the router learned the outcome.
  - *NPCI violations*: auditor R4 + R5 counts.
- **Statistics.** Every cell is the mean over seeds, with a 95% percentile bootstrap CI over seeds (10,000 resamples, a stream seeded per (scenario, policy, metric)). Comparisons are paired by seed: the CI is over per-seed differences. Pooled values average scenarios within a seed first.
- **Fixed in advance.** Every parameter other than the detector's δ and h₁ was fixed in DESIGN.md before any run. The detector was tuned on train only.
- **Clean runs.** Every run reported here passed the auditor. The equal-budget check passed for every budgeted run, with a worst gap of 0.5%.

## 4. Results

### 4.1 Key results

Holdout, 9 scenarios, seeds 1–50, 100,000 intents per run, 2,700 runs, all auditor-clean. The two budgeted rows stayed within 0.05% of `ts+schedule`'s check count on every (scenario, seed). Each cell has a 95% bootstrap CI over seeds. Success, incident-window success and fee are pooled over scenarios; the last three columns are on `upi_2025_03_replay`.

| Policy | Success % | Incident-window success % | Fee / intent (paise) | Replay incident-window success % | Replay peak calls/s, one bank | Replay resolution p90 (min) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.22] | 140.80 | 59.08 [58.93, 59.24] | 2.0 [2.0, 2.1] | 31.4 [30.5, 32.3] |
| `ts+naive` † | 93.52 [93.50, 93.54] | 85.15 [85.09, 85.21] | 141.06 | 59.04 [58.88, 59.21] | 7.2 [7.0, 7.5] | 26.8 [26.2, 27.4] |
| `ts-pa+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.12, 85.23] | 141.17 | 59.06 [58.90, 59.20] | 2.1 [2.0, 2.1] | 30.6 [29.7, 31.5] |
| `ts-pa+voi` | 93.52 [93.51, 93.54] | 85.22 [85.17, 85.28] | 141.22 | 59.08 [58.91, 59.25] | 1.4 [1.3, 1.5] | 37.0 [35.8, 38.2] |
| `ts-pa+schedule+cascade` | 94.54 [94.53, 94.56] | 90.33 [90.28, 90.37] | 142.97 | 74.38 [74.24, 74.52] | 2.3 [2.2, 2.4] | 30.0 [29.3, 30.7] |
| `ts-pa+voi+cascade` | 94.54 [94.52, 94.56] | 90.28 [90.23, 90.33] | 142.91 | 74.31 [74.17, 74.44] | 1.3 [1.2, 1.4] | 41.7 [40.5, 42.9] |

† Bypasses NPCI limits: 197,387 violations per run pooled, 233,773 on the replay. Every other row has 0.

`ts-pa+voi+cascade` is the live service's default configuration, and was run here for the first time. Against `ts-pa+schedule` it gains:
- success: +1.02 pts [+1.01, +1.03];
- incident-window success: +5.11 pts [+5.05, +5.16].

That is within 0.05 pts of the cascade with the schedule resolver. Against `ts+schedule`:
- On the replay, it detects 0.33 min faster [0.13, 0.52] and peaks at 1.3 calls/s per bank.
- Its p90 resolution is 10.3 min slower [+9.2, +11.5]. That is worse than `ts-pa+voi` without the cascade (+5.7).

The budgeted resolver earns credit per routed intent, on first attempts only. Cascaded attempts add indeterminate payments without adding budget, so checks per indeterminate attempt fall from 0.92 to 0.83 on the replay.

### 4.2 H1: detection at equal budget — not supported

Pooled detection delay, with a miss counted as the incident's length: `ts+schedule` 23.32 min [22.03, 24.65]; `ts+voi` 22.71 min (Δ −0.61 [−2.23, +0.90]); `ts-pa+voi` 24.64 min (Δ +1.32 [−0.80, +3.45]).

The VOI allocator does not detect faster at equal budget. On `pending_surge`, `ts-pa+voi` is 19.1 min *slower* [+12.7, +25.5]. Pending-aware routing moves traffic away from the failing PSP early, so the detector receives less evidence. Routing well and detecting fast are in tension when both feed on the same outcomes.

Some scenarios do favour VOI:
- `slow_drift`: −8.1 min [−15.6, −0.3] for `ts+voi`;
- `psp_partial_outage`: −3.9 min [−7.7, −0.6] for `ts-pa+voi`.

### 4.3 H2: incident-window success at equal budget — small

Pooled incident-window success is 85.17% [85.11, 85.22] for `ts+schedule` and 85.22% [85.17, 85.28] for `ts-pa+voi`, a paired Δ of +0.06 pts [−0.00, +0.11]. The only clear gain is on `pending_surge`: +0.31 pts [+0.22, +0.39].

That gain is about the size of the pending-aware posterior's own gain there. With 200k intents and the schedule resolver, `ts-pa` reaches 93.40% [93.33, 93.47] against 93.14% [93.07, 93.20] for `ts`. The λ-penalty ablation does as well (93.38%). So the survival model adds nothing over the crude penalty, and the allocator adds little on top of either.

The budget curve is flat. At 50%, 75%, 100% and 125% of the schedule budget, Δ incident-window success is +0.09, +0.13, +0.15 and +0.14 pts on the two focus scenarios. In this world, **when** checks are spent matters little compared with **how many**, and even that matters little.

![Incident-window success vs status-check budget](charts/allocator-limits-holdout-budget-curve.png)

### 4.4 H3: NPCI limits and resolution speed — mixed

On `upi_2025_03_replay`:

| Policy | NPCI violations / run | Peak calls/s, one bank | Checks per indeterminate | Resolution p90 (min) | Resolved ≤ 10 min % |
| --- | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 0 | 2.0 [2.0, 2.1] | 0.92 | 31.4 [30.5, 32.3] | 79.1 |
| `ts-pa+voi` | 0 | 1.4 [1.3, 1.5] | 0.93 | 37.0 [35.8, 38.2] | 80.0 |
| `ts+naive` † | 233,773 | 7.2 [7.0, 7.5] | 71.15 | 26.8 [26.2, 27.4] | 81.1 |

† Polls every 10 s and bypasses the limits; shown as a reference, not budget-matched.

Railguard has zero violations, and its peak load per bank is 30% below the schedule's and 80% below naive polling's. It resolves slightly more payments within 10 minutes (+0.83 pts [+0.58, +1.06]). But its p90 resolution is 5.7 min slower [+4.4, +6.9], so the "no slower" part of H3 fails at the tail. The allocator spends early checks on informative payments, and some payments wait longer.

Naive polling spends 77× the checks to gain 4.6 min at p90.

### 4.5 Cascade and the feedback-cost term

Cascading a technical decline once is the largest effect in the study. Paired against `ts-pa+schedule`, 50 seeds, all holdout scenarios pooled:
- success: +1.03 pts [+1.02, +1.04];
- incident-window success: +5.16 pts [+5.10, +5.21];
- on the replay: +15.3 pts [+15.2, +15.5].

It costs 1.8 paise more in fees per intent [+1.5, +2.1] and 0.7 more checks per 1,000 intents. About 1.2% of intents cascade. Across 5,400 cascade-experiment runs, the auditor found no double charge and no cascade from an indeterminate attempt.

The κ term is mostly a fee cost. At κ = 2:
- checks fall by only 0.5 per 1,000 intents (−2%);
- fees rise by 7.0 paise per intent (+5%), because PSPs with fewer pending payments charge more in this world;
- success rises by +0.05 pts overall, and incident-window success by +0.50 on `pending_surge`;
- the share of incidents detected drops from 96.8% to 83.3%, because traffic moves away from the PSPs the detector watches.

No κ is recommended.

![Success vs status checks over κ](charts/feedback-cost-holdout-tradeoff-checks.png)

### 4.6 Outage detection

The detector was tuned on train (20 seeds): δ = 0.02, h₁ = 12, with 0.48 false alarms per day and 96.9% of incidents detected. On holdout with 200k intents, the shadow detector under `ts+schedule`:
- detects 100% of detectable incidents;
- with a mean delay of 11.1 min [10.7, 11.6];
- and 0.47 false alarms per day pooled.

Acting on it is mixed:
- `static-elim` improves pooled incident-window success over `static` (85.38% vs 84.92%).
- `ts-elim` is worse than `ts` (84.83% vs 85.23%). The a-priori recovery threshold h_r = 3 is too strict at δ = 0.02, so recovered PSPs stay starved for 150–225 min.

The live service therefore runs the detector as a shadow. A fix is a separate, documented future change.

### 4.7 H4: censoring-aware OPE — supported where censoring is isolated, small in size

With `ts+schedule` evaluated on-policy, every importance weight is 1 and all error comes from censoring. Incident windows, 1-min cutoff, RMSE in points:
- DR-aware: 0.07 [0.07, 0.08];
- DR-drop: 0.15;
- DR-as-failure: 0.34.

The gap shrinks as the cutoff grows (0.04 / 0.07 / 0.11 at 1 h), and is larger in incident windows than in normal ones, as H4 predicts.

The effect is small in absolute terms. Only 0.50% of incident-window rows (0.34% of normal-window rows) are still pending at a 1-min cutoff.

For the off-policy targets `static` and `wrr`, errors are dominated by importance weighting. Aware and naive treatments differ by under 0.05 pts in most cells. The exception is `wrr` on `pending_surge` at a 1-min cutoff, where the DR bias is:
- aware: +0.98 pts;
- drop: +1.90;
- as-failure: −0.76.

So aware is not uniformly best there.

Plain IPS is biased by +6 to +12 pts for every treatment. The logged Monte Carlo Thompson propensities are too small on average: E[1{a}/μ] is 1.04–1.17 per PSP. SNIPS and DR self-normalise this away and stay within ±0.5 pts.

![OPE bias by cutoff, on-policy target, incident windows](charts/ope-holdout-ope-bias-ts-schedule-incident.png)

### 4.8 Model checking

TLC 2.19 found no errors in:
- the main model with 2 intents sharing one bank, safety invariants with symmetry: 727,856 distinct states;
- 1 intent with liveness: 2,622 states.

It rejects the broken variant with a 5-state `NoDoubleCharge` counterexample: a timeout whose bank had in fact captured the payment, a cascade, then a second capture. Removing each guard in turn was caught as the matching property.

### 4.9 Live service

Under a Gatling open-model rate ladder (i5-11320H laptop, Postgres 16 in Docker Desktop on the same host):
- the maximum sustainable rate is 40 intents/s, with route p99 ≤ 50 ms and errors ≤ 0.1%;
- route p50 / p99 / p999 at that rate are 7.6 / 15.6 / 34.9 ms;
- the router keeps up to 80 intents/s and saturates at 100.

Across three runs the sustainable rate varied (under 10, 60 and 40 intents/s). The bottleneck is synchronous Postgres writes inside the router lock, about 3.2 ms per round trip through Docker Desktop, not routing computation.

## 5. Limitations

- **Simulated data.** The world is calibrated to public aggregates. Real PSP and bank behaviour is messier and correlated across banks, PSPs and time. PSP and bank identities are synthetic.
- **Regulation as modelled.** NPCI limits follow public reporting of OC-215. Real integrations have bank-specific rules.
- **Scenario dependence.** Gains depend on the scenario assumptions, and the March 2025 replay is an approximation. Separate holdout scenarios reduce overfitting but don't remove it.
- **Weak headline effect.** The VOI allocator, the main contribution, shows no detection gain and a small success gain at equal budget, and its tail resolution is slower. The pending-aware posterior does no better than a crude penalty. The largest gain comes from the cascade, which is standard engineering done safely.
- **OPE.** Validated only against the simulator's ground truth. Plain IPS with Monte Carlo propensities is badly biased.
- **Detector recovery.** The a-priori recovery threshold makes elimination with Thompson sampling counter-productive. The fix is deferred.
- **TLA+ scope.** The model covers 1–2 intents, 2 PSPs, 2 attempts and 1 bank, with abstract time. The Java code is tied to it by tests and the auditor, not by refinement.
- **Live service.** One instance, one lock, synchronous persistence. Throughput is far below production UPI volumes, and latency was measured on a laptop with the database in Docker Desktop.
- **Determinism.** It holds across thread counts. Cross-platform byte identity is not verified: the reproduce check was run on Windows 11, x86-64 only, and `Math` functions (not `StrictMath`) may differ in the last bit between platforms.

## 6. Related work

Bandit routing for payments was studied by Chaudhary, Rai and Gupta [1], with non-stationary bandits at Dream11, and by Agrawal and Patil [2], who combine feedback control with bandits in Juspay's orchestrator. Adyen reports contextual bandits for payment processing [3] and off-policy evaluation in production [4]. None of these, to our knowledge, treats the status-check budget as a learning budget, or corrects OPE for pending outcomes.

Costly and constrained feedback is studied in bandit theory:
- bandits that pay to observe rewards [5];
- query–reward trade-offs [6];
- constrained feedback in non-stationary bandits [7].

Railguard applies this idea under a hard regulatory budget, with per-item urgency.

Delayed conversions in advertising [8] motivate the survival-based treatment of pending outcomes. The estimators are IPS, self-normalised IPS and doubly robust estimation [9], combined with inverse probability of censoring weighting from survival analysis [10].

1. A. Chaudhary, A. Rai, A. Gupta. *Maximizing Success Rate of Payment Routing using Non-stationary Bandits.* arXiv:2308.01028, 2023.
2. A. Agrawal, H. Patil. *A Control-Theoretic Approach to Dynamic Payment Routing for Success Rate Optimization.* arXiv:2510.16735, 2025.
3. A. Vangara, A. Egg. *Contextual Bandits in Payment Processing: Non-uniform Exploration and Supervised Learning.* arXiv:2412.00569, 2024.
4. A. Egg. *Off-policy Evaluation for Payments at Adyen.* arXiv:2501.10470, 2025.
5. A. D. Tucker, C. Biddulph, C. Wang, T. Joachims. *Bandits with Costly Reward Observations.* UAI 2023, PMLR 216:2147–2156.
6. N. Merlis, Y. Efroni, S. Mannor. *Query-Reward Tradeoffs in Multi-Armed Bandits.* arXiv:2110.05724, 2021.
7. S. Li, J. Li. *Constrained Feedback Learning for Non-Stationary Multi-Armed Bandits.* arXiv:2509.15073, 2025.
8. O. Chapelle. *Modeling Delayed Feedback in Display Advertising.* KDD 2014.
9. M. Dudík, J. Langford, L. Li. *Doubly Robust Policy Evaluation and Learning.* ICML 2011.
10. J. M. Robins, D. M. Finkelstein. *Correcting for Noncompliance and Dependent Censoring in an AIDS Clinical Trial with Inverse Probability of Censoring Weighted (IPCW) Log-Rank Tests.* Biometrics 56(3), 2000.
11. NPCI circular OC-215 (21 May 2025, effective 1 August 2025), and public reporting on the March and April 2025 UPI disruptions.

## 7. Reproducibility

The headline table reproduces with three commands, needing only JDK 21 and git:

```
git clone https://github.com/tharun-0106/Railguard.git
cd Railguard
scripts\reproduce.cmd          (Linux/macOS: sh scripts/reproduce.sh)
```

The script reruns the key-results experiment (about an hour: 61–68 min on an 8-thread laptop). It then checks with `git diff` that the regenerated `RESULTS.md` section and CSVs are identical to the committed ones. Every other table in `RESULTS.md` prints the exact command that generated it.

Further checks:
- `mvnw.cmd verify` runs the unit, property, architecture and Testcontainers integration tests (Docker needed);
- `spec\run-tlc.cmd` model-checks the TLA+ spec;
- `scripts\loadtest.cmd` reruns the latency ladder.

A run's output depends only on its seed, scenario and policy. It is byte-identical for any thread count, and every run's results SHA-256 is in its CSV.
