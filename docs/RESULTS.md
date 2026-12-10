# Railguard — Results

All numbers come from the deterministic simulator. Each section names the scenario, set and seeds.

## Simulator calibration (baseline world)

Scenario `scenarios/baseline.yaml`: one incident-free 24-hour day, 1M expected intents, 4 PSPs, 8 banks, PSP chosen uniformly at random. The baseline world belongs to neither the train nor the holdout set. These figures check the world against public aggregates; they are not a result about routing. Reproduce with `scripts\simulate.cmd --scenario scenarios\baseline.yaml --seed 1`.

Rates are shares of synchronous PSP responses, seeds 1–5 (range across seeds):

| Metric | Target (DESIGN §6) | Seeds 1–5 | Pass |
| --- | --- | --- | --- |
| Technical decline, overall | 0.4–1.5% | 0.91–0.92% | 5/5 |
| Banks with technical decline < 1% | ≥ 6 of 8 | 6 of 8 | 5/5 |
| Technical decline, worst bank (`bank-h`) | ≤ 3% | 2.23–2.31% | 5/5 |
| Business decline, overall | 3–5.5% | 4.40–4.41% | 5/5 |
| Pending, overall | 1–4% | 2.09–2.13% | 5/5 |
| Timeout, overall | ≤ 0.5% | 0.13% | 5/5 |
| Webhook delivery (configured 90%) | 88–92% | 89.77–90.31% | 5/5 |
| Success, overall | — | 92.41–92.46% | — |

Seed 1 per bank (the two weaker banks are `bank-g` and `bank-h`):

| Bank | Attempts | Success | Business | Technical | Pending | Timeout |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| bank-a | 220,129 | 93.14% | 4.45% | 0.64% | 1.64% | 0.13% |
| bank-b | 179,923 | 92.97% | 4.43% | 0.69% | 1.78% | 0.13% |
| bank-c | 140,002 | 92.68% | 4.41% | 0.73% | 2.05% | 0.13% |
| bank-d | 120,137 | 93.09% | 4.35% | 0.79% | 1.63% | 0.14% |
| bank-e | 99,979 | 92.44% | 4.39% | 0.73% | 2.32% | 0.13% |
| bank-f | 79,712 | 92.14% | 4.47% | 0.83% | 2.41% | 0.14% |
| bank-g | 90,231 | 90.62% | 4.33% | 1.70% | 3.22% | 0.13% |
| bank-h | 69,835 | 89.58% | 4.47% | 2.27% | 3.53% | 0.15% |

Seed 1, other figures: 66% of pending attempts eventually succeed; pending-to-final delay p50 2.5 min, p90 33 min, p99 3.3 h; 52% of attempts fall in NPCI peak windows.

Performance: 24 simulated hours, about 1M intents and 2.0M events, run in 1.4–1.7 s of wall time on the dev machine (Windows 11, Temurin 21.0.13). The results SHA-256 is identical across reruns with the same seed and differs between seeds. Since every run is now audited and records per-minute ground truth, a cold single run of the same day takes about 3 s, and about 1.9 s per run in a warm JVM (34 runs in 65 s).

**Sources.** The target bands are the approximations in DESIGN §6, which are based on public reporting of UPI decline and pending rates. Specific citations are still to be added here. The PSP and bank parameters are synthetic, chosen to meet the targets, and do not describe any real institution. Bootstrap CIs are not reported for calibration; they arrive with the experiment runner.

## Scenarios and invariant audit

Eight outage scenarios (DESIGN §6), each in a train and a holdout variant: `scenarios/train/*.yaml` and `scenarios/holdout/*.yaml`. Every file is the baseline world plus time-bounded incidents. Train and holdout differ in timing, length, magnitude and the PSP or bank affected. Tuning may only use train. All figures below come from the simulator and describe the scenarios themselves; they are not results about routing.

**Audit.** Every scenario ran with a trivial static router (every attempt to `psp-a`, propensity 1, no cascade, no status checks) on seeds 1–3, 1M expected intents per day. Each (scenario, seed) ran twice to check R6. Result: **51 of 51 runs clean**, zero violations of R1–R8. Reproduce with `scripts\audit.cmd --set all --seeds 3` (about 3 minutes).

This run cannot show much for the status-check and cascade invariants, because the static router never checks or cascades. Those invariants are exercised by tests:
- Deliberately broken routers run through the simulator, and each violation is caught as the right invariant and only that one:
  - business-decline retry (R1)
  - cascade on pending or timeout (R2, plus R3 where the abandoned attempt later succeeded)
  - a check after 60 s (R4)
  - a fourth check within two hours (R4)
  - a check storm (R5)
  - zero propensity (R7)
  - a ground-truth read during the run (R8)
- A compliant router that cascades and checks at 90 s, 10 min and 60 min comes out clean.
- Table and property tests (jqwik) cover each NPCI rule at its boundary.

Several scenarios share the baseline hash in the audit table. That is expected: their incidents hit PSPs the static router never uses, and incidents draw no randomness.

**Incident windows, from ground truth (seed 1).** This is the probability that an attempt on the incident's targets eventually succeeds, including pending and timed-out attempts that succeed later. PSPs are equally weighted, and methods and banks are weighted by traffic. "In" is the mean and minimum over the window's minutes; "outside" is the same targets over the rest of the day.

| Set | Scenario | Incident | Window (local) | In, mean | In, min | Outside |
| --- | --- | --- | --- | ---: | ---: | ---: |
| train | bank_degradation | bank-c degradation, status API ×0.3 | 10:30–11:30 | 67.2% | 67.2% | 94.1% |
| train | flapping | psp-c, 5 min down / 5 min up | 09:00–12:00 | 73.6% | 53.6% | 93.6% |
| train | peak_rush | traffic ×2.0 | 11:00–12:30 | 93.3% | 93.3% | 93.9% |
| train | peak_rush | psp-b load | 11:00–12:30 | 91.8% | 91.8% | 93.8% |
| train | pending_surge | psp-c UPI pending surge | 15:00–16:00 | 72.3% | 72.3% | 93.7% |
| train | psp_latency_spike | psp-d latency ×6 | 14:00–14:40 | 91.5% | 91.5% | 94.1% |
| train | psp_partial_outage | psp-b | 11:00–11:45 | 58.8% | 58.8% | 93.8% |
| train | slow_drift | psp-a | 08:00–12:00 | 86.8% | 81.9% | 94.0% |
| train | upi_2025_03_replay | synthetic network-wide UPI incident | 12:15–13:00 | 71.4% | 68.5% | 94.0% |
| holdout | bank_degradation | bank-b degradation, status API ×0.2 | 17:40–19:10 | 61.8% | 61.8% | 94.3% |
| holdout | flapping | psp-b, ~2 min down in every 6 | 18:00–20:00 | 73.8% | 33.8% | 93.8% |
| holdout | peak_rush | traffic ×2.5 | 19:00–21:00 | 93.1% | 93.1% | 93.9% |
| holdout | peak_rush | psp-c load | 19:00–21:00 | 90.6% | 90.6% | 93.6% |
| holdout | pending_surge | psp-b UPI pending surge | 18:30–19:45 | 62.6% | 62.6% | 93.9% |
| holdout | psp_latency_spike | psp-a latency ×10 | 19:30–20:30 | 88.7% | 88.7% | 94.0% |
| holdout | psp_partial_outage | psp-a UPI | 18:10–19:20 | 52.2% | 49.0% | 94.1% |
| holdout | slow_drift | psp-d | 13:00–18:00 | 83.4% | 75.1% | 94.1% |
| holdout | upi_2025_03_replay | network-wide UPI disruption | 19:40–21:00 | 59.1% | 54.0% | 94.0% |

**Caveats.**
- **The March 2025 replay is an approximation.** DESIGN §6 cites public reporting that UPI success rates fell to roughly 50–60% for about an hour. The time of day, the split between declines, timeouts and pending, and the 10-minute ramps are assumptions. At full severity, ground-truth UPI success is 54%.
- **The latency spike barely moves ground truth** (88.7–91.5% inside the window). Ground truth counts eventual success, and slow answers mostly still succeed. Its cost shows up as timeouts and indeterminate payments, which the routing and resolution metrics measure.
- **The peak-rush success dip is small by design:** the scenario is about volume.

<!-- BEGIN GENERATED baselines-holdout -->
## Baselines on holdout scenarios

Generated by `scripts\experiments.cmd --set holdout --policies all --seeds 50 --intents 200000`. Set **holdout**, 8 scenarios, seeds 1–50, 198,575–245,985 intents per run. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice with identical results hashes (R6).

Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every 10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a budget-matched comparison; marked †). One attempt per intent: no cascade yet.

Metrics: **success** = intents that eventually moved money (ground truth, pending included) / intents. **Incident-window success** = the same over intents that arrived while an incident was active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one bank received in one second. **Resolution** = time from attempt creation until the router learned the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run. Outage detection is not implemented yet (n/a).

### All scenarios pooled

Per seed, the plain average over scenarios; CI over seeds.

| Policy | Success % | Incident-window success % | NPCI violations |
| --- | ---: | ---: | ---: |
| `static+schedule` | 93.14 [93.12, 93.15] | 84.92 [84.88, 84.97] | 0 |
| `wrr+schedule` | 93.11 [93.10, 93.13] | 82.09 [82.05, 82.13] | 0 |
| `swsr+schedule` | 93.51 [93.49, 93.53] | 85.04 [85.00, 85.09] | 0 |
| `ts+schedule` | 93.48 [93.47, 93.50] | 85.23 [85.20, 85.27] | 0 |
| `ts+naive` † | 93.48 [93.47, 93.50] | 85.22 [85.19, 85.25] | 395445 [391954, 398857] |

### bank_degradation

bank-b declines and pends more on every PSP and its status API shrinks to 20% for 90 minutes.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `static+schedule` | 93.04 [93.02, 93.05] | 61.85 [61.63, 62.07] | 25.54 [25.50, 25.58] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 35.6 [34.9, 36.4] | 77.6 [77.4, 77.8] | 0 | n/a |
| `wrr+schedule` | 93.24 [93.22, 93.26] | 61.81 [61.59, 62.01] | 25.59 [25.54, 25.63] | 1.00 [0.99, 1.00] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.5] | 37.4 [36.6, 38.4] | 77.2 [77.0, 77.4] | 0 | n/a |
| `swsr+schedule` | 93.33 [93.31, 93.35] | 61.78 [61.58, 61.98] | 25.61 [25.57, 25.65] | 1.01 [1.00, 1.01] | 2.3 [2.2, 2.5] | 2.5 [2.5, 2.5] | 37.7 [37.0, 38.3] | 77.0 [76.8, 77.1] | 0 | n/a |
| `ts+schedule` | 93.30 [93.28, 93.32] | 61.95 [61.77, 62.13] | 25.60 [25.56, 25.64] | 1.00 [1.00, 1.00] | 2.3 [2.2, 2.4] | 2.5 [2.5, 2.5] | 37.3 [36.5, 37.9] | 77.0 [76.8, 77.2] | 0 | n/a |
| `ts+naive` † | 93.30 [93.28, 93.32] | 61.82 [61.65, 61.99] | 25.59 [25.55, 25.63] | 77.83 [77.05, 78.63] | 9.4 [9.1, 9.8] | 2.4 [2.3, 2.4] | 30.7 [30.1, 31.3] | 79.2 [79.1, 79.4] | 385055 [381036, 389047] | n/a |

![Success rate over time, bank_degradation](charts/baselines-holdout-bank_degradation.png)

### flapping

psp-b flaps for two hours: about 2 minutes broken in every 6.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.59 [93.55, 93.62] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 | n/a |
| `wrr+schedule` | 93.06 [93.04, 93.07] | 88.36 [88.31, 88.41] | 25.53 [25.49, 25.57] | 1.00 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 38.2 [37.3, 39.1] | 76.9 [76.7, 77.1] | 0 | n/a |
| `swsr+schedule` | 93.91 [93.89, 93.93] | 93.65 [93.61, 93.69] | 25.76 [25.72, 25.80] | 1.02 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.6 [2.5, 2.6] | 39.4 [38.6, 40.2] | 76.5 [76.4, 76.7] | 0 | n/a |
| `ts+schedule` | 93.85 [93.84, 93.87] | 93.54 [93.51, 93.58] | 25.75 [25.71, 25.79] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.5 [37.7, 39.4] | 76.7 [76.5, 76.9] | 0 | n/a |
| `ts+naive` † | 93.85 [93.83, 93.87] | 93.54 [93.51, 93.58] | 25.74 [25.70, 25.78] | 79.34 [78.45, 80.24] | 7.1 [6.8, 7.4] | 2.4 [2.4, 2.4] | 31.7 [31.1, 32.3] | 78.9 [78.8, 79.1] | 366528 [362500, 370514] | n/a |

![Success rate over time, flapping](charts/baselines-holdout-flapping.png)

### peak_rush

Traffic rises 2.5x for two hours in the evening peak; psp-c strains under the load.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `static+schedule` | 92.71 [92.69, 92.73] | 90.61 [90.58, 90.65] | 31.17 [31.12, 31.21] | 0.99 [0.99, 0.99] | 2.3 [2.1, 2.4] | 2.4 [2.4, 2.4] | 36.4 [35.7, 37.0] | 77.4 [77.3, 77.6] | 0 | n/a |
| `wrr+schedule` | 93.53 [93.52, 93.54] | 92.83 [92.81, 92.85] | 31.44 [31.39, 31.49] | 1.00 [1.00, 1.01] | 2.2 [2.1, 2.3] | 2.5 [2.5, 2.5] | 38.5 [37.7, 39.4] | 76.9 [76.7, 77.0] | 0 | n/a |
| `swsr+schedule` | 93.91 [93.89, 93.93] | 93.84 [93.79, 93.88] | 31.56 [31.51, 31.61] | 1.01 [1.01, 1.02] | 2.3 [2.2, 2.4] | 2.5 [2.5, 2.6] | 39.1 [38.4, 40.0] | 76.6 [76.5, 76.8] | 0 | n/a |
| `ts+schedule` | 93.85 [93.84, 93.86] | 93.75 [93.72, 93.77] | 31.54 [31.50, 31.59] | 1.01 [1.00, 1.01] | 2.3 [2.1, 2.4] | 2.5 [2.5, 2.5] | 38.3 [37.6, 39.0] | 76.8 [76.6, 76.9] | 0 | n/a |
| `ts+naive` † | 93.85 [93.84, 93.86] | 93.74 [93.72, 93.77] | 31.54 [31.49, 31.58] | 79.14 [78.40, 79.85] | 9.5 [9.2, 9.8] | 2.4 [2.4, 2.4] | 31.4 [30.8, 31.9] | 79.0 [78.8, 79.2] | 445467 [441348, 449569] | n/a |

![Success rate over time, peak_rush](charts/baselines-holdout-peak_rush.png)

### pending_surge

psp-b's UPI attempts go pending instead of failing for 75 minutes; most pending ones fail, very slowly.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.69 [93.63, 93.75] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 | n/a |
| `wrr+schedule` | 93.30 [93.28, 93.31] | 85.31 [85.23, 85.39] | 25.68 [25.64, 25.72] | 1.16 [1.16, 1.16] | 2.8 [2.7, 3.0] | 3.8 [3.8, 3.8] | 58.7 [58.3, 59.1] | 70.1 [69.9, 70.2] | 0 | n/a |
| `swsr+schedule` | 93.91 [93.89, 93.93] | 93.55 [93.40, 93.67] | 25.77 [25.73, 25.81] | 1.03 [1.02, 1.03] | 2.1 [2.0, 2.2] | 2.6 [2.6, 2.7] | 41.6 [40.7, 42.5] | 76.1 [75.9, 76.3] | 0 | n/a |
| `ts+schedule` | 93.85 [93.83, 93.86] | 93.14 [93.07, 93.20] | 25.76 [25.72, 25.80] | 1.03 [1.02, 1.03] | 2.1 [2.0, 2.2] | 2.6 [2.6, 2.7] | 41.8 [40.8, 42.8] | 75.8 [75.6, 76.0] | 0 | n/a |
| `ts+naive` † | 93.85 [93.83, 93.86] | 93.17 [93.10, 93.24] | 25.75 [25.71, 25.79] | 84.21 [83.29, 85.12] | 7.5 [7.3, 7.8] | 2.5 [2.5, 2.5] | 33.6 [32.9, 34.3] | 78.2 [78.0, 78.3] | 398590 [394014, 402958] | n/a |

![Success rate over time, pending_surge](charts/baselines-holdout-pending_surge.png)

### psp_latency_spike

psp-a answers ten times slower and times out more often for an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.58, 93.69] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 | n/a |
| `wrr+schedule` | 93.76 [93.74, 93.77] | 92.72 [92.67, 92.77] | 25.73 [25.69, 25.77] | 0.96 [0.95, 0.96] | 2.0 [2.0, 2.1] | 2.2 [2.2, 2.2] | 34.6 [33.8, 35.5] | 78.2 [78.1, 78.4] | 0 | n/a |
| `swsr+schedule` | 93.76 [93.74, 93.78] | 91.68 [91.52, 91.85] | 25.71 [25.67, 25.74] | 0.92 [0.91, 0.93] | 2.0 [2.0, 2.1] | 2.0 [2.0, 2.1] | 31.6 [30.8, 32.4] | 79.2 [79.0, 79.4] | 0 | n/a |
| `ts+schedule` | 93.87 [93.85, 93.88] | 93.47 [93.41, 93.53] | 25.75 [25.71, 25.79] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.9 [36.0, 37.8] | 77.2 [77.0, 77.4] | 0 | n/a |
| `ts+naive` † | 93.87 [93.85, 93.88] | 93.50 [93.46, 93.55] | 25.75 [25.71, 25.79] | 77.39 [76.58, 78.18] | 7.0 [6.8, 7.2] | 2.3 [2.3, 2.3] | 30.5 [29.9, 31.1] | 79.4 [79.3, 79.6] | 366028 [362194, 369739] | n/a |

![Success rate over time, psp_latency_spike](charts/baselines-holdout-psp_latency_spike.png)

### psp_partial_outage

psp-a fails 45% of UPI attempts for 70 minutes in the evening peak, with 5-minute ramps.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.58, 93.70] | 25.70 [25.66, 25.73] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 | n/a |
| `wrr+schedule` | 93.32 [93.30, 93.33] | 84.78 [84.68, 84.88] | 25.68 [25.64, 25.72] | 1.00 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.5] | 38.4 [37.4, 39.4] | 76.9 [76.8, 77.1] | 0 | n/a |
| `swsr+schedule` | 93.87 [93.84, 93.89] | 92.90 [92.80, 92.99] | 25.76 [25.72, 25.80] | 1.01 [1.01, 1.02] | 2.1 [2.0, 2.2] | 2.6 [2.5, 2.6] | 38.9 [38.1, 39.7] | 76.6 [76.4, 76.7] | 0 | n/a |
| `ts+schedule` | 93.86 [93.85, 93.87] | 93.29 [93.22, 93.35] | 25.76 [25.72, 25.80] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.4 [37.5, 39.3] | 76.7 [76.5, 76.9] | 0 | n/a |
| `ts+naive` † | 93.86 [93.84, 93.87] | 93.24 [93.17, 93.30] | 25.75 [25.71, 25.80] | 78.66 [77.78, 79.53] | 7.0 [6.7, 7.3] | 2.4 [2.4, 2.4] | 31.4 [30.8, 32.0] | 79.1 [78.9, 79.3] | 364915 [361150, 368714] | n/a |

![Success rate over time, psp_partial_outage](charts/baselines-holdout-psp_partial_outage.png)

### slow_drift

psp-d degrades slowly over four hours to +18% technical declines and +3% pending, then recovers.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.62, 93.67] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 | n/a |
| `wrr+schedule` | 93.32 [93.30, 93.33] | 91.89 [91.86, 91.91] | 25.60 [25.57, 25.64] | 1.00 [1.00, 1.00] | 2.1 [2.1, 2.2] | 2.5 [2.5, 2.5] | 37.9 [37.0, 38.7] | 76.9 [76.8, 77.1] | 0 | n/a |
| `swsr+schedule` | 93.89 [93.87, 93.91] | 93.76 [93.72, 93.81] | 25.76 [25.72, 25.80] | 1.01 [1.01, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 38.5 [37.8, 39.3] | 76.6 [76.4, 76.8] | 0 | n/a |
| `ts+schedule` | 93.82 [93.80, 93.83] | 93.59 [93.57, 93.62] | 25.75 [25.71, 25.79] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.3 [37.3, 39.2] | 76.8 [76.6, 77.0] | 0 | n/a |
| `ts+naive` † | 93.82 [93.80, 93.83] | 93.60 [93.57, 93.63] | 25.73 [25.69, 25.78] | 78.96 [78.07, 79.84] | 7.0 [6.8, 7.3] | 2.4 [2.4, 2.4] | 31.6 [31.0, 32.2] | 78.9 [78.7, 79.1] | 372882 [368744, 377112] | n/a |

![Success rate over time, slow_drift](charts/baselines-holdout-slow_drift.png)

### upi_2025_03_replay

Approximate replay of the March 2025 UPI disruption: UPI success near 50-60% for about an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `static+schedule` | 91.19 [91.17, 91.21] | 58.73 [58.62, 58.85] | 25.37 [25.33, 25.41] | 0.92 [0.91, 0.92] | 2.5 [2.3, 2.6] | 2.0 [2.0, 2.1] | 30.4 [29.9, 30.9] | 79.4 [79.3, 79.6] | 0 | n/a |
| `wrr+schedule` | 91.40 [91.39, 91.42] | 59.06 [58.93, 59.18] | 25.42 [25.38, 25.46] | 0.92 [0.92, 0.93] | 2.5 [2.3, 2.6] | 2.1 [2.0, 2.1] | 31.5 [30.9, 32.1] | 79.2 [79.1, 79.4] | 0 | n/a |
| `swsr+schedule` | 91.50 [91.48, 91.52] | 59.19 [59.08, 59.29] | 25.44 [25.40, 25.47] | 0.92 [0.92, 0.93] | 2.4 [2.3, 2.6] | 2.1 [2.1, 2.1] | 31.2 [30.7, 31.8] | 79.2 [79.0, 79.3] | 0 | n/a |
| `ts+schedule` | 91.46 [91.44, 91.48] | 59.15 [59.03, 59.26] | 25.43 [25.39, 25.47] | 0.92 [0.92, 0.93] | 2.6 [2.4, 2.7] | 2.1 [2.0, 2.1] | 31.1 [30.6, 31.6] | 79.2 [79.1, 79.3] | 0 | n/a |
| `ts+naive` † | 91.46 [91.44, 91.48] | 59.18 [59.08, 59.29] | 25.43 [25.39, 25.47] | 70.63 [70.03, 71.25] | 10.4 [10.1, 10.7] | 2.0 [2.0, 2.0] | 26.5 [26.2, 26.9] | 81.3 [81.2, 81.4] | 464092 [460340, 467948] | n/a |

![Success rate over time, upi_2025_03_replay](charts/baselines-holdout-upi_2025_03_replay.png)

<!-- END GENERATED baselines-holdout -->

<!-- BEGIN GENERATED pending-aware-holdout -->
## Pending-aware posterior on holdout scenarios

Generated by `scripts\experiments.cmd --set holdout --policies ts+schedule,ts-pa+schedule,ts-lambda+schedule --seeds 50 --only pending_surge,upi_2025_03_replay --report pending-aware --intents 200000`. Set **holdout**, 2 scenarios, seeds 1–50, 198,575–201,065 intents per run. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice with identical results hashes (R6).

Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every 10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a budget-matched comparison; marked †). One attempt per intent: no cascade yet.

Metrics: **success** = intents that eventually moved money (ground truth, pending included) / intents. **Incident-window success** = the same over intents that arrived while an incident was active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one bank received in one second. **Resolution** = time from attempt creation until the router learned the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run. Outage detection is not implemented yet (n/a).

Pending-aware variants (DESIGN §8.2) are `ts` plus pseudo-counts for attempts the router has not                     resolved yet, decayed like `ts`'s own counts from each attempt's start. `ts-pa`: each such attempt                     ≥ 30 s old counts as q(a) of a success and f(a) of a technical failure, from a decayed actuarial                     life table of resolution age per (PSP, payer bank, pending/timeout) pooled toward the PSP and                     global curves (60-min half-life, parents worth 20 pseudo-attempts per age bin), refreshed every                     5 s. `ts-lambda` (ablation): λ = 0.5 failures per attempt unresolved after τ = 90 s, no survival                     model. All parameters were fixed before any run and not tuned.

### All scenarios pooled

Per seed, the plain average over scenarios; CI over seeds.

| Policy | Success % | Incident-window success % | NPCI violations |
| --- | ---: | ---: | ---: |
| `ts+schedule` | 92.65 [92.64, 92.67] | 76.14 [76.08, 76.21] | 0 |
| `ts-pa+schedule` | 92.67 [92.65, 92.68] | 76.26 [76.21, 76.31] | 0 |
| `ts-lambda+schedule` | 92.67 [92.65, 92.68] | 76.27 [76.20, 76.33] | 0 |

### pending_surge

psp-b's UPI attempts go pending instead of failing for 75 minutes; most pending ones fail, very slowly.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `ts+schedule` | 93.85 [93.83, 93.86] | 93.14 [93.07, 93.20] | 25.76 [25.72, 25.80] | 1.03 [1.02, 1.03] | 2.1 [2.0, 2.2] | 2.6 [2.6, 2.7] | 41.8 [40.8, 42.8] | 75.8 [75.6, 76.0] | 0 | n/a |
| `ts-pa+schedule` | 93.87 [93.85, 93.88] | 93.40 [93.33, 93.47] | 25.77 [25.73, 25.81] | 1.02 [1.02, 1.02] | 2.1 [2.0, 2.2] | 2.6 [2.6, 2.6] | 40.9 [40.0, 41.8] | 76.2 [76.1, 76.4] | 0 | n/a |
| `ts-lambda+schedule` | 93.87 [93.85, 93.88] | 93.38 [93.32, 93.45] | 25.76 [25.72, 25.80] | 1.02 [1.02, 1.02] | 2.1 [2.0, 2.2] | 2.6 [2.6, 2.6] | 40.9 [39.8, 42.0] | 76.2 [76.0, 76.4] | 0 | n/a |

![Success rate over time, pending_surge](charts/pending-aware-holdout-pending_surge.png)

### upi_2025_03_replay

Approximate replay of the March 2025 UPI disruption: UPI success near 50-60% for about an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Detection |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| `ts+schedule` | 91.46 [91.44, 91.48] | 59.15 [59.03, 59.26] | 25.43 [25.39, 25.47] | 0.92 [0.92, 0.93] | 2.6 [2.4, 2.7] | 2.1 [2.0, 2.1] | 31.1 [30.6, 31.6] | 79.2 [79.1, 79.3] | 0 | n/a |
| `ts-pa+schedule` | 91.46 [91.45, 91.48] | 59.12 [59.02, 59.21] | 25.44 [25.40, 25.47] | 0.92 [0.92, 0.93] | 2.5 [2.4, 2.6] | 2.1 [2.0, 2.1] | 30.9 [30.4, 31.5] | 79.3 [79.2, 79.4] | 0 | n/a |
| `ts-lambda+schedule` | 91.47 [91.45, 91.48] | 59.15 [59.05, 59.26] | 25.43 [25.39, 25.47] | 0.92 [0.92, 0.92] | 2.6 [2.5, 2.8] | 2.0 [2.0, 2.1] | 31.0 [30.4, 31.7] | 79.3 [79.2, 79.5] | 0 | n/a |

![Success rate over time, upi_2025_03_replay](charts/pending-aware-holdout-upi_2025_03_replay.png)

<!-- END GENERATED pending-aware-holdout -->
