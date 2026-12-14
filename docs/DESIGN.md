# Railguard — Design

**Feedback-budgeted routing for UPI:** a payment router that treats NPCI's status-check limits as its learning budget, and evaluates new routing policies from logs whose outcomes are partly still pending.

## 1. Problem statement

A payment router learns which PSP and bank path works by watching outcomes. On UPI, a meaningful share of outcomes arrive late: the payment sits in *pending* for seconds to hours. The only way to learn those outcomes early is a **status check**, and status checks are capped by regulation (NPCI circular OC-215) and by each bank's capacity.

Today, routing and pending resolution are separate systems. The resolver spends the status-check budget on a fixed schedule to close transactions; the router waits for whatever outcomes arrive. During an incident the router keeps sending traffic into a failing path because the evidence is stuck in pending, while the resolver either polls too hard (the April 2025 UPI disruption was traced to a flood of status-check calls) or leaves users waiting.

A second gap follows from the first: before a PSP switches routing policy, it wants to estimate from logs whether the new policy would do better. Standard off-policy evaluation assumes every logged outcome is known. UPI logs are full of outcomes that were still pending when the log was cut, which biases the estimate — and the bias is worst during incidents, exactly when it matters.

**Research question.** Given a fixed, regulated status-check budget, how should a PSP decide where to route new payments and which pending payments to check, to maximise success rate and resolution speed — without violating NPCI limits or charging anyone twice? And how can it evaluate a new policy from logs with censored (pending) outcomes?

## 2. Contributions

| # | Contribution | New? |
| --- | --- | --- |
| C1 | **Value-of-information status-check allocator:** chooses which pending payments to check, trading user urgency against how much the result teaches the router, under hard NPCI and bank-capacity limits. | Formulation and application are new as far as we know; costly-feedback bandit theory exists (§3). |
| C2 | **Pending-aware, feedback-cost-aware routing:** posteriors that use survival estimates for still-pending attempts, plus a penalty for PSPs that consume the check budget. | Combination new; delayed-feedback correction ideas exist in ad-tech. |
| C3 | **Censoring-aware off-policy evaluation** for routing logs with pending outcomes, validated against simulator ground truth. | Application new; OPE for payments exists (Adyen) without this censoring. |
| C4 | **Open, reproducible benchmark:** UPI-style simulator, train/holdout outage scenarios including an approximate March 2025 replay, baselines, equal-budget protocol. | New as an open artifact. |
| C5 | **TLA+ model** of cascade + pending resolution, model-checked for no double charge and no NPCI-limit violation. | Method uncommon in this space. |

Claim wording for README/resume: "novel formulation", "to our knowledge the first open benchmark of…". Never "first in the world".

## 3. Related work (cite in README and report)

- Bandit routing in payments: Chaudhary, Rai, Gupta, *Maximizing Success Rate of Payment Routing using Non-stationary Bandits* (Dream11), arXiv:2308.01028.
- Juspay, control-theoretic dynamic payment routing combining feedback control and bandits (paper on Juspay's orchestrator).
- Adyen: *Contextual Bandits in Payment Processing* (arXiv:2412.00569) — batch-logged delayed feedback; *Off-policy Evaluation for Payments at Adyen* (arXiv:2501.10470).
- Costly / constrained feedback bandits: Tucker et al., *Bandits with Costly Reward Observations* (UAI 2023); Merlis & Mannor, *Query-Reward Tradeoffs in Multi-Armed Bandits* (arXiv:2110.05724); Li & Li, *Constrained Feedback Learning for Non-Stationary MAB* (arXiv:2509.15073).
- Delayed conversions in ad-tech: Chapelle, *Modeling Delayed Feedback in Display Advertising* (KDD 2014).
- Off-policy estimators: IPS, self-normalised IPS, doubly robust (Dudík et al.); inverse probability of censoring weighting (survival analysis).
- NPCI OC-215 (21 May 2025, effective 1 Aug 2025) and reporting on March/April 2025 UPI disruptions.

## 4. Hypotheses (what the experiments must answer)

- **H1** At equal status-check budget, the VOI allocator detects PSP/bank degradations faster than a schedule-based resolver.
- **H2** At equal budget, VOI allocator + pending-aware routing yields higher success rate during incident windows than schedule-based resolver + standard Thompson sampling.
- **H3** Railguard has zero NPCI-limit violations and lower peak per-bank status calls than naive polling during the March 2025 replay, while resolving pending payments no slower than the schedule baseline.
- **H4** Censoring-aware OPE has lower bias and RMSE than naive OPE (drop pending / treat pending as failure), with the largest gap during incidents.

Negative or mixed results are reported as such.

## 5. Invariants

Checked by the simulator's auditor after every run and by live-mode tests. One violation fails the run.

| # | Invariant |
| --- | --- |
| R1 | A business decline is never retried or cascaded. |
| R2 | No cascade from an indeterminate attempt; a new attempt starts only after the previous one is definitively failed. |
| R3 | At most one successful charge per payment intent across all PSPs. |
| R4 | Status checks obey NPCI limits (§7): none before the minimum delay, at most N per payment per window, peak-hour rules for non-customer-initiated checks. |
| R5 | Per-bank status-call rate never exceeds its token-bucket budget. |
| R6 | Determinism: same seed + scenario + policy ⇒ identical results file (SHA-256). |
| R7 | Every decision records policy, candidate scores, chosen PSP and propensity > 0. |
| R8 | Policies and estimators never read simulator ground truth. |

## 6. Simulator (sim-core)

Single-threaded discrete-event simulator: priority queue of timestamped events, `VirtualClock`, seeded RNG per component. Hours of traffic run in seconds.

**World**
- **PSPs** (default 4): fee per transaction, latency distribution (log-normal), per-segment base success rate.
- **Banks** (default 8): traffic share, technical-decline rate, pending rate, pending-resolution delay distribution (mixture: most resolve in minutes, a tail in hours), status API capacity (calls/s).
- **Segments**: method (UPI collect / UPI intent / card / netbanking) × amount band × bank × hour.
- **Arrivals**: non-homogeneous Poisson with daily shape and peak windows.

**Outcomes** (sealed): `Success`, `BusinessDecline(code)`, `TechnicalDecline(code)`, `Pending` (true outcome revealed after a sampled delay), `Timeout` (PSP didn't answer; true outcome hidden).

**Webhooks**: on resolution, a webhook is delivered with probability `p_webhook` (default 0.9) after a small delay; otherwise lost. Lost webhooks are why status checks exist.

**Status API**: returns current true state (resolved or still pending). Calls above a bank's capacity raise that bank's technical-decline and timeout rates for a while — this models retry storms hurting everyone.

**Calibration** (document sources in RESULTS.md): technical declines mostly under 1% per bank with one or two weaker banks; business declines around 5% or under; pending low single-digit %; incident success rates in the March 2025 replay around 50–60% for about an hour (approximation from public reporting).

**Scenarios** (YAML): `psp_partial_outage`, `psp_latency_spike`, `bank_degradation` (routing can't fix it; resolver must not storm it), `flapping`, `slow_drift`, `peak_rush`, `pending_surge` (a PSP's attempts go pending instead of failing — the case where pending-aware methods should matter most), `upi_2025_03_replay`. `scenarios/train/` and `scenarios/holdout/` differ in magnitudes, durations, affected PSPs/banks and timing. Each set also has `quiet_day`, an incident-free day for the outage detector's false-alarm rate; the holdout one is a different day with a different (weekend-like) arrival shape, since the RNG depends only on the seed and a date change alone would replay the train day.

## 7. NPCI limits and the status-check gate

Defaults from public reporting of OC-215 — verify against the circular, keep configurable:
- No status check earlier than **90 s** after the transaction.
- At most **3** checks per transaction within **2 hours**.
- Peak hours **10:00–13:00 and 17:00–21:30**: non-customer-initiated checks rate-limited (configurable per-bank cap).

`StatusCheckGate` enforces these plus a token bucket per bank. Requests the gate refuses are deferred, never dropped silently. Customer-initiated checks (user taps "check status") are allowed within limits and count toward the cap.

## 8. Algorithms (router-core)

### 8.1 Baselines

| Component | Baselines |
| --- | --- |
| Routing | `StaticPriority`, `WeightedRoundRobin`, `SlidingWindowSuccessRate` (ε-explore), `ThompsonSampling` (Beta per (PSP, segment), hierarchical fallback, exponential decay) |
| Resolution | `NaivePoller` (every 10 s, ignores limits — reported only), `ScheduleResolver` (webhook-first; checks at 90 s, ~10 min, ~60 min with jitter, within limits) |

### 8.2 Pending-aware posterior (C2)

For each (PSP, segment) keep resolved successes/failures plus the set of still-pending attempts with their ages. Estimate a resolution survival curve per (PSP, bank) from history: S(a) = P(still pending at age a), and q(a) = P(eventual success | still pending at age a).

Posterior used for routing: Beta(α + Σ q(aᵢ), β + Σ (1 − q(aᵢ))) over pending attempts i older than a minimum age, i.e. fractional imputation. A PSP whose attempts pile up in pending at ages where they usually resolve to failure is penalised before outcomes arrive.

Ablations: no pending information (standard TS); simple penalty (failures += λ · pending older than τ).

Implementation choices (fixed before any run, not tuned):
- **Observed resolution.** The age of an attempt starts at its PENDING or TIMEOUT response and ends when the router *learns* the final outcome (webhook or status check), because a policy sees only observations. So S(a) is the probability that the outcome is still unknown at age a, which is exactly the population that gets imputed.
- **Estimator.** A decayed actuarial life table (Kaplan–Meier for grouped ages) over fixed age bins, from 0 s to 4 h, with the last bin open-ended. Open attempts are right-censored: they are at risk in every bin they have passed and half at risk in the bin they are in. Each attempt carries one decay weight, set at its start; half-life 60 min. Resolutions split into success, technical failure and neutral (a business decline, which TS ignores too). q(a) is the probability of eventual success; the matching eventual-failure share replaces 1 − q, so the two sum to at most 1.
- **Pooling.** Hazards of a (PSP, bank, kind) cell shrink toward the (PSP, kind) curve, which shrinks toward a global curve. Each parent is worth 20 pseudo-attempts per bin, and the global prior is hazard 0.5 with q 0.5. Kind is pending or timeout, kept apart because timeouts end in success far less often.
- **Imputation.** Open attempts at least 30 s old are imputed at all three TS levels: PSP, (PSP, method) and (PSP, method, bank). Each is weighted by TS's own decay from its start. Pseudo-counts are rebuilt when virtual time crosses a 5 s boundary.
- **λ-penalty ablation.** λ = 0.5 and τ = 90 s (the NPCI minimum check delay), with the same decay weights and refresh.

### 8.3 Feedback-cost-aware routing (C2)

Thompson score for PSP p: θ̃ₚ − κ · ĉₚ, where ĉₚ is the estimated status-check cost per payment on p (pending rate × expected checks needed). κ = 0 is an ablation. Report the success-vs-budget trade-off curve over κ.

Implementation choices (approved before any run, not tuned):
- **Estimate.** ĉ(p, b) = r̂(p, b) · k̂(p) for the payment's payer bank b. r̂ is the decayed share of p's responses that were pending or timed out (15-min half-life, as Thompson sampling's counts); the PSP level has a prior of 2% worth 50 responses and the (PSP, bank) level shrinks toward it with weight 10. k̂ is the decayed number of status checks sent for p's attempts per indeterminate response of p (60-min half-life, as the survival curves), with a prior of 1 check worth 20 attempts. It learns only from responses and from the checks actually sent to the status API.
- **Scoring.** The penalty is subtracted from the decision draws and from the Monte Carlo propensity draws, so the logged propensity is that of the penalised argmax; candidate scores are the penalised draws. The posterior the allocator reads is not penalised.
- **Sweep.** κ ∈ {0, 0.1, 0.25, 0.5, 1, 2} on `ts-pa` (policy names `ts-pa-k<κ>`), with the `schedule` resolver so the check count is an outcome, each with and without cascade. A κ variant draws its family's random numbers, so κ = 0 decides exactly like `ts-pa`. The full sweep is reported; no κ is selected from holdout results.

### 8.4 Value-of-information check allocator (C1)

Every tick (e.g. 1 s simulated), for each bank b with available tokens, choose which eligible pending payments to check. Eligible = allowed by the gate now.

Score for pending payment i on PSP p, bank b:

```
score(i) = w_u · U(i) + w_v · P_resolved(i) · V(p, seg)
```

- **U(i), urgency**: customer actively waiting, age relative to user-facing SLA, checks remaining before the cap.
- **P_resolved(i)**: probability a check now returns a resolved state = 1 − S(age_i) / S(age at last check).
- **V(p, seg), information value**: expected reduction in posterior variance of θₚ,seg if the outcome is observed, weighted by **decision relevance** (probability p is the best or near-best PSP for that segment, from Thompson samples) and **suspicion** (outage detector statistic for p or b).

Greedy: pick top-scoring payments up to each bank's available tokens. Results feed the posterior and the outage detector immediately.

**Equal-budget protocol**: the allocator is given a total check budget equal to what `ScheduleResolver` spends on the same seed and scenario (± 1%). It may spend it differently (earlier on suspicious PSPs, never on payments that will resolve via webhook anyway), but not more.

Implementation choices (fixed before any run, not tuned):
- **Budget and pacing.** Reference = `ts+schedule` on the same (scenario, seed): B checks sent over N intents (arrivals come from the world's own RNG stream, so N is the same for every policy). A run at x% earns x·B/N check credits per intent it routes, kept as integer micro-credits rounded down, so its total is at most x·B. Unspent credits carry over; a check needs one whole credit. After the run, |sent − x·B| ≤ 1% of x·B or the experiment fails; a different N also fails it.
- **Tick and eligibility.** A tick every 1 s of simulated time while any attempt is open, idle when credits < 1. Candidates are open attempts the gate would allow now (a side-effect-free preview); greedy by score, then attempt id; a token-bucket or peak-cap refusal closes that bank for the tick. Only previewed checks are requested, so the allocator causes no deferrals.
- **Weights.** w_u = w_v = 1; ablation `voi-u` has w_v = 0.
- **Urgency.** U(i) = (½·[customer waiting] + ½·min(1, age_c / SLA)) × checks left in the window / cap, with age_c the age since creation and SLA = 10 min. The simulator has no customer-initiated signal, so "waiting" is age_c < SLA; live mode sets it on a customer-initiated request.
- **P_resolved.** 1 − S(a) / S(a_last), with a the age since the pending or timeout response (as in §8.2), a_last the age at the last check sent (0 if none), and S from the allocator's own survival estimator (§8.2 defaults) per (PSP, bank, kind).
- **Information value.** V = ΔVar · r · (1 + σ), per (PSP, method, bank). ΔVar is the expected drop in the routing posterior's Beta variance from one more observation (pending pseudo-counts included for `ts-pa`). r = P(θₚ ≥ max_q θ_q − 0.01), from 64 Monte Carlo draws per PSP on the allocator's own stream, cached per segment for 5 s. σ = min(1, CUSUM statistic of p or (p, b), whichever is larger, / h₁) from the run's first detector, which in non-`-elim` runs steers checks but never routing. V is divided by its maximum over the tick's candidates so both terms lie in [0, 1].
- **Feeding.** A check result reaches the routing posterior, every detector and the allocator's survival estimator in the same simulator event. The allocator needs a Thompson-family routing policy.

### 8.5 Outage detection

One-sided CUSUM per (PSP, bank) and per PSP on the technical-failure indicator, reference rate from a slow EWMA. Inputs include outcomes learned from status checks. Health: `HEALTHY` → `DEGRADED` (h₁) → `DOWN` (h₂). Recovery needs probe successes over a cool-down (hysteresis). `DOWN` PSPs are excluded; `DEGRADED` capped at a probe share.

Implementation choices (approved before any run):
- **Signal.** Per attempt one indicator: 1 for a technical decline or a timeout response (counted when it happens; its later resolution is ignored), 0 for a success; a pending attempt counts when its final outcome is observed (webhook or status check). Business declines and pending responses carry no signal.
- **CUSUM.** Bernoulli log-likelihood-ratio CUSUM of p₁ = p₀ + δ against p₀, where p₀ is the key's time-decayed failure rate (60-min half-life, prior 1% worth 50 observations, floor 0.2%), learned only while the key is `HEALTHY`. S ≥ h₁ ⇒ `DEGRADED`, S ≥ h₂ = 2·h₁ ⇒ `DOWN`.
- **Recovery.** While unhealthy, a reverse CUSUM accumulates evidence for p₀ over p₁; the key returns to `HEALTHY` when it reaches h_r = 3 and the key has spent at least the 5-min cool-down in its state.
- **Elimination** (wrapper for any policy, `-elim`). A PSP's health for a payment is the worse of its PSP and (PSP, payer bank) states. The wrapped policy routes among healthy PSPs only (every policy supports a restricted eligible set). Each `DEGRADED` PSP, and each `DOWN` PSP after its cool-down, is probed with probability ρ = 0.05 per attempt; a `DOWN` PSP in its cool-down gets nothing. If no PSP is healthy, the wrapped policy routes among the probeable PSPs, else among all. Propensities stay exact: ρ for a probe, (1 − ρ·#probed) × the wrapped policy's restricted propensity otherwise.
- **Tuning.** Only δ and h₁ are tuned, on `scenarios/train` only (`--set train --tune`): `ts+schedule` with a grid of shadow detectors (δ ∈ {0.02, 0.05, 0.10, 0.20}, h₁ ∈ {2, 3, 4, 6, 8, 12, 16, 24, 32}), 20 seeds, 200k intents. Rule: lowest mean detection delay (a miss counts as the incident's length) among configurations with ≤ 1 false alarm per simulated day; ties to fewer false alarms. The choice is frozen in `config/detector.yaml`, which every other run reads.
- **Metrics.** Detectable incident = one that changes failures (tech-decline, timeout, pending or pending-success effects). Target keys = its (PSP, bank) paths, plus its PSPs if it covers every bank. Detection delay = start to first unhealthy target key; recovery = end until all target keys are healthy (censored at run end); false alarm = a key turning unhealthy outside every incident targeting it (+30 min grace), per simulated day. Every run carries a detector: the active one in `-elim` policies, a non-routing shadow otherwise.

### 8.6 Cascade

Attempt states per intent: `CREATED → ATTEMPTING(psp, n) → SUCCEEDED | FAILED_DEFINITE | INDETERMINATE → SUCCEEDED | FAILED_DEFINITE`. Business decline ⇒ stop. Technical decline ⇒ next-best untried PSP, up to `maxAttempts` (default 2) and the user's time budget. Indeterminate ⇒ never cascade; hand to resolver. Idempotency key per attempt = f(intent id, attempt n). Decline codes mapped once in `DeclineCodes.java`, shared with the simulator.

Implementation choices (approved before any run, not tuned):
- **User's time budget.** A cascade starts only if the technical decline arrives within 60 s of the intent's first attempt.
- **Indeterminate.** An intent whose attempt went pending or timed out never cascades, even if the resolver later learns that attempt was a technical decline: the resolution ends the intent.
- **Guard.** `IntentCascade` refuses to start an attempt unless the intent is new or the previous attempt was a technical decline the rules let cascade. The cascade is routed by the policy restricted to the untried PSPs, so its logged propensity is the restricted one.
- **Idempotency key.** `<intentId>-<n>`.
- **Experiments.** Cascading is opt-in (`+cascade` policy suffix), so earlier results stay byte-identical. Fees are charged per attempt, so a cascade pays two fees. A budgeted resolver earns check credit on first attempts only.

## 9. Off-policy evaluation (ope) (C3)

**Logs**: per decision — context, candidate set, chosen PSP, propensity of the chosen PSP under the logging policy (Thompson propensities estimated by M Monte Carlo samples at decision time; enforce an ε floor so propensities are never 0), outcome and the time it became known (or "pending at cutoff" with age).

**Estimators**: Direct Method (outcome model per PSP/segment), IPS, SNIPS, Doubly Robust.

**Censoring handling**:
- Naive A: drop pending-at-cutoff rows.
- Naive B: treat pending as failure.
- Proposed: inverse probability of censoring weighting (weight resolved rows by 1 / P(resolved by cutoff | features)) combined with DR, where the outcome model uses q(a) for pending rows.

**Validation**: the simulator runs the target policy online on the same seeds to get its true value. Report bias, variance and RMSE per estimator, split by normal vs incident windows and by log cutoff delay (1 min, 10 min, 1 h).

Implementation choices (fixed before any run, not tuned):
- **Policies.** The logging policy is `ts+schedule`. Targets must have a fixed action distribution: `static` (one-hot on the cheapest PSP) and `wrr` (∝ 1/fee), each run online with `schedule`. `ts` itself is also a target, on-policy: every weight is 1, and DM uses the chosen PSP's prediction. Its errors come from censoring alone.
- **Log.** One row per decision, built only from what the router saw: context, candidates, chosen PSP, logged propensity, the PSP response (final, pending or timeout) and its time, and the first final outcome a webhook or status check reported and its time (if ever). One attempt per intent; no cascade.
- **Windows and cutoff.**
  - Incident window: an incident's [start, end), over the intents it covers, by arrival minute as in the incident-window success rate.
  - Normal window: a whole hour with no incident active and none ended in the 30 min before it.
  - Each window is estimated from a snapshot taken d ∈ {1 min, 10 min, 1 h} after it ends. Rows learned by then are observed (reward 1 for success, 0 otherwise); the rest are pending at cutoff, with age = snapshot − response time.
  - Windows ending less than 1 h before arrivals stop are dropped, because the router stops observing when the run stops.
- **Censoring model.** The router's own life table (§8.2 defaults: per (PSP, bank, pending/timeout), 60-min half-life, pooled) is fed the log's indeterminate responses and learned outcomes, as far as each snapshot shows them. It gives:
  - q(a) for a pending row;
  - for an observed indeterminate row with censoring age C, the probability it would be observed given its outcome: (q(0) − S(C)·q(C)) / q(0) for a success, ((1 − q(0)) − S(C)·(1 − q(C))) / (1 − q(0)) otherwise.

  Conditioning on the outcome is required. Without it, rows resolved early are mostly successes whenever failures resolve slowly, and IPCW reduces to dropping pending rows. Observe probabilities are floored at 0.05; a final response has probability 1.
- **Estimators.** 4 × 3. DM, IPS, SNIPS and DR, each with drop (naive A: rows and contexts removed), as-failure (naive B) and aware.
  - Aware IPS and SNIPS weight observed rows by 1 / observe probability.
  - Aware DM imputes q(a) for pending rows.
  - Aware DR = aware DM + the IPCW-weighted residuals of observed rows.
  - DM's outcome model is the mean per (PSP, method, payer bank) on the window's rows, shrunk to (PSP, method), PSP and the window mean, each parent worth 10 pseudo-rows.
- **Truth and metrics.** Truth is the target run's ground-truth success over the window's intents; arrivals are identical across runs. Error = estimate − truth, in points.
  - Bias: the per-seed mean over scenarios and windows of a type, with a 95% bootstrap CI over seeds.
  - RMSE: the root of the per-seed mean squared error, whose CI is the root of that mean's CI.
  - Paired comparison: the per-seed difference in mean absolute error, aware minus each naive treatment.

## 10. TLA+ model (spec) (C5)

Model one or a few payment intents, two PSPs, pending, lost webhooks, status checks with the NPCI limits, cascade.

- **Safety**: `NoDoubleCharge` (≤ 1 captured attempt per intent), `NoBusinessRetry`, `NoCascadeFromIndeterminate`, `ChecksWithinLimits`.
- **Liveness** (with fairness): every intent eventually reaches a final state if at least one of webhook or status check eventually succeeds.
- Run with TLC in CI. Include a deliberately broken variant (cascade on timeout) that TLC must reject, to show the model has teeth.

Implementation choices (approved before writing the spec):
- **Scope.** `spec/Railguard.tla` mirrors `IntentCascade` and `StatusCheckGate`. Routing and check allocation are left arbitrary: the router may try any untried PSP, and may check any unresolved indeterminate attempt, customer-initiated or not, whenever the gate allows it. The rules are only guards, so the properties hold for every policy and allocator.
- **Outcomes.** A timeout hides the bank's state: open, success or failed. A pending attempt is open until the bank settles it. A settled indeterminate attempt sends a webhook, which may be lost. A status check returns the bank's current state. `NoDoubleCharge` counts attempts whose bank state is success, i.e. money captured, whether or not the router knows.
- **Time.** Time is discrete, and the NPCI constants are scaled down to ticks: no check before age 1, and at most 2 checks per attempt in any 3 ticks. These stand in for 90 s and 3 per 2 h, and the safety argument does not depend on the values. Ages saturate: an attempt's at MinDelay, frozen once its outcome is known, and the intent's time since its first attempt just past the user's time budget. Check times are kept as ages inside the window, and stop aging once the attempt is resolved, as the gate forgets it. Time can therefore run forever, which liveness needs, while the state space stays finite.
- **Bank.** All intents share one bank, the worst case for contention. The token bucket becomes a capacity of 1 check per tick, with no burst. In peak ticks, non-customer checks are capped, at 0 in the checked configuration. Customer-initiated checks count toward the per-attempt cap.
- **Configurations.** All use 2 PSPs, at most 2 attempts per intent, cascade only within 1 tick of the first attempt, and a 2-tick day with 1 peak tick.
  - `Railguard.cfg` checks the safety invariants with 2 intents sharing the bank, under symmetry reduction over intents and PSPs.
  - `Railguard_liveness.cfg` checks the invariants and liveness with 1 intent and no symmetry, which is unsound with liveness checking.
  - The split keeps CI fast. One run with 2 intents, liveness and no symmetry has 2.9M distinct states, and took about 9 min for safety alone on 8 cores.
  - Liveness is per intent, and another intent can only hold the bank for one tick at a time.
- **Liveness.** Each intent eventually ends, and stays ended (`<>[]`). This holds under weak fairness of time, attempts, PSP responses, bank settlement and webhook delivery-or-loss, and **strong** fairness of status checks.
  - A webhook may be lost every time; a check the gate allows again and again is eventually sent. That is the "status check eventually succeeds" case.
  - Strong fairness is chosen because, with other traffic, a check's enabledness flickers with the bank's capacity.
- **Broken variant.** `Railguard_broken.tla` extends the main module and defines `BrokenMayCascade`, which also cascades on a timeout. Its cfg substitutes it for `MayCascade`, so the two models cannot drift apart. It checks `NoDoubleCharge` rather than `NoCascadeFromIndeterminate`, so the counterexample shows the harm, not the rule restated. A late outcome of an attempt that is no longer the intent's current one, reachable only in the broken model, is recorded and leaves the intent's state alone.
- **Tooling.** `spec/run-tlc.cmd` / `.sh` download `tla2tools.jar` v1.7.4 and verify its pinned SHA-256. They pass only if:
  - both main configurations report no error, and
  - the broken model exits with TLC's safety-violation code (12) and reports `NoDoubleCharge`.

  The broken model runs on one worker, so its breadth-first counterexample is a shortest one and the same on every run.

## 11. Architecture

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

## 12. Live service API (v1)

| Method and path | Does |
| --- | --- |
| `POST /v1/route` | Payment context in; `Decision` out (psp, attempt key, scores, propensity, reason). |
| `POST /v1/outcomes` | Report attempt outcome (success, decline code, pending, timeout, latency). |
| `POST /v1/webhooks/{psp}` | Webhook receiver, dedup on event id. |
| `GET /v1/payments/{intentId}` | Attempts, decisions, status checks, state. |
| `GET /v1/health/psps` | Health per PSP and (PSP, bank). |
| `GET /v1/checks/queue` | Pending payments with allocator scores and gate status. |
| `GET /actuator/prometheus` | Metrics. |

Tables (Flyway): `payment_intents`, `attempts`, `decisions` (with propensity), `status_checks`, `webhook_events`. Policy state in memory, rebuilt from recent rows on startup. The allocator runs as a scheduled task on virtual threads; the gate is the only status-API client.

Implementation choices (approved before writing the service):
- **Defaults.** Routing is `ts-pa`, the resolver is `voi`, and cascade is on (`CascadeRules.defaults()`). κ = 0. The outage detector runs as a shadow: it feeds health, metrics and the allocator's suspicion. Elimination is configurable but off by default, because of the open recovery-threshold issue (§8.5 results). The world defaults copy `scenarios/baseline.yaml`. The detector copies `config/detector.yaml`, and a test fails if the two drift apart.
- **Budget.** `voi` earns 0.025 checks per routed intent, about what `ts+schedule` spends per intent in the simulator. Every check still goes through the gate.
- **Status API.** `GET {statusUrl}/{attemptKey}` per PSP, answering `{"status", "declineCode"}`. An error, a timeout, an unreadable answer or a PSP without a URL counts as `UNAVAILABLE` and is recorded. There is no customer-initiated check endpoint.
- **Ids.** The client sends `intentId` as a positive long. The attempt key is `<intentId>-<n>`. The service derives the amount band and hour of day (zone offset +05:30). Unknown banks are refused, because the gate needs their capacity.
- **Threads and time.** One instance. Router-core classes run under one lock, and every database write happens inside it. Router time never goes back. Resolver tasks go into the router's own queue, and every due task runs in time order before any other operation, as in the simulator's event loop. A timer on virtual threads only wakes the router.
- **Order.** Every observation (PSP response, webhook, status-check answer) and every check sent takes the next sequence number, stored with the row.
- **Rebuild.** At startup the router replays, in sequence order, everything from the last 4 h, plus every open intent and open attempt of any age:
  - the policy and detector observe the same outcomes;
  - the allocator's survival estimator gets the same openings and resolutions;
  - the gate gets the same checks, with its client muted, so per-attempt windows and token buckets come back exactly;
  - the resolver takes back its open attempts and their check history (`BudgetedResolver.restore`), with credit = 0.025 × first attempts in the window − allocator checks in the window, at least 0.

  The detector's 60-min reference rate loses evidence older than 4 h.
- **Edge cases.** A webhook that arrives before the attempt's pending response is stored, then applied when that response comes. An identical repeated response returns 200; a conflicting one returns 409. Webhooks are deduplicated on (PSP, event id).
- **Errors.** problem+json: 400 for invalid content, 404 for unknown ids, 409 when the cascade state refuses the request.

## 13. Experiments and results to publish (docs/RESULTS.md)

All on `scenarios/holdout`, ≥ 50 seeds, 95% bootstrap CIs, equal check budget where resolvers are compared.

1. **Headline (H1, H2)**: detection delay and incident-window success rate — schedule resolver + TS vs VOI allocator + pending-aware TS. Chart: success rate over time during `upi_2025_03_replay` and `pending_surge`.
2. **H3**: status calls per pending payment, peak calls/s per bank, time-to-resolution distribution, NPCI violations (Railguard 0; naive poller reported).
3. **Ablations**: no pending-aware posterior; allocator urgency-only (w_v = 0); κ = 0; no detector.
4. **Budget curve**: incident success rate vs status-check budget (50%, 75%, 100%, 125% of schedule baseline).
5. **H4**: OPE bias/RMSE per estimator, normal vs incident windows, by cutoff delay.
6. **Live**: Gatling p50/p99/p999 decision latency and throughput.
   Load-test choices (approved before writing the load test):
   - **Traffic.** Open model, one virtual user per payment intent, drawn from the baseline world with the simulator's own `OutcomeModel` (off-peak, no overload). The user sends `POST /v1/route`, then `POST /v1/outcomes`. A technical decline that the router lets cascade routes again. Pending and timeout attempts get their true outcome by webhook 2–20 s later (compressed), so nothing stays open. Status URLs are unset, so the rare check answers `UNAVAILABLE`.
   - **Ladder.** A 30 s unmeasured warm-up runs at the first level's rate. Then each level of a roughly geometric ladder (10 … 2000 intents/s) has a 10 s ramp, a 60 s hold and a 15 s gap. Only requests started in a hold are measured. The ladder runs past SLO failures and stops after the first saturated level, so the table shows the whole latency curve.
   - **Sustainable.** A level is sustainable when `/v1/route` p99 ≤ 50 ms and errors (non-2xx, timeout or connection failure, all endpoints) ≤ 0.1%. The max sustainable rate is the highest level that passes with every lower level passing too.
   - **Saturated.** A level is saturated when errors exceed 1%, or when routes completed OK within the hold (whenever they started) fall below 95% of the offered rate per second, i.e. requests queue faster than the router clears them. The throughput limit is the highest level below the first saturated one.
   - **Measurement.** Latency is measured client-side, inside the simulation, from just before the request to just after its response is handled. It goes into an HdrHistogram in µs per (level, endpoint).
   - **One command.** `scripts\loadtest.cmd` builds, starts compose Postgres, drops and recreates a dedicated `loadtest` schema (`public` is never touched), starts the service jar (`-Xmx1g`, seed 42), runs the ladder and stops the service. It writes a generated section of `RESULTS.md` with the machine specs and `docs/results/live-loadtest.csv`. `mvnw.cmd -pl loadtest gatling:test` on its own targets an already running service at `-DbaseUrl`.
7. **TLA+**: states explored, properties checked, broken variant rejected.
8. **Key results and reproduction** (the README's table; approved before the run):
   - **Run.** One holdout run, `--seeds 50 --intents 100000 --report key-results`, with the policies `ts-pa+schedule`, `ts-pa+schedule+cascade`, `ts+schedule`, `ts-pa+voi`, `ts-pa+voi+cascade`, `ts+naive`, in that order. `ts-pa+schedule` comes first, so it is the reference for the cascade comparisons. Allocator comparisons stay paired against `ts+schedule`, the budget reference.
   - **Overlap with earlier sections.** Runs are deterministic, and bootstrap streams are seeded per (scenario, policy, metric). So every policy except `ts-pa+voi+cascade` reproduces its published numbers exactly. `ts-pa+voi+cascade` is the live service's default setup, and is reported whatever it shows.
   - **Check.** `scripts\reproduce.cmd` / `.sh` take no arguments. They rerun that command into `docs/`, then `git diff --ignore-cr-at-eol --exit-code` the generated section of `RESULTS.md` and the two `key-results-holdout` CSVs against the committed files. They print `REPRODUCED` only if there is no difference. Charts are rewritten but not compared, because font rendering differs between machines.

## 14. Honest limitations (README + report)

- Simulated data calibrated to public aggregates; real PSP and bank behaviour is messier and correlated.
- NPCI rules modelled from public reporting of OC-215; real integrations have bank-specific rules.
- Gains depend on scenario assumptions; holdout scenarios reduce but don't remove overfitting.
- OPE validated only against the simulator's ground truth.
- The TLA+ model covers a small number of intents and PSPs.
