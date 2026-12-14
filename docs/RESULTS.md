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

<!-- BEGIN GENERATED detector-tuning-train -->
## Outage-detector tuning on train scenarios

Generated by `scripts\experiments.cmd --set train --tune`. Set **train** only, 9 scenarios (the quiet day included), seeds 1–20, 200,000 intents per run, routing `ts+schedule` with every configuration attached as a shadow detector (same observation stream, no effect on routing), 180 runs, all audited clean. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples).

Rule, fixed before tuning: among configurations with at most 1 false alarms per simulated day (all keys, all runs), the lowest mean detection delay over detectable incidents, a miss counting as the incident's full length; ties to fewer false alarms. Only δ (the failure-rate shift the CUSUM looks for) and h₁ (the DEGRADED threshold) are tuned; h₂ = 2·h₁ and the rest were fixed beforehand. **Chosen and frozen in `config/detector.yaml`: δ = 0.02, h₁ = 12, h₂ = 24, h_r = 3, cool-down 5 min, ρ = 0.05.** Holdout runs read that file unchanged.

| δ | h₁ | False alarms / day | Delay, miss = length (min) | Detected % | Delay of detected (min) | Recovery (min) | |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| 0.02 | 2 | 372.57 [370.05, 375.22] | 0.0 [0.0, 0.0] | 100.0 | 0.0 [0.0, 0.0] | 606.6 [594.2, 618.8] | over FA cap |
| 0.02 | 3 | 156.63 [154.27, 158.97] | 0.1 [0.1, 0.2] | 100.0 | 0.1 [0.0, 0.2] | 543.7 [533.9, 555.2] | over FA cap |
| 0.02 | 4 | 62.11 [60.25, 64.00] | 0.8 [0.4, 1.2] | 100.0 | 0.8 [0.4, 1.2] | 507.3 [483.7, 529.2] | over FA cap |
| 0.02 | 6 | 8.70 [8.08, 9.37] | 6.3 [5.2, 7.6] | 100.0 | 6.3 [5.2, 7.6] | 365.5 [340.1, 388.7] | over FA cap |
| 0.02 | 8 | 1.24 [1.10, 1.39] | 12.0 [11.0, 13.1] | 100.0 | 12.0 [11.0, 13.1] | 157.1 [128.9, 184.7] | over FA cap |
| 0.02 | 12 | 0.48 [0.46, 0.50] | 22.0 [20.1, 24.0] | 96.9 [93.8, 99.4] | 20.2 [18.7, 21.7] | 40.0 [37.7, 42.3] | **chosen** |
| 0.02 | 16 | 0.46 [0.43, 0.48] | 33.1 [31.3, 35.1] | 93.8 [90.6, 96.9] | 30.2 [28.3, 32.2] | 36.0 [34.0, 38.0] |  |
| 0.02 | 24 | 0.41 [0.37, 0.44] | 61.7 [58.8, 65.0] | 65.6 [62.5, 69.4] | 51.4 [45.1, 57.0] | 36.7 [33.8, 39.7] |  |
| 0.02 | 32 | 0.26 [0.22, 0.30] | 82.9 [80.6, 85.1] | 36.3 [32.5, 40.0] | 38.0 [28.5, 48.2] | 37.7 [32.4, 43.2] |  |
| 0.05 | 2 | 953.18 [948.76, 957.22] | 0.0 [0.0, 0.0] | 100.0 | 0.0 [0.0, 0.0] | 349.7 [326.3, 373.0] | over FA cap |
| 0.05 | 3 | 433.68 [430.07, 437.29] | 0.1 [0.1, 0.1] | 100.0 | 0.1 [0.1, 0.1] | 168.0 [159.1, 177.9] | over FA cap |
| 0.05 | 4 | 178.23 [175.99, 180.50] | 0.9 [0.6, 1.4] | 100.0 | 0.9 [0.6, 1.4] | 100.1 [89.0, 112.1] | over FA cap |
| 0.05 | 6 | 28.82 [27.28, 30.44] | 4.5 [3.6, 5.4] | 100.0 | 4.5 [3.6, 5.4] | 62.3 [57.4, 67.6] | over FA cap |
| 0.05 | 8 | 4.80 [4.48, 5.15] | 10.0 [8.5, 11.5] | 100.0 | 10.0 [8.5, 11.5] | 47.1 [43.8, 50.4] | over FA cap |
| 0.05 | 12 | 0.87 [0.78, 0.97] | 23.2 [21.0, 25.1] | 90.6 [88.8, 93.1] | 16.2 [15.0, 17.4] | 32.3 [30.4, 34.3] |  |
| 0.05 | 16 | 0.65 [0.58, 0.72] | 29.7 [27.9, 31.3] | 86.3 [83.8, 88.8] | 20.8 [19.2, 22.4] | 25.6 [23.8, 27.4] |  |
| 0.05 | 24 | 0.38 [0.34, 0.43] | 40.7 [38.6, 42.8] | 78.8 [75.0, 81.9] | 32.3 [30.1, 34.4] | 22.4 [21.0, 24.0] |  |
| 0.05 | 32 | 0.26 [0.22, 0.29] | 53.4 [51.2, 55.6] | 68.8 [65.0, 72.5] | 38.7 [32.5, 44.2] | 22.5 [20.0, 25.3] |  |
| 0.1 | 2 | 1885.20 [1880.72, 1890.00] | 0.0 [0.0, 0.0] | 100.0 | 0.0 [0.0, 0.0] | 192.5 [180.8, 203.9] | over FA cap |
| 0.1 | 3 | 740.58 [735.99, 745.42] | 0.1 [0.1, 0.2] | 100.0 | 0.1 [0.1, 0.2] | 91.3 [79.3, 102.7] | over FA cap |
| 0.1 | 4 | 330.40 [327.20, 333.65] | 0.9 [0.5, 1.2] | 100.0 | 0.9 [0.5, 1.2] | 42.1 [38.3, 46.1] | over FA cap |
| 0.1 | 6 | 57.32 [55.69, 59.02] | 4.4 [3.2, 5.8] | 100.0 | 4.4 [3.2, 5.8] | 28.5 [27.3, 29.7] | over FA cap |
| 0.1 | 8 | 9.99 [9.44, 10.55] | 12.4 [10.4, 14.3] | 96.9 [94.4, 98.8] | 10.1 [7.8, 12.3] | 27.4 [25.8, 28.9] | over FA cap |
| 0.1 | 12 | 0.81 [0.69, 0.95] | 23.9 [21.3, 26.7] | 89.4 [86.3, 92.5] | 16.6 [14.4, 18.9] | 22.0 [20.5, 23.5] |  |
| 0.1 | 16 | 0.34 [0.28, 0.41] | 34.3 [31.7, 37.0] | 81.9 [78.8, 85.0] | 23.3 [20.1, 26.1] | 18.8 [17.7, 19.9] |  |
| 0.1 | 24 | 0.14 [0.10, 0.18] | 43.7 [41.3, 46.2] | 72.5 [68.8, 76.3] | 29.7 [24.4, 34.0] | 15.5 [14.0, 17.2] |  |
| 0.1 | 32 | 0.06 [0.03, 0.09] | 52.2 [50.3, 54.0] | 63.1 [60.0, 66.3] | 19.3 [13.0, 26.3] | 13.4 [12.1, 14.7] |  |
| 0.2 | 2 | 2655.94 [2645.91, 2666.48] | 0.0 [0.0, 0.0] | 100.0 | 0.0 [0.0, 0.0] | 157.5 [147.4, 167.8] | over FA cap |
| 0.2 | 3 | 1150.46 [1141.96, 1158.50] | 0.2 [0.1, 0.3] | 100.0 | 0.2 [0.1, 0.3] | 37.6 [27.7, 49.3] | over FA cap |
| 0.2 | 4 | 531.42 [526.47, 536.49] | 0.9 [0.6, 1.1] | 100.0 | 0.9 [0.6, 1.1] | 18.2 [16.7, 19.7] | over FA cap |
| 0.2 | 6 | 94.19 [91.51, 96.93] | 4.1 [3.1, 5.1] | 100.0 | 4.1 [3.2, 5.1] | 14.0 [12.8, 15.3] | over FA cap |
| 0.2 | 8 | 16.86 [15.95, 17.83] | 11.8 [9.5, 14.1] | 98.1 [96.3, 100.0] | 10.5 [8.4, 12.8] | 12.4 [11.3, 13.7] | over FA cap |
| 0.2 | 12 | 0.56 [0.40, 0.76] | 32.1 [29.0, 34.9] | 81.9 [79.4, 84.4] | 21.3 [17.5, 24.8] | 12.5 [11.4, 13.7] |  |
| 0.2 | 16 | 0.08 [0.06, 0.11] | 43.2 [40.0, 46.3] | 70.6 [65.6, 75.0] | 23.1 [16.6, 29.5] | 12.9 [11.7, 14.1] |  |
| 0.2 | 24 | 0.02 [0.00, 0.03] | 50.9 [49.3, 52.4] | 59.4 [56.3, 62.5] | 9.7 [4.7, 15.6] | 11.2 [9.8, 12.6] |  |
| 0.2 | 32 | 0.01 [0.00, 0.02] | 53.9 [52.6, 55.1] | 55.0 [52.5, 57.5] | 5.5 [4.5, 6.6] | 5.7 [4.5, 7.0] |  |

<!-- END GENERATED detector-tuning-train -->

<!-- BEGIN GENERATED detection-holdout -->
## Outage detection and elimination on holdout scenarios

Generated by `scripts\experiments.cmd --set holdout --policies static+schedule,static-elim+schedule,ts+schedule,ts-elim+schedule --seeds 50 --report detection --intents 200000`. Set **holdout**, 9 scenarios, seeds 1–50, 198,575–245,985 intents per run. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice with identical results hashes (R6).

Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every 10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a budget-matched comparison; marked †). One attempt per intent: no cascade yet.

Metrics: **success** = intents that eventually moved money (ground truth, pending included) / intents. **Incident-window success** = the same over intents that arrived while an incident was active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one bank received in one second. **Resolution** = time from attempt creation until the router learned the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run.

Outage detection (DESIGN §8.5): every run has a CUSUM detector per PSP and per (PSP, payer bank) on the technical-failure signal (technical declines and timeouts count as failures, successes as not, pending attempts when resolved), with the frozen configuration from `config/detector.yaml` (δ = 0.02, h₁ = 12, h₂ = 24, h_r = 3, cool-down 5 min, ρ = 0.05; thresholds tuned on train scenarios only). It routes only in `-elim` policies and watches as a shadow everywhere else. **Detected** = detectable incidents (those that change failures) with a target key (the incident's (PSP, bank) paths, and its PSPs when it covers every bank) unhealthy before the incident ends. **Detection delay** = incident start to the first unhealthy target key, over detected incidents. **Recovery** = incident end until every target key is healthy again. **False alarms / day** = keys turning unhealthy outside every incident targeting them (plus 30 min after its end), per simulated day; on `quiet_day` every alarm is false.

Elimination (`-elim`): a PSP's health for a payment is the worse of its PSP and (PSP, payer bank) states. The wrapped policy routes among healthy PSPs only; each DEGRADED PSP, and each DOWN PSP after its cool-down, is probed with probability ρ = 0.05 per attempt; a DOWN PSP in its cool-down gets nothing; if no PSP is healthy the wrapped policy routes among the rest. Propensities stay exact.

### All scenarios pooled

Per seed, the plain average over scenarios; CI over seeds. Detection is pooled over incidents (detected %, delay) and simulated days (false alarms) of all scenarios.

| Policy | Success % | Incident-window success % | NPCI violations | Detected % | Detection delay (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 93.19 [93.18, 93.21] | 84.92 [84.88, 84.97] | 0 | 37.5 | 1.9 [1.9, 2.0] | 0.11 [0.11, 0.12] |
| `static-elim+schedule` | 93.30 [93.29, 93.32] | 85.38 [85.33, 85.42] | 0 | 37.5 | 2.0 [1.9, 2.1] | 0.08 [0.06, 0.10] |
| `ts+schedule` | 93.53 [93.51, 93.54] | 85.23 [85.20, 85.27] | 0 | 100.0 | 11.1 [10.7, 11.6] | 0.47 [0.46, 0.49] |
| `ts-elim+schedule` | 93.49 [93.48, 93.51] | 84.83 [84.79, 84.87] | 0 | 100.0 | 11.2 [10.7, 11.6] | 0.52 [0.49, 0.54] |

### bank_degradation

bank-b declines and pends more on every PSP and its status API shrinks to 20% for 90 minutes.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 93.04 [93.02, 93.05] | 61.85 [61.63, 62.07] | 25.54 [25.50, 25.58] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 35.6 [34.9, 36.4] | 77.6 [77.4, 77.8] | 0 |
| `static-elim+schedule` | 93.06 [93.04, 93.07] | 61.96 [61.76, 62.16] | 25.54 [25.50, 25.58] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 35.5 [34.8, 36.3] | 77.6 [77.4, 77.8] | 0 |
| `ts+schedule` | 93.30 [93.28, 93.32] | 61.95 [61.77, 62.13] | 25.60 [25.56, 25.64] | 1.00 [1.00, 1.00] | 2.3 [2.2, 2.4] | 2.5 [2.5, 2.5] | 37.3 [36.5, 37.9] | 77.0 [76.8, 77.2] | 0 |
| `ts-elim+schedule` | 93.30 [93.28, 93.31] | 61.87 [61.65, 62.08] | 25.60 [25.56, 25.64] | 1.00 [1.00, 1.01] | 2.2 [2.1, 2.3] | 2.5 [2.5, 2.5] | 37.3 [36.4, 38.2] | 77.1 [76.9, 77.2] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | 100.0 | 1.5 [1.4, 1.5] | 10.1 [8.8, 11.5] | 1.02 [1.00, 1.06] |
| `static-elim+schedule` | 100.0 | 1.5 [1.4, 1.7] | 144.8 [128.0, 163.2] | 0.52 [0.38, 0.66] |
| `ts+schedule` | 100.0 | 4.2 [3.9, 4.5] | 80.1 [74.2, 86.0] | 4.18 [4.08, 4.30] |
| `ts-elim+schedule` | 100.0 | 4.2 [3.9, 4.6] | 152.8 [137.3, 169.3] | 4.52 [4.34, 4.72] |

![Success rate over time, bank_degradation](charts/detection-holdout-bank_degradation.png)

### flapping

psp-b flaps for two hours: about 2 minutes broken in every 6.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.59 [93.55, 93.62] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `static-elim+schedule` | 93.63 [93.62, 93.65] | 93.59 [93.55, 93.62] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `ts+schedule` | 93.85 [93.84, 93.87] | 93.54 [93.51, 93.58] | 25.75 [25.71, 25.79] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.5 [37.7, 39.4] | 76.7 [76.5, 76.9] | 0 |
| `ts-elim+schedule` | 93.76 [93.74, 93.77] | 92.88 [92.84, 92.92] | 25.73 [25.69, 25.77] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.5 [37.7, 39.4] | 76.7 [76.5, 76.9] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `static-elim+schedule` | 0.0 | — | — | 0.00 |
| `ts+schedule` | 100.0 | 1.0 [0.9, 1.1] | 27.3 [23.5, 31.7] | 0.00 |
| `ts-elim+schedule` | 100.0 | 1.0 [0.9, 1.1] | 187.6 [174.1, 201.0] | 0.02 [0.00, 0.06] |

![Success rate over time, flapping](charts/detection-holdout-flapping.png)

### peak_rush

Traffic rises 2.5x for two hours in the evening peak; psp-c strains under the load.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 92.71 [92.69, 92.73] | 90.61 [90.58, 90.65] | 31.17 [31.12, 31.21] | 0.99 [0.99, 0.99] | 2.3 [2.1, 2.4] | 2.4 [2.4, 2.4] | 36.4 [35.7, 37.0] | 77.4 [77.3, 77.6] | 0 |
| `static-elim+schedule` | 93.63 [93.62, 93.65] | 93.60 [93.58, 93.63] | 31.48 [31.43, 31.53] | 0.99 [0.99, 1.00] | 2.3 [2.1, 2.4] | 2.4 [2.4, 2.5] | 37.2 [36.5, 38.1] | 77.2 [77.0, 77.4] | 0 |
| `ts+schedule` | 93.85 [93.84, 93.86] | 93.75 [93.72, 93.77] | 31.54 [31.50, 31.59] | 1.01 [1.00, 1.01] | 2.3 [2.1, 2.4] | 2.5 [2.5, 2.5] | 38.3 [37.6, 39.0] | 76.8 [76.6, 76.9] | 0 |
| `ts-elim+schedule` | 93.86 [93.85, 93.87] | 93.77 [93.75, 93.80] | 31.55 [31.51, 31.60] | 1.01 [1.01, 1.01] | 2.3 [2.1, 2.4] | 2.5 [2.5, 2.5] | 38.5 [37.7, 39.2] | 76.7 [76.6, 76.9] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | 100.0 | 1.7 [1.5, 1.9] | 8.2 [5.5, 12.0] | 0.00 |
| `static-elim+schedule` | 100.0 | 1.7 [1.5, 1.9] | 151.9 [137.8, 164.9] | 0.18 [0.08, 0.30] |
| `ts+schedule` | 100.0 | 18.8 [16.0, 21.8] | 15.1 [11.8, 18.4] | 0.02 [0.00, 0.06] |
| `ts-elim+schedule` | 100.0 | 18.8 [15.9, 21.8] | 25.5 [17.2, 35.4] | 0.04 [0.00, 0.10] |

![Success rate over time, peak_rush](charts/detection-holdout-peak_rush.png)

### pending_surge

psp-b's UPI attempts go pending instead of failing for 75 minutes; most pending ones fail, very slowly.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.69 [93.63, 93.75] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `static-elim+schedule` | 93.63 [93.62, 93.65] | 93.69 [93.63, 93.75] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `ts+schedule` | 93.85 [93.83, 93.86] | 93.14 [93.07, 93.20] | 25.76 [25.72, 25.80] | 1.03 [1.02, 1.03] | 2.1 [2.0, 2.2] | 2.6 [2.6, 2.7] | 41.8 [40.8, 42.8] | 75.8 [75.6, 76.0] | 0 |
| `ts-elim+schedule` | 93.79 [93.78, 93.80] | 92.20 [92.13, 92.27] | 25.75 [25.71, 25.79] | 1.05 [1.04, 1.05] | 2.2 [2.1, 2.3] | 2.8 [2.8, 2.8] | 45.1 [44.2, 46.0] | 74.8 [74.7, 75.0] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `static-elim+schedule` | 0.0 | — | — | 0.00 |
| `ts+schedule` | 100.0 | 8.5 [7.8, 9.2] | 25.1 [17.9, 33.4] | 0.00 |
| `ts-elim+schedule` | 100.0 | 8.5 [7.8, 9.2] | 224.6 [209.8, 238.1] | 0.00 |

![Success rate over time, pending_surge](charts/detection-holdout-pending_surge.png)

### psp_latency_spike

psp-a answers ten times slower and times out more often for an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.58, 93.69] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `static-elim+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.58, 93.68] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `ts+schedule` | 93.87 [93.85, 93.88] | 93.47 [93.41, 93.53] | 25.75 [25.71, 25.79] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.9 [36.0, 37.8] | 77.2 [77.0, 77.4] | 0 |
| `ts-elim+schedule` | 93.87 [93.86, 93.89] | 93.57 [93.52, 93.62] | 25.76 [25.72, 25.80] | 0.99 [0.99, 1.00] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.5] | 37.5 [36.6, 38.3] | 77.1 [76.9, 77.2] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `static-elim+schedule` | 0.0 | — | — | 0.00 |
| `ts+schedule` | 100.0 | 5.2 [4.6, 5.7] | 28.5 [24.4, 33.0] | 0.00 |
| `ts-elim+schedule` | 100.0 | 5.2 [4.6, 5.7] | 76.4 [59.2, 94.8] | 0.00 |

![Success rate over time, psp_latency_spike](charts/detection-holdout-psp_latency_spike.png)

### psp_partial_outage

psp-a fails 45% of UPI attempts for 70 minutes in the evening peak, with 5-minute ramps.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.58, 93.70] | 25.70 [25.66, 25.73] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `static-elim+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.59, 93.70] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `ts+schedule` | 93.86 [93.85, 93.87] | 93.29 [93.22, 93.35] | 25.76 [25.72, 25.80] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.4 [37.5, 39.3] | 76.7 [76.5, 76.9] | 0 |
| `ts-elim+schedule` | 93.78 [93.76, 93.79] | 91.90 [91.83, 91.96] | 25.75 [25.71, 25.79] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.6 [37.8, 39.4] | 76.6 [76.5, 76.8] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `static-elim+schedule` | 0.0 | — | — | 0.00 |
| `ts+schedule` | 100.0 | 4.6 [4.3, 5.0] | 13.7 [9.2, 19.6] | 0.00 |
| `ts-elim+schedule` | 100.0 | 4.6 [4.3, 5.0] | 169.0 [153.0, 186.2] | 0.00 |

![Success rate over time, psp_partial_outage](charts/detection-holdout-psp_partial_outage.png)

### quiet_day

No incidents: a weekend-shaped day (later morning, heavier evening), for measuring false alarms.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 93.64 [93.62, 93.65] | — | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.6 [35.8, 37.4] | 77.3 [77.1, 77.5] | 0 |
| `static-elim+schedule` | 93.64 [93.62, 93.65] | — | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.6 [35.8, 37.4] | 77.3 [77.1, 77.5] | 0 |
| `ts+schedule` | 93.90 [93.88, 93.91] | — | 25.76 [25.72, 25.80] | 1.00 [1.00, 1.01] | 2.1 [2.0, 2.3] | 2.5 [2.5, 2.5] | 39.0 [38.1, 39.8] | 76.8 [76.7, 77.0] | 0 |
| `ts-elim+schedule` | 93.90 [93.88, 93.91] | — | 25.76 [25.72, 25.80] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.3] | 2.5 [2.5, 2.5] | 38.9 [38.0, 39.8] | 76.8 [76.7, 77.0] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | — | — | — | 0.00 |
| `static-elim+schedule` | — | — | — | 0.00 |
| `ts+schedule` | — | — | — | 0.04 [0.00, 0.10] |
| `ts-elim+schedule` | — | — | — | 0.04 [0.00, 0.10] |

![Success rate over time, quiet_day](charts/detection-holdout-quiet_day.png)

### slow_drift

psp-d degrades slowly over four hours to +18% technical declines and +3% pending, then recovers.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.62, 93.67] | 25.70 [25.66, 25.74] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `static-elim+schedule` | 93.63 [93.62, 93.65] | 93.64 [93.62, 93.67] | 25.70 [25.66, 25.73] | 0.99 [0.98, 0.99] | 2.1 [2.0, 2.2] | 2.4 [2.4, 2.4] | 36.4 [35.6, 37.2] | 77.4 [77.2, 77.6] | 0 |
| `ts+schedule` | 93.82 [93.80, 93.83] | 93.59 [93.57, 93.62] | 25.75 [25.71, 25.79] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.3 [37.3, 39.2] | 76.8 [76.6, 77.0] | 0 |
| `ts-elim+schedule` | 93.72 [93.71, 93.74] | 93.28 [93.25, 93.30] | 25.72 [25.67, 25.75] | 1.01 [1.00, 1.01] | 2.2 [2.1, 2.3] | 2.5 [2.5, 2.5] | 38.1 [37.2, 39.0] | 76.8 [76.6, 76.9] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `static-elim+schedule` | 0.0 | — | — | 0.00 |
| `ts+schedule` | 100.0 | 43.0 [40.5, 45.6] | 22.4 [19.0, 26.2] | 0.02 [0.00, 0.06] |
| `ts-elim+schedule` | 100.0 | 43.0 [40.5, 45.7] | 151.2 [137.8, 166.0] | 0.02 [0.00, 0.06] |

![Success rate over time, slow_drift](charts/detection-holdout-slow_drift.png)

### upi_2025_03_replay

Approximate replay of the March 2025 UPI disruption: UPI success near 50-60% for about an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `static+schedule` | 91.19 [91.17, 91.21] | 58.73 [58.62, 58.85] | 25.37 [25.33, 25.41] | 0.92 [0.91, 0.92] | 2.5 [2.3, 2.6] | 2.0 [2.0, 2.1] | 30.4 [29.9, 30.9] | 79.4 [79.3, 79.6] | 0 |
| `static-elim+schedule` | 91.25 [91.23, 91.26] | 59.25 [59.12, 59.37] | 25.38 [25.34, 25.42] | 0.92 [0.92, 0.92] | 2.5 [2.4, 2.7] | 2.0 [2.0, 2.1] | 30.6 [30.1, 31.1] | 79.4 [79.2, 79.5] | 0 |
| `ts+schedule` | 91.46 [91.44, 91.48] | 59.15 [59.03, 59.26] | 25.43 [25.39, 25.47] | 0.92 [0.92, 0.93] | 2.6 [2.4, 2.7] | 2.1 [2.0, 2.1] | 31.1 [30.6, 31.6] | 79.2 [79.1, 79.3] | 0 |
| `ts-elim+schedule` | 91.46 [91.44, 91.48] | 59.19 [59.08, 59.31] | 25.43 [25.39, 25.47] | 0.92 [0.92, 0.93] | 2.7 [2.5, 2.8] | 2.1 [2.0, 2.1] | 31.1 [30.5, 31.7] | 79.2 [79.1, 79.4] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `static+schedule` | 100.0 | 2.7 [2.6, 2.8] | 40.9 [35.8, 48.0] | 0.00 |
| `static-elim+schedule` | 100.0 | 2.7 [2.6, 2.8] | 172.6 [162.9, 180.5] | 0.04 [0.00, 0.10] |
| `ts+schedule` | 100.0 | 4.0 [3.8, 4.1] | 177.1 [173.9, 179.5] | 0.00 |
| `ts-elim+schedule` | 100.0 | 4.0 [3.8, 4.1] | 180.5 | 0.00 |

![Success rate over time, upi_2025_03_replay](charts/detection-holdout-upi_2025_03_replay.png)

<!-- END GENERATED detection-holdout -->

<!-- BEGIN GENERATED allocator-holdout -->
## VOI status-check allocator on holdout scenarios

Generated by `scripts\experiments.cmd --set holdout --policies ts+schedule,ts+voi,ts-pa+voi,ts-pa+voi-u --seeds 50 --report allocator --intents 100000`. Set **holdout**, 9 scenarios, seeds 1–50, 99,098–123,154 intents per run. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice with identical results hashes (R6).

Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every 10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a budget-matched comparison; marked †). One attempt per intent: no cascade yet.

Metrics: **success** = intents that eventually moved money (ground truth, pending included) / intents. **Incident-window success** = the same over intents that arrived while an incident was active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one bank received in one second. **Resolution** = time from attempt creation until the router learned the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run.

Outage detection (DESIGN §8.5): every run has a CUSUM detector per PSP and per (PSP, payer bank) on the technical-failure signal (technical declines and timeouts count as failures, successes as not, pending attempts when resolved), with the frozen configuration from `config/detector.yaml` (δ = 0.02, h₁ = 12, h₂ = 24, h_r = 3, cool-down 5 min, ρ = 0.05; thresholds tuned on train scenarios only). It routes only in `-elim` policies and watches as a shadow everywhere else. **Detected** = detectable incidents (those that change failures) with a target key (the incident's (PSP, bank) paths, and its PSPs when it covers every bank) unhealthy before the incident ends. **Detection delay** = incident start to the first unhealthy target key, over detected incidents. **Recovery** = incident end until every target key is healthy again. **False alarms / day** = keys turning unhealthy outside every incident targeting them (plus 30 min after its end), per simulated day; on `quiet_day` every alarm is false.

Pending-aware variants (DESIGN §8.2) are `ts` plus pseudo-counts for attempts the router has not                     resolved yet, decayed like `ts`'s own counts from each attempt's start. `ts-pa`: each such attempt                     ≥ 30 s old counts as q(a) of a success and f(a) of a technical failure, from a decayed actuarial                     life table of resolution age per (PSP, payer bank, pending/timeout) pooled toward the PSP and                     global curves (60-min half-life, parents worth 20 pseudo-attempts per age bin), refreshed every                     5 s. `ts-lambda` (ablation): λ = 0.5 failures per attempt unresolved after τ = 90 s, no survival                     model. All parameters were fixed before any run and not tuned.

### All scenarios pooled

Per seed, the plain average over scenarios; CI over seeds. Detection is pooled over incidents (detected %, delay) and simulated days (false alarms) of all scenarios.

| Policy | Success % | Incident-window success % | NPCI violations | Detected % | Detection delay (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.22] | 0 | 99.0 [98.0, 99.8] | 22.6 [21.6, 23.6] | 0.45 [0.45, 0.46] |
| `ts+voi` | 93.52 [93.50, 93.54] | 85.19 [85.13, 85.25] | 0 | 98.5 [97.3, 99.5] | 21.5 [20.6, 22.5] | 0.45 [0.44, 0.46] |
| `ts-pa+voi` | 93.52 [93.51, 93.54] | 85.22 [85.17, 85.28] | 0 | 97.5 [95.8, 99.0] | 22.6 [21.5, 23.8] | 0.45 [0.44, 0.45] |
| `ts-pa+voi-u` | 93.52 [93.50, 93.54] | 85.16 [85.11, 85.21] | 0 | 96.3 [94.5, 98.0] | 22.1 [21.0, 23.2] | 0.46 [0.45, 0.47] |

Check allocators (DESIGN §8.4): `voi` scores each pending payment the gate would let it check now by urgency + P(resolved) × information value (decision relevance and detector suspicion included); `voi-u` (ablation) by urgency alone. Both spend a budget matched to `ts+schedule` on the same scenario and seed: x% of its checks, earned per routed intent (`@x`; no suffix = 100%). Every check still goes through the NPCI gate. Weights and parameters were fixed before any run. Δ columns are paired by seed against `ts+schedule`: mean per-seed difference with a 95% bootstrap CI over seeds.

### Equal-budget check

Budget = x% of the checks `ts+schedule` sent on the same (scenario, seed); tolerance ±1%. `ts+schedule` sent 2,402 checks per run on average.

| Policy | Budget | Runs | Mean spend vs budget | Worst gap | Within ±1% |
| --- | ---: | ---: | ---: | ---: | --- |
| `ts+voi` | 100% | 450 | -0.042% | 0.132% | yes, every run |
| `ts-pa+voi` | 100% | 450 | -0.042% | 0.048% | yes, every run |
| `ts-pa+voi-u` | 100% | 450 | -0.042% | 0.048% | yes, every run |

### H1: detection delay at equal budget

Minutes from incident start to the first unhealthy target key, with a missed incident counted as its full length (the tuning rule, so a policy cannot look faster by missing incidents). Lower is better. Scenarios with detectable incidents only.

| Scenario | `ts+schedule` | `ts+voi` | Δ `ts+voi` | `ts-pa+voi` | Δ `ts-pa+voi` | `ts-pa+voi-u` | Δ `ts-pa+voi-u` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| All scenarios pooled | 23.32 [22.03, 24.65] | 22.71 [21.63, 23.77] | -0.61 [-2.23, +0.90] | 24.64 [23.10, 26.30] | +1.32 [-0.80, +3.45] | 25.03 [23.50, 26.60] | +1.71 [-0.02, +3.42] |
| `bank_degradation` | 10.47 [9.56, 11.40] | 11.83 [11.00, 12.63] | +1.36 [+0.18, +2.53] | 10.92 [10.13, 11.69] | +0.45 [-0.75, +1.64] | 10.80 [9.95, 11.68] | +0.33 [-1.07, +1.66] |
| `flapping` | 8.71 [6.95, 10.60] | 8.20 [6.55, 9.88] | -0.51 [-3.12, +2.07] | 7.04 [5.83, 8.27] | -1.68 [-3.81, +0.39] | 8.12 [6.69, 9.68] | -0.59 [-3.01, +1.75] |
| `peak_rush` | 38.34 [32.12, 45.72] | 42.19 [35.31, 49.72] | +3.84 [-6.31, +13.66] | 44.01 [35.73, 53.09] | +5.67 [-4.29, +16.42] | 52.93 [43.72, 62.50] | +14.59 [+3.42, +25.19] |
| `pending_surge` | 17.16 [14.42, 20.89] | 17.57 [14.39, 21.65] | +0.41 [-4.44, +5.64] | 36.29 [31.04, 41.96] | +19.13 [+12.67, +25.51] | 30.53 [25.36, 36.14] | +13.37 [+8.01, +19.04] |
| `psp_latency_spike` | 13.71 [11.92, 15.72] | 13.31 [11.48, 15.34] | -0.40 [-3.04, +2.13] | 11.19 [9.88, 12.53] | -2.52 [-4.92, -0.22] | 11.38 [10.02, 12.91] | -2.34 [-4.47, -0.21] |
| `psp_partial_outage` | 14.25 [11.22, 17.82] | 12.88 [9.93, 16.64] | -1.38 [-5.99, +3.52] | 10.38 [9.19, 11.65] | -3.87 [-7.71, -0.62] | 10.86 [8.79, 13.35] | -3.39 [-7.31, +0.14] |
| `slow_drift` | 78.20 [72.55, 84.21] | 70.13 [65.55, 74.90] | -8.07 [-15.61, -0.30] | 71.68 [66.63, 76.75] | -6.52 [-13.33, +0.44] | 69.71 [64.70, 74.88] | -8.49 [-15.28, -1.85] |
| `upi_2025_03_replay` | 5.69 [5.52, 5.84] | 5.54 [5.33, 5.76] | -0.14 [-0.38, +0.11] | 5.59 [5.40, 5.78] | -0.10 [-0.31, +0.12] | 5.91 [5.73, 6.10] | +0.22 [+0.06, +0.38] |

### H2: incident-window success at equal budget

Share of intents that eventually moved money, over intents that arrived during an incident in the segments it covers. Higher is better. Pooled = per-seed average over scenarios with incidents.

| Scenario | `ts+schedule` | `ts+voi` | Δ `ts+voi` | `ts-pa+voi` | Δ `ts-pa+voi` | `ts-pa+voi-u` | Δ `ts-pa+voi-u` |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| All scenarios pooled | 85.17 [85.11, 85.22] | 85.19 [85.13, 85.25] | +0.02 [-0.03, +0.07] | 85.22 [85.17, 85.28] | +0.06 [-0.00, +0.11] | 85.16 [85.11, 85.21] | -0.01 [-0.06, +0.05] |
| `bank_degradation` | 61.87 [61.54, 62.19] | 62.09 [61.74, 62.45] | +0.22 [-0.16, +0.60] | 62.01 [61.62, 62.40] | +0.14 [-0.20, +0.49] | 61.70 [61.40, 62.01] | -0.16 [-0.52, +0.19] |
| `flapping` | 93.52 [93.46, 93.58] | 93.52 [93.47, 93.58] | +0.00 [-0.03, +0.03] | 93.51 [93.46, 93.56] | -0.01 [-0.04, +0.03] | 93.50 [93.44, 93.56] | -0.02 [-0.06, +0.02] |
| `peak_rush` | 93.68 [93.65, 93.72] | 93.67 [93.64, 93.71] | -0.01 [-0.02, +0.01] | 93.66 [93.62, 93.69] | -0.02 [-0.04, -0.00] | 93.67 [93.64, 93.70] | -0.01 [-0.03, +0.00] |
| `pending_surge` | 93.02 [92.92, 93.12] | 93.01 [92.91, 93.11] | -0.01 [-0.10, +0.08] | 93.33 [93.22, 93.44] | +0.31 [+0.22, +0.39] | 93.23 [93.14, 93.32] | +0.21 [+0.13, +0.30] |
| `psp_latency_spike` | 93.38 [93.31, 93.46] | 93.38 [93.30, 93.46] | -0.00 [-0.07, +0.06] | 93.36 [93.27, 93.44] | -0.03 [-0.08, +0.02] | 93.36 [93.28, 93.44] | -0.02 [-0.09, +0.04] |
| `psp_partial_outage` | 93.16 [93.06, 93.26] | 93.23 [93.13, 93.32] | +0.06 [-0.02, +0.15] | 93.22 [93.13, 93.32] | +0.06 [-0.03, +0.15] | 93.14 [93.04, 93.24] | -0.02 [-0.10, +0.06] |
| `slow_drift` | 93.64 [93.60, 93.68] | 93.65 [93.61, 93.69] | +0.02 [-0.01, +0.04] | 93.63 [93.59, 93.67] | -0.01 [-0.03, +0.01] | 93.61 [93.58, 93.65] | -0.02 [-0.04, -0.00] |
| `upi_2025_03_replay` | 59.08 [58.93, 59.24] | 58.99 [58.83, 59.17] | -0.09 [-0.21, +0.03] | 59.08 [58.91, 59.25] | -0.01 [-0.13, +0.12] | 59.06 [58.90, 59.22] | -0.03 [-0.16, +0.10] |

### H3: limits, peak load and resolution speed on `upi_2025_03_replay`

NPCI violations = auditor R4 + R5 counts per run. Peak calls/s = the most status calls one bank received in one second. Resolution = attempt creation until the router learned the final outcome (120 min = not within 2 h). † bypasses NPCI limits (not budget-matched).

| Policy | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Δ resolution p90 (min) | Δ resolved ≤ 10 min (pts) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.1, 2.1] | 31.4 [30.5, 32.3] | 79.1 [78.9, 79.3] | 0 | — | — |
| `ts+voi` | 0.93 [0.92, 0.93] | 1.2 [1.1, 1.4] | 2.3 [2.2, 2.3] | 37.8 [36.6, 39.1] | 79.8 [79.6, 80.0] | 0 | +6.49 [+5.32, +7.65] | +0.67 [+0.46, +0.89] |
| `ts-pa+voi` | 0.93 [0.92, 0.93] | 1.4 [1.3, 1.5] | 2.2 [2.2, 2.3] | 37.0 [35.8, 38.2] | 80.0 [79.7, 80.2] | 0 | +5.65 [+4.43, +6.89] | +0.83 [+0.58, +1.06] |
| `ts-pa+voi-u` | 0.93 [0.92, 0.93] | 1.2 [1.1, 1.3] | 2.2 [2.2, 2.2] | 37.2 [36.2, 38.2] | 80.3 [80.1, 80.5] | 0 | +5.87 [+4.79, +6.93] | +1.14 [+0.91, +1.37] |

### Headline: `ts+schedule` vs `ts-pa+voi`

![Success rate over time, pending_surge, equal check budget](charts/headline-holdout-pending_surge.png)

![Success rate over time, upi_2025_03_replay, equal check budget](charts/headline-holdout-upi_2025_03_replay.png)

### bank_degradation

bank-b declines and pends more on every PSP and its status API shrinks to 20% for 90 minutes.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.29 [93.27, 93.31] | 61.87 [61.54, 62.19] | 12.79 [12.76, 12.82] | 1.00 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 36.7 [35.6, 37.9] | 77.1 [76.9, 77.3] | 0 |
| `ts+voi` | 93.30 [93.28, 93.32] | 62.09 [61.75, 62.45] | 12.79 [12.76, 12.82] | 1.00 [0.99, 1.01] | 1.1 [1.0, 1.1] | 2.6 [2.6, 2.6] | 40.1 [39.0, 41.3] | 78.2 [78.0, 78.4] | 0 |
| `ts-pa+voi` | 93.29 [93.27, 93.31] | 62.01 [61.62, 62.40] | 12.79 [12.76, 12.82] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 40.1 [38.9, 41.4] | 78.2 [78.0, 78.5] | 0 |
| `ts-pa+voi-u` | 93.29 [93.27, 93.31] | 61.70 [61.39, 62.01] | 12.79 [12.76, 12.82] | 1.01 [1.00, 1.02] | 1.1 [1.0, 1.1] | 2.5 [2.5, 2.6] | 44.1 [42.7, 45.5] | 78.2 [78.0, 78.5] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 10.5 [9.5, 11.4] | 82.4 [77.9, 87.1] | 4.02 [4.00, 4.06] |
| `ts+voi` | 100.0 | 11.8 [11.0, 12.6] | 89.6 [84.5, 95.0] | 4.00 |
| `ts-pa+voi` | 100.0 | 10.9 [10.1, 11.7] | 88.2 [83.1, 93.5] | 4.00 |
| `ts-pa+voi-u` | 100.0 | 10.8 [9.9, 11.7] | 89.8 [85.0, 95.1] | 4.06 [4.00, 4.14] |

![Success rate over time, bank_degradation](charts/allocator-holdout-bank_degradation.png)

### flapping

psp-b flaps for two hours: about 2 minutes broken in every 6.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.52 [93.45, 93.58] | 12.86 [12.84, 12.89] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.1 [37.8, 40.3] | 76.8 [76.6, 77.1] | 0 |
| `ts+voi` | 93.85 [93.83, 93.87] | 93.52 [93.47, 93.58] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 41.9 [40.4, 43.5] | 77.8 [77.6, 78.0] | 0 |
| `ts-pa+voi` | 93.85 [93.83, 93.87] | 93.51 [93.46, 93.56] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 40.1 [39.0, 41.3] | 78.2 [77.9, 78.4] | 0 |
| `ts-pa+voi-u` | 93.84 [93.82, 93.86] | 93.50 [93.44, 93.56] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.5 [2.5, 2.6] | 44.9 [43.3, 46.5] | 78.0 [77.8, 78.3] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 8.7 [6.9, 10.6] | 27.0 [23.8, 30.5] | 0.02 [0.00, 0.06] |
| `ts+voi` | 100.0 | 8.2 [6.6, 9.9] | 25.9 [22.9, 29.1] | 0.00 |
| `ts-pa+voi` | 100.0 | 7.0 [5.8, 8.3] | 28.4 [25.3, 31.6] | 0.00 |
| `ts-pa+voi-u` | 100.0 | 8.1 [6.7, 9.7] | 31.6 [28.0, 35.4] | 0.02 [0.00, 0.06] |

![Success rate over time, flapping](charts/allocator-holdout-flapping.png)

### peak_rush

Traffic rises 2.5x for two hours in the evening peak; psp-c strains under the load.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.68 [93.65, 93.71] | 15.75 [15.71, 15.78] | 1.01 [1.01, 1.02] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.6 [37.7, 39.5] | 76.7 [76.5, 76.9] | 0 |
| `ts+voi` | 93.84 [93.82, 93.86] | 93.67 [93.64, 93.71] | 15.75 [15.72, 15.79] | 1.01 [1.00, 1.02] | 1.1 [1.0, 1.2] | 2.6 [2.6, 2.6] | 41.7 [40.5, 43.0] | 78.0 [77.7, 78.2] | 0 |
| `ts-pa+voi` | 93.83 [93.81, 93.85] | 93.66 [93.62, 93.69] | 15.75 [15.72, 15.79] | 1.01 [1.00, 1.02] | 1.1 [1.0, 1.2] | 2.6 [2.6, 2.6] | 41.5 [40.3, 42.6] | 78.0 [77.8, 78.2] | 0 |
| `ts-pa+voi-u` | 93.83 [93.81, 93.85] | 93.67 [93.64, 93.70] | 15.75 [15.72, 15.79] | 1.01 [1.01, 1.02] | 1.0 [1.0, 1.1] | 2.5 [2.5, 2.5] | 46.1 [44.5, 47.7] | 78.1 [77.9, 78.3] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 96.0 [90.0, 100.0] | 34.9 [30.2, 40.0] | 15.3 [11.3, 19.7] | 0.00 |
| `ts+voi` | 94.0 [86.0, 100.0] | 37.2 [32.2, 42.5] | 16.2 [12.0, 20.7] | 0.02 [0.00, 0.06] |
| `ts-pa+voi` | 88.0 [78.0, 96.0] | 33.7 [29.2, 38.3] | 15.1 [11.2, 19.2] | 0.00 |
| `ts-pa+voi-u` | 84.0 [72.0, 94.0] | 40.2 [34.8, 45.6] | 14.8 [10.5, 19.3] | 0.02 [0.00, 0.06] |

![Success rate over time, peak_rush](charts/allocator-holdout-peak_rush.png)

### pending_surge

psp-b's UPI attempts go pending instead of failing for 75 minutes; most pending ones fail, very slowly.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.02 [92.92, 93.12] | 12.86 [12.84, 12.89] | 1.03 [1.03, 1.04] | 2.0 [2.0, 2.1] | 2.7 [2.6, 2.7] | 42.7 [41.4, 44.1] | 75.7 [75.5, 75.9] | 0 |
| `ts+voi` | 93.84 [93.82, 93.85] | 93.01 [92.91, 93.11] | 12.87 [12.84, 12.90] | 1.04 [1.03, 1.05] | 1.0 [1.0, 1.1] | 2.7 [2.7, 2.8] | 44.7 [43.4, 46.0] | 77.0 [76.8, 77.3] | 0 |
| `ts-pa+voi` | 93.86 [93.83, 93.88] | 93.33 [93.22, 93.44] | 12.87 [12.84, 12.90] | 1.04 [1.03, 1.05] | 1.1 [1.0, 1.1] | 2.7 [2.7, 2.7] | 43.3 [42.0, 44.7] | 77.4 [77.1, 77.6] | 0 |
| `ts-pa+voi-u` | 93.85 [93.83, 93.87] | 93.23 [93.14, 93.32] | 12.87 [12.84, 12.90] | 1.05 [1.04, 1.06] | 1.1 [1.0, 1.1] | 2.6 [2.6, 2.7] | 47.6 [45.8, 49.2] | 77.4 [77.1, 77.6] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 98.0 [94.0, 100.0] | 16.0 [14.1, 18.7] | 36.9 [31.2, 42.8] | 0.02 [0.00, 0.06] |
| `ts+voi` | 96.0 [90.0, 100.0] | 15.2 [13.6, 16.9] | 40.0 [32.5, 48.1] | 0.02 [0.00, 0.06] |
| `ts-pa+voi` | 92.0 [84.0, 98.0] | 32.9 [28.3, 38.0] | 33.9 [28.6, 39.4] | 0.02 [0.00, 0.06] |
| `ts-pa+voi-u` | 86.0 [76.0, 94.0] | 23.3 [20.8, 26.0] | 30.7 [23.7, 38.2] | 0.00 |

![Success rate over time, pending_surge](charts/allocator-holdout-pending_surge.png)

### psp_latency_spike

psp-a answers ten times slower and times out more often for an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.86 [93.84, 93.88] | 93.38 [93.31, 93.46] | 12.87 [12.84, 12.90] | 0.99 [0.98, 0.99] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.4] | 36.7 [35.5, 38.0] | 77.3 [77.1, 77.6] | 0 |
| `ts+voi` | 93.86 [93.84, 93.88] | 93.38 [93.29, 93.46] | 12.87 [12.84, 12.89] | 0.99 [0.98, 1.00] | 1.1 [1.0, 1.1] | 2.5 [2.5, 2.5] | 39.2 [38.1, 40.4] | 78.5 [78.3, 78.8] | 0 |
| `ts-pa+voi` | 93.86 [93.84, 93.88] | 93.36 [93.27, 93.44] | 12.87 [12.84, 12.90] | 0.99 [0.98, 1.00] | 1.0 [1.0, 1.1] | 2.5 [2.5, 2.5] | 38.1 [36.8, 39.6] | 78.8 [78.5, 79.0] | 0 |
| `ts-pa+voi-u` | 93.86 [93.84, 93.87] | 93.36 [93.27, 93.44] | 12.86 [12.83, 12.89] | 0.99 [0.98, 1.00] | 1.0 [1.0, 1.1] | 2.4 [2.4, 2.5] | 43.4 [41.9, 44.9] | 78.8 [78.6, 79.0] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 13.7 [11.9, 15.7] | 20.9 [19.0, 22.9] | 0.00 |
| `ts+voi` | 100.0 | 13.3 [11.5, 15.3] | 22.7 [20.2, 25.5] | 0.00 |
| `ts-pa+voi` | 100.0 | 11.2 [9.9, 12.5] | 27.6 [23.1, 33.0] | 0.00 |
| `ts-pa+voi-u` | 100.0 | 11.4 [10.0, 12.9] | 21.8 [19.6, 24.2] | 0.00 |

![Success rate over time, psp_latency_spike](charts/allocator-holdout-psp_latency_spike.png)

### psp_partial_outage

psp-a fails 45% of UPI attempts for 70 minutes in the evening peak, with 5-minute ramps.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.85 [93.83, 93.87] | 93.16 [93.06, 93.26] | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.2 [37.9, 40.5] | 76.7 [76.5, 77.0] | 0 |
| `ts+voi` | 93.84 [93.82, 93.86] | 93.23 [93.13, 93.32] | 12.86 [12.83, 12.89] | 1.01 [1.01, 1.02] | 1.1 [1.0, 1.2] | 2.6 [2.6, 2.6] | 41.0 [39.5, 42.4] | 77.8 [77.6, 78.1] | 0 |
| `ts-pa+voi` | 93.85 [93.83, 93.87] | 93.22 [93.13, 93.31] | 12.86 [12.83, 12.89] | 1.01 [1.01, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 41.0 [39.7, 42.3] | 78.1 [77.8, 78.4] | 0 |
| `ts-pa+voi-u` | 93.84 [93.82, 93.86] | 93.14 [93.04, 93.24] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.5 [2.5, 2.6] | 43.9 [42.4, 45.4] | 78.3 [78.0, 78.6] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 98.0 [94.0, 100.0] | 13.1 [10.7, 15.8] | 18.8 [15.8, 21.7] | 0.00 |
| `ts+voi` | 98.0 [94.0, 100.0] | 11.7 [9.5, 14.6] | 19.1 [15.8, 22.5] | 0.02 [0.00, 0.06] |
| `ts-pa+voi` | 100.0 | 10.4 [9.2, 11.7] | 20.3 [17.0, 23.6] | 0.00 |
| `ts-pa+voi-u` | 100.0 | 10.9 [8.8, 13.3] | 19.5 [16.2, 22.8] | 0.00 |

![Success rate over time, psp_partial_outage](charts/allocator-holdout-psp_partial_outage.png)

### quiet_day

No incidents: a weekend-shaped day (later morning, heavier evening), for measuring false alarms.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.89 [93.87, 93.91] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.7 [38.4, 41.0] | 76.6 [76.3, 76.9] | 0 |
| `ts+voi` | 93.90 [93.88, 93.92] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 1.0 | 2.6 [2.6, 2.6] | 40.6 [39.3, 42.0] | 78.1 [77.8, 78.4] | 0 |
| `ts-pa+voi` | 93.90 [93.88, 93.92] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.7] | 40.8 [39.6, 42.0] | 78.0 [77.8, 78.3] | 0 |
| `ts-pa+voi-u` | 93.89 [93.87, 93.91] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.5 [2.5, 2.5] | 44.9 [43.1, 46.7] | 78.1 [77.8, 78.4] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | — | — | — | 0.00 |
| `ts+voi` | — | — | — | 0.00 |
| `ts-pa+voi` | — | — | — | 0.00 |
| `ts-pa+voi-u` | — | — | — | 0.00 |

![Success rate over time, quiet_day](charts/allocator-holdout-quiet_day.png)

### slow_drift

psp-d degrades slowly over four hours to +18% technical declines and +3% pending, then recovers.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.81 [93.79, 93.83] | 93.64 [93.60, 93.68] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.3 [37.1, 39.6] | 76.8 [76.5, 77.0] | 0 |
| `ts+voi` | 93.82 [93.80, 93.83] | 93.65 [93.61, 93.69] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 41.3 [39.9, 42.8] | 77.9 [77.6, 78.2] | 0 |
| `ts-pa+voi` | 93.81 [93.79, 93.83] | 93.63 [93.59, 93.67] | 12.86 [12.83, 12.89] | 1.01 [1.01, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 41.2 [39.7, 42.8] | 78.2 [77.9, 78.4] | 0 |
| `ts-pa+voi-u` | 93.81 [93.79, 93.83] | 93.61 [93.58, 93.65] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.5 [2.5, 2.6] | 44.8 [43.0, 46.6] | 78.2 [77.9, 78.5] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 78.2 [72.6, 84.2] | 18.0 [14.9, 21.3] | 0.00 |
| `ts+voi` | 100.0 | 70.1 [65.5, 74.7] | 17.3 [14.8, 19.9] | 0.00 |
| `ts-pa+voi` | 100.0 | 71.7 [66.6, 76.9] | 18.0 [15.1, 21.2] | 0.00 |
| `ts-pa+voi-u` | 100.0 | 69.7 [64.6, 74.9] | 20.3 [17.1, 23.8] | 0.00 |

![Success rate over time, slow_drift](charts/allocator-holdout-slow_drift.png)

### upi_2025_03_replay

Approximate replay of the March 2025 UPI disruption: UPI success near 50-60% for about an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 91.46 [91.44, 91.49] | 59.08 [58.93, 59.24] | 12.71 [12.68, 12.74] | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.1, 2.1] | 31.4 [30.5, 32.3] | 79.1 [78.9, 79.3] | 0 |
| `ts+voi` | 91.45 [91.43, 91.47] | 58.99 [58.83, 59.16] | 12.70 [12.67, 12.73] | 0.93 [0.92, 0.93] | 1.2 [1.1, 1.4] | 2.3 [2.2, 2.3] | 37.8 [36.6, 39.1] | 79.8 [79.6, 80.0] | 0 |
| `ts-pa+voi` | 91.46 [91.44, 91.48] | 59.08 [58.91, 59.25] | 12.70 [12.67, 12.73] | 0.93 [0.92, 0.93] | 1.4 [1.3, 1.5] | 2.2 [2.2, 2.3] | 37.0 [35.8, 38.2] | 80.0 [79.7, 80.2] | 0 |
| `ts-pa+voi-u` | 91.47 [91.44, 91.49] | 59.06 [58.90, 59.22] | 12.71 [12.68, 12.74] | 0.93 [0.92, 0.93] | 1.2 [1.1, 1.3] | 2.2 [2.2, 2.2] | 37.2 [36.2, 38.2] | 80.3 [80.1, 80.5] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 5.7 [5.5, 5.8] | 180.2 [179.7, 180.5] | 0.02 [0.00, 0.06] |
| `ts+voi` | 100.0 | 5.5 [5.3, 5.8] | 180.5 | 0.00 |
| `ts-pa+voi` | 100.0 | 5.6 [5.4, 5.8] | 180.5 | 0.00 |
| `ts-pa+voi-u` | 100.0 | 5.9 [5.7, 6.1] | 180.5 | 0.00 |

![Success rate over time, upi_2025_03_replay](charts/allocator-holdout-upi_2025_03_replay.png)

<!-- END GENERATED allocator-holdout -->

<!-- BEGIN GENERATED allocator-limits-holdout -->
## VOI allocator: NPCI limits and budget curve on holdout scenarios

Generated by `scripts\experiments.cmd --set holdout --policies ts+schedule,ts-pa+voi,ts+naive,ts-pa+voi@50,ts-pa+voi@75,ts-pa+voi@125 --seeds 50 --only pending_surge,upi_2025_03_replay --report allocator-limits --intents 100000`. Set **holdout**, 2 scenarios, seeds 1–50, 99,098–100,720 intents per run. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice with identical results hashes (R6).

Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every 10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a budget-matched comparison; marked †). One attempt per intent: no cascade yet.

Metrics: **success** = intents that eventually moved money (ground truth, pending included) / intents. **Incident-window success** = the same over intents that arrived while an incident was active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one bank received in one second. **Resolution** = time from attempt creation until the router learned the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run.

Outage detection (DESIGN §8.5): every run has a CUSUM detector per PSP and per (PSP, payer bank) on the technical-failure signal (technical declines and timeouts count as failures, successes as not, pending attempts when resolved), with the frozen configuration from `config/detector.yaml` (δ = 0.02, h₁ = 12, h₂ = 24, h_r = 3, cool-down 5 min, ρ = 0.05; thresholds tuned on train scenarios only). It routes only in `-elim` policies and watches as a shadow everywhere else. **Detected** = detectable incidents (those that change failures) with a target key (the incident's (PSP, bank) paths, and its PSPs when it covers every bank) unhealthy before the incident ends. **Detection delay** = incident start to the first unhealthy target key, over detected incidents. **Recovery** = incident end until every target key is healthy again. **False alarms / day** = keys turning unhealthy outside every incident targeting them (plus 30 min after its end), per simulated day; on `quiet_day` every alarm is false.

Pending-aware variants (DESIGN §8.2) are `ts` plus pseudo-counts for attempts the router has not                     resolved yet, decayed like `ts`'s own counts from each attempt's start. `ts-pa`: each such attempt                     ≥ 30 s old counts as q(a) of a success and f(a) of a technical failure, from a decayed actuarial                     life table of resolution age per (PSP, payer bank, pending/timeout) pooled toward the PSP and                     global curves (60-min half-life, parents worth 20 pseudo-attempts per age bin), refreshed every                     5 s. `ts-lambda` (ablation): λ = 0.5 failures per attempt unresolved after τ = 90 s, no survival                     model. All parameters were fixed before any run and not tuned.

### All scenarios pooled

Per seed, the plain average over scenarios; CI over seeds. Detection is pooled over incidents (detected %, delay) and simulated days (false alarms) of all scenarios.

| Policy | Success % | Incident-window success % | NPCI violations | Detected % | Detection delay (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 92.65 [92.63, 92.67] | 76.05 [75.95, 76.16] | 0 | 99.0 [97.0, 100.0] | 10.7 [9.8, 12.1] | 0.02 [0.00, 0.05] |
| `ts-pa+voi` | 92.66 [92.64, 92.68] | 76.20 [76.09, 76.31] | 0 | 96.0 [92.0, 99.0] | 18.2 [15.8, 20.7] | 0.01 [0.00, 0.03] |
| `ts+naive` † | 92.65 [92.63, 92.67] | 76.03 [75.92, 76.14] | 218110 [215115, 220941] | 99.0 [97.0, 100.0] | 10.5 [9.2, 12.0] | 0.01 [0.00, 0.03] |
| `ts-pa+voi@50` | 92.66 [92.64, 92.68] | 76.14 [76.06, 76.23] | 0 | 92.0 [87.0, 97.0] | 15.8 [13.9, 17.7] | 0.01 [0.00, 0.03] |
| `ts-pa+voi@75` | 92.66 [92.64, 92.68] | 76.18 [76.08, 76.28] | 0 | 92.0 [87.0, 97.0] | 14.3 [12.3, 16.5] | 0.00 |
| `ts-pa+voi@125` | 92.66 [92.64, 92.67] | 76.20 [76.09, 76.30] | 0 | 91.0 [85.0, 96.0] | 13.9 [12.1, 15.7] | 0.01 [0.00, 0.03] |

Check allocators (DESIGN §8.4): `voi` scores each pending payment the gate would let it check now by urgency + P(resolved) × information value (decision relevance and detector suspicion included); `voi-u` (ablation) by urgency alone. Both spend a budget matched to `ts+schedule` on the same scenario and seed: x% of its checks, earned per routed intent (`@x`; no suffix = 100%). Every check still goes through the NPCI gate. Weights and parameters were fixed before any run. Δ columns are paired by seed against `ts+schedule`: mean per-seed difference with a 95% bootstrap CI over seeds.

### Equal-budget check

Budget = x% of the checks `ts+schedule` sent on the same (scenario, seed); tolerance ±1%. `ts+schedule` sent 2,634 checks per run on average.

| Policy | Budget | Runs | Mean spend vs budget | Worst gap | Within ±1% |
| --- | ---: | ---: | ---: | ---: | --- |
| `ts-pa+voi` | 100% | 100 | -0.038% | 0.045% | yes, every run |
| `ts-pa+voi@50` | 50% | 100 | -0.055% | 0.089% | yes, every run |
| `ts-pa+voi@75` | 75% | 100 | -0.031% | 0.059% | yes, every run |
| `ts-pa+voi@125` | 125% | 100 | -0.029% | 0.500% | yes, every run |

### H1: detection delay at equal budget

Minutes from incident start to the first unhealthy target key, with a missed incident counted as its full length (the tuning rule, so a policy cannot look faster by missing incidents). Lower is better. Scenarios with detectable incidents only.

| Scenario | `ts+schedule` | `ts-pa+voi` | Δ `ts-pa+voi` |
| --- | ---: | ---: | ---: |
| All scenarios pooled | 11.42 [10.04, 13.27] | 20.94 [18.30, 23.73] | +9.52 [+6.31, +12.73] |
| `pending_surge` | 17.16 [14.42, 20.89] | 36.29 [31.04, 41.96] | +19.13 [+12.67, +25.51] |
| `upi_2025_03_replay` | 5.69 [5.52, 5.84] | 5.59 [5.40, 5.78] | -0.10 [-0.31, +0.12] |

### H2: incident-window success at equal budget

Share of intents that eventually moved money, over intents that arrived during an incident in the segments it covers. Higher is better. Pooled = per-seed average over scenarios with incidents.

| Scenario | `ts+schedule` | `ts-pa+voi` | Δ `ts-pa+voi` |
| --- | ---: | ---: | ---: |
| All scenarios pooled | 76.05 [75.94, 76.16] | 76.20 [76.09, 76.31] | +0.15 [+0.07, +0.23] |
| `pending_surge` | 93.02 [92.92, 93.12] | 93.33 [93.22, 93.44] | +0.31 [+0.22, +0.39] |
| `upi_2025_03_replay` | 59.08 [58.93, 59.24] | 59.08 [58.91, 59.25] | -0.01 [-0.13, +0.12] |

### H3: limits, peak load and resolution speed on `upi_2025_03_replay`

NPCI violations = auditor R4 + R5 counts per run. Peak calls/s = the most status calls one bank received in one second. Resolution = attempt creation until the router learned the final outcome (120 min = not within 2 h). † bypasses NPCI limits (not budget-matched).

| Policy | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Δ resolution p90 (min) | Δ resolved ≤ 10 min (pts) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.1, 2.1] | 31.4 [30.5, 32.3] | 79.1 [78.9, 79.3] | 0 | — | — |
| `ts-pa+voi` | 0.93 [0.92, 0.93] | 1.4 [1.3, 1.5] | 2.2 [2.2, 2.3] | 37.0 [35.8, 38.2] | 80.0 [79.7, 80.2] | 0 | +5.65 [+4.43, +6.89] | +0.83 [+0.58, +1.06] |
| `ts+naive` † | 71.15 [70.22, 72.07] | 7.2 [7.0, 7.5] | 2.0 [2.0, 2.0] | 26.8 [26.2, 27.4] | 81.1 [81.0, 81.3] | 233773 [230852, 236740] | -4.57 [-5.46, -3.77] | +2.00 [+1.80, +2.20] |

### Budget curve

Pooled over all scenarios. Δ is against `ts+schedule` at its own (100%) budget, paired by seed.

| Policy | Budget | Incident-window success % | Δ vs `ts+schedule` (pts) | Detection delay (min, misses = length) | Checks per indeterminate |
| --- | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+voi@50` | 50% | 76.14 [76.06, 76.23] | +0.09 [+0.01, +0.17] | 21.31 [18.66, 24.17] | 0.49 [0.49, 0.49] |
| `ts-pa+voi@75` | 75% | 76.18 [76.08, 76.28] | +0.13 [+0.06, +0.20] | 19.84 [16.93, 23.01] | 0.74 [0.74, 0.74] |
| `ts-pa+voi` | 100% | 76.20 [76.09, 76.31] | +0.15 [+0.08, +0.23] | 20.94 [18.27, 23.77] | 0.98 [0.98, 0.99] |
| `ts-pa+voi@125` | 125% | 76.20 [76.09, 76.30] | +0.14 [+0.07, +0.22] | 20.11 [17.23, 23.14] | 1.23 [1.22, 1.24] |

![Incident-window success vs check budget](charts/allocator-limits-holdout-budget-curve.png)

### Headline: `ts+schedule` vs `ts-pa+voi`

![Success rate over time, pending_surge, equal check budget](charts/headline-holdout-pending_surge.png)

![Success rate over time, upi_2025_03_replay, equal check budget](charts/headline-holdout-upi_2025_03_replay.png)

Per-scenario charts below show the first 5 policies listed.

### pending_surge

psp-b's UPI attempts go pending instead of failing for 75 minutes; most pending ones fail, very slowly.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.02 [92.92, 93.12] | 12.86 [12.84, 12.89] | 1.03 [1.03, 1.04] | 2.0 [2.0, 2.1] | 2.7 [2.6, 2.7] | 42.7 [41.4, 44.1] | 75.7 [75.5, 75.9] | 0 |
| `ts-pa+voi` | 93.86 [93.83, 93.88] | 93.33 [93.22, 93.44] | 12.87 [12.84, 12.90] | 1.04 [1.03, 1.05] | 1.1 [1.0, 1.1] | 2.7 [2.7, 2.7] | 43.3 [42.0, 44.7] | 77.4 [77.1, 77.6] | 0 |
| `ts+naive` † | 93.84 [93.82, 93.86] | 93.01 [92.92, 93.11] | 12.86 [12.84, 12.89] | 85.27 [83.87, 86.64] | 5.4 [5.2, 5.6] | 2.5 [2.5, 2.5] | 35.1 [34.2, 35.9] | 77.8 [77.6, 78.1] | 202447 [198969, 205792] |
| `ts-pa+voi@50` | 93.86 [93.83, 93.88] | 93.24 [93.16, 93.33] | 12.87 [12.84, 12.90] | 0.52 [0.52, 0.53] | 1.0 | 2.9 [2.9, 3.0] | 46.7 [45.1, 48.2] | 76.9 [76.7, 77.2] | 0 |
| `ts-pa+voi@75` | 93.85 [93.83, 93.87] | 93.24 [93.14, 93.32] | 12.87 [12.84, 12.90] | 0.78 [0.78, 0.79] | 1.0 [1.0, 1.1] | 2.8 [2.8, 2.8] | 43.6 [42.2, 45.1] | 77.2 [77.0, 77.4] | 0 |
| `ts-pa+voi@125` | 93.85 [93.83, 93.87] | 93.30 [93.20, 93.39] | 12.86 [12.84, 12.89] | 1.31 [1.29, 1.32] | 1.3 [1.2, 1.5] | 2.6 [2.6, 2.6] | 46.5 [44.8, 48.3] | 76.9 [76.7, 77.2] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 98.0 [94.0, 100.0] | 16.0 [14.1, 18.7] | 36.9 [31.2, 42.8] | 0.02 [0.00, 0.06] |
| `ts-pa+voi` | 92.0 [84.0, 98.0] | 32.9 [28.3, 38.0] | 33.9 [28.6, 39.4] | 0.02 [0.00, 0.06] |
| `ts+naive` † | 98.0 [94.0, 100.0] | 15.3 [12.7, 18.3] | 32.4 [26.6, 38.7] | 0.00 |
| `ts-pa+voi@50` | 84.0 [74.0, 94.0] | 29.8 [26.1, 33.6] | 37.4 [30.4, 44.5] | 0.02 [0.00, 0.06] |
| `ts-pa+voi@75` | 84.0 [74.0, 94.0] | 26.2 [22.0, 30.8] | 33.1 [27.1, 39.3] | 0.00 |
| `ts-pa+voi@125` | 82.0 [70.0, 92.0] | 25.4 [22.0, 29.0] | 28.1 [21.6, 35.0] | 0.00 |

![Success rate over time, pending_surge](charts/allocator-limits-holdout-pending_surge.png)

### upi_2025_03_replay

Approximate replay of the March 2025 UPI disruption: UPI success near 50-60% for about an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 91.46 [91.44, 91.49] | 59.08 [58.93, 59.24] | 12.71 [12.68, 12.74] | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.1, 2.1] | 31.4 [30.5, 32.3] | 79.1 [78.9, 79.3] | 0 |
| `ts-pa+voi` | 91.46 [91.44, 91.48] | 59.08 [58.91, 59.25] | 12.70 [12.67, 12.73] | 0.93 [0.92, 0.93] | 1.4 [1.3, 1.5] | 2.2 [2.2, 2.3] | 37.0 [35.8, 38.2] | 80.0 [79.7, 80.2] | 0 |
| `ts+naive` † | 91.46 [91.44, 91.49] | 59.04 [58.88, 59.20] | 12.71 [12.68, 12.73] | 71.15 [70.22, 72.07] | 7.2 [7.0, 7.5] | 2.0 [2.0, 2.0] | 26.8 [26.2, 27.4] | 81.1 [81.0, 81.3] | 233773 [230852, 236740] |
| `ts-pa+voi@50` | 91.47 [91.45, 91.49] | 59.04 [58.91, 59.17] | 12.71 [12.68, 12.74] | 0.46 [0.46, 0.46] | 1.0 [1.0, 1.1] | 2.4 [2.4, 2.4] | 48.1 [46.4, 49.9] | 78.6 [78.4, 78.9] | 0 |
| `ts-pa+voi@75` | 91.47 [91.45, 91.49] | 59.12 [58.96, 59.28] | 12.71 [12.68, 12.74] | 0.70 [0.69, 0.70] | 1.0 [1.0, 1.1] | 2.3 [2.3, 2.3] | 41.2 [40.0, 42.5] | 79.4 [79.2, 79.5] | 0 |
| `ts-pa+voi@125` | 91.46 [91.44, 91.48] | 59.10 [58.93, 59.27] | 12.70 [12.67, 12.73] | 1.16 [1.15, 1.17] | 1.9 [1.8, 2.0] | 2.2 [2.2, 2.2] | 41.0 [39.7, 42.2] | 79.7 [79.5, 79.9] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 5.7 [5.5, 5.8] | 180.2 [179.7, 180.5] | 0.02 [0.00, 0.06] |
| `ts-pa+voi` | 100.0 | 5.6 [5.4, 5.8] | 180.5 | 0.00 |
| `ts+naive` † | 100.0 | 5.8 [5.6, 6.0] | 180.3 [179.9, 180.5] | 0.02 [0.00, 0.06] |
| `ts-pa+voi@50` | 100.0 | 5.6 [5.4, 5.8] | 180.5 | 0.00 |
| `ts-pa+voi@75` | 100.0 | 5.7 [5.5, 5.9] | 180.5 | 0.00 |
| `ts-pa+voi@125` | 100.0 | 5.8 [5.7, 6.0] | 180.0 [178.9, 180.5] | 0.02 [0.00, 0.06] |

![Success rate over time, upi_2025_03_replay](charts/allocator-limits-holdout-upi_2025_03_replay.png)

<!-- END GENERATED allocator-limits-holdout -->

<!-- BEGIN GENERATED feedback-cost-holdout -->
## Feedback-cost-aware routing and cascade on holdout scenarios

Generated by `scripts\experiments.cmd --set holdout --policies ts-pa+schedule,ts-pa-k0.1+schedule,ts-pa-k0.25+schedule,ts-pa-k0.5+schedule,ts-pa-k1+schedule,ts-pa-k2+schedule,ts-pa+schedule+cascade,ts-pa-k0.1+schedule+cascade,ts-pa-k0.25+schedule+cascade,ts-pa-k0.5+schedule+cascade,ts-pa-k1+schedule+cascade,ts-pa-k2+schedule+cascade --seeds 50 --report feedback-cost --intents 100000`. Set **holdout**, 9 scenarios, seeds 1–50, 99,098–123,154 intents per run. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice with identical results hashes (R6).

Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every 10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a budget-matched comparison; marked †). Policies ending in `+cascade` retry a technical decline once, at a PSP not tried yet for the intent, if it arrives within 60 s of the first attempt (DESIGN §8.6); business declines and pending or timed-out attempts never cascade. Every other policy makes one attempt per intent.

Metrics: **success** = intents that eventually moved money (ground truth, pending included) / intents. **Incident-window success** = the same over intents that arrived while an incident was active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one bank received in one second. **Resolution** = time from attempt creation until the router learned the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run.

Outage detection (DESIGN §8.5): every run has a CUSUM detector per PSP and per (PSP, payer bank) on the technical-failure signal (technical declines and timeouts count as failures, successes as not, pending attempts when resolved), with the frozen configuration from `config/detector.yaml` (δ = 0.02, h₁ = 12, h₂ = 24, h_r = 3, cool-down 5 min, ρ = 0.05; thresholds tuned on train scenarios only). It routes only in `-elim` policies and watches as a shadow everywhere else. **Detected** = detectable incidents (those that change failures) with a target key (the incident's (PSP, bank) paths, and its PSPs when it covers every bank) unhealthy before the incident ends. **Detection delay** = incident start to the first unhealthy target key, over detected incidents. **Recovery** = incident end until every target key is healthy again. **False alarms / day** = keys turning unhealthy outside every incident targeting them (plus 30 min after its end), per simulated day; on `quiet_day` every alarm is false.

Pending-aware variants (DESIGN §8.2) are `ts` plus pseudo-counts for attempts the router has not                     resolved yet, decayed like `ts`'s own counts from each attempt's start. `ts-pa`: each such attempt                     ≥ 30 s old counts as q(a) of a success and f(a) of a technical failure, from a decayed actuarial                     life table of resolution age per (PSP, payer bank, pending/timeout) pooled toward the PSP and                     global curves (60-min half-life, parents worth 20 pseudo-attempts per age bin), refreshed every                     5 s. `ts-lambda` (ablation): λ = 0.5 failures per attempt unresolved after τ = 90 s, no survival                     model. All parameters were fixed before any run and not tuned.

### All scenarios pooled

Per seed, the plain average over scenarios; CI over seeds. Detection is pooled over incidents (detected %, delay) and simulated days (false alarms) of all scenarios.

| Policy | Success % | Incident-window success % | NPCI violations | Detected % | Detection delay (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.12, 85.23] | 0 | 96.8 [95.3, 98.3] | 22.6 [21.5, 23.6] | 0.45 [0.44, 0.45] |
| `ts-pa-k0.1+schedule` | 93.53 [93.51, 93.55] | 85.23 [85.17, 85.29] | 0 | 97.5 [96.0, 98.8] | 23.3 [22.3, 24.3] | 0.45 [0.44, 0.46] |
| `ts-pa-k0.25+schedule` | 93.54 [93.52, 93.56] | 85.24 [85.19, 85.29] | 0 | 97.5 [96.0, 98.8] | 24.5 [23.3, 25.8] | 0.46 [0.45, 0.47] |
| `ts-pa-k0.5+schedule` | 93.55 [93.53, 93.57] | 85.28 [85.22, 85.34] | 0 | 93.5 [91.5, 95.5] | 25.0 [23.7, 26.4] | 0.46 [0.45, 0.48] |
| `ts-pa-k1+schedule` | 93.55 [93.53, 93.57] | 85.27 [85.21, 85.33] | 0 | 88.3 [85.8, 90.8] | 24.0 [22.2, 25.8] | 0.47 [0.45, 0.50] |
| `ts-pa-k2+schedule` | 93.57 [93.55, 93.59] | 85.28 [85.22, 85.35] | 0 | 83.3 [80.5, 86.0] | 24.2 [22.4, 26.3] | 0.48 [0.46, 0.51] |
| `ts-pa+schedule+cascade` | 94.54 [94.53, 94.56] | 90.33 [90.28, 90.37] | 0 | 97.0 [95.5, 98.5] | 22.1 [20.7, 23.5] | 0.45 [0.44, 0.45] |
| `ts-pa-k0.1+schedule+cascade` | 94.55 [94.53, 94.57] | 90.30 [90.25, 90.35] | 0 | 98.3 [97.0, 99.3] | 23.0 [21.9, 24.1] | 0.45 [0.44, 0.45] |
| `ts-pa-k0.25+schedule+cascade` | 94.55 [94.53, 94.57] | 90.33 [90.28, 90.38] | 0 | 97.3 [95.5, 98.8] | 23.1 [21.9, 24.3] | 0.46 [0.45, 0.47] |
| `ts-pa-k0.5+schedule+cascade` | 94.56 [94.54, 94.58] | 90.35 [90.29, 90.40] | 0 | 94.3 [92.0, 96.3] | 25.4 [24.1, 26.7] | 0.46 [0.45, 0.47] |
| `ts-pa-k1+schedule+cascade` | 94.57 [94.55, 94.58] | 90.39 [90.34, 90.44] | 0 | 87.8 [85.5, 90.0] | 22.7 [20.9, 24.6] | 0.49 [0.46, 0.53] |
| `ts-pa-k2+schedule+cascade` | 94.56 [94.55, 94.58] | 90.41 [90.36, 90.46] | 0 | 83.8 [81.0, 86.3] | 23.5 [21.5, 25.6] | 0.51 [0.48, 0.56] |

Feedback-cost-aware routing (DESIGN §8.3): `-k<κ>` scores PSP p as θ̃ₚ − κ · ĉₚ, where ĉₚ is the estimated status checks per payment on p for the payment's bank: ĉ(p, b) = r̂(p, b) · k̂(p). r̂ is the decayed share of p's responses that were pending or timed out (15-min half-life; PSP-level prior 2% worth 50 responses, bank level pooled toward it with weight 10) and k̂ the decayed status checks sent per indeterminate attempt of p (60-min half-life, prior 1 check worth 20 attempts). The same penalty applies to the Monte Carlo propensity draws, so logged propensities stay exact. A κ variant draws the same random numbers as its family, so `-k0` decides exactly like it. κ values and estimator parameters were fixed before any run; no κ is selected from these results. Fees are the scenario's per-attempt PSP fees, so a cascade pays twice. Checks are spent by the resolver, so with the `schedule` resolver the check count is an outcome of routing, not a fixed budget.

### Trade-off: success vs status checks vs fees

All scenarios pooled: per seed, the plain average over scenarios (incident-window success over scenarios with incidents); 95% bootstrap CI over seeds.

| Policy | κ | Cascade | Success % | Incident-window success % | Checks / 1,000 intents | Fee / intent (paise) | Fee / successful intent (paise) | Cascaded intents % |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | — | no | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.23] | 23.3 [23.1, 23.4] | 141.17 [140.93, 141.39] | 150.96 [150.72, 151.19] | 0.00 |
| `ts-pa-k0.1+schedule` | 0.1 | no | 93.53 [93.51, 93.55] | 85.23 [85.17, 85.29] | 23.3 [23.1, 23.4] | 142.89 [142.65, 143.13] | 152.78 [152.52, 153.04] | 0.00 |
| `ts-pa-k0.25+schedule` | 0.25 | no | 93.54 [93.52, 93.56] | 85.24 [85.19, 85.29] | 23.2 [23.0, 23.3] | 143.70 [143.41, 143.98] | 153.64 [153.34, 153.95] | 0.00 |
| `ts-pa-k0.5+schedule` | 0.5 | no | 93.55 [93.53, 93.57] | 85.28 [85.22, 85.34] | 23.0 [22.9, 23.2] | 144.96 [144.63, 145.30] | 154.97 [154.62, 155.32] | 0.00 |
| `ts-pa-k1+schedule` | 1 | no | 93.55 [93.53, 93.57] | 85.27 [85.21, 85.33] | 23.0 [22.8, 23.2] | 146.34 [145.94, 146.71] | 156.43 [156.02, 156.82] | 0.00 |
| `ts-pa-k2+schedule` | 2 | no | 93.57 [93.55, 93.59] | 85.28 [85.22, 85.35] | 22.8 [22.6, 22.9] | 148.21 [147.78, 148.66] | 158.40 [157.95, 158.88] | 0.00 |
| `ts-pa+schedule+cascade` | — | yes | 94.54 [94.53, 94.56] | 90.33 [90.28, 90.38] | 24.0 [23.8, 24.1] | 142.97 [142.76, 143.17] | 151.23 [151.02, 151.44] | 1.20 [1.19, 1.21] |
| `ts-pa-k0.1+schedule+cascade` | 0.1 | yes | 94.55 [94.53, 94.57] | 90.30 [90.25, 90.35] | 23.8 [23.6, 23.9] | 144.52 [144.28, 144.75] | 152.86 [152.60, 153.12] | 1.19 [1.19, 1.20] |
| `ts-pa-k0.25+schedule+cascade` | 0.25 | yes | 94.55 [94.53, 94.57] | 90.33 [90.28, 90.38] | 23.8 [23.6, 23.9] | 145.49 [145.25, 145.73] | 153.88 [153.63, 154.13] | 1.19 [1.18, 1.20] |
| `ts-pa-k0.5+schedule+cascade` | 0.5 | yes | 94.56 [94.54, 94.58] | 90.35 [90.29, 90.40] | 23.5 [23.4, 23.7] | 146.54 [146.28, 146.80] | 154.98 [154.70, 155.26] | 1.19 [1.19, 1.20] |
| `ts-pa-k1+schedule+cascade` | 1 | yes | 94.57 [94.55, 94.58] | 90.39 [90.34, 90.44] | 23.4 [23.3, 23.5] | 148.14 [147.87, 148.41] | 156.67 [156.37, 156.95] | 1.19 [1.18, 1.19] |
| `ts-pa-k2+schedule+cascade` | 2 | yes | 94.56 [94.55, 94.58] | 90.41 [90.36, 90.46] | 23.3 [23.2, 23.5] | 149.60 [149.02, 150.18] | 158.21 [157.58, 158.82] | 1.18 [1.18, 1.19] |

### Paired differences vs `ts-pa+schedule`

Mean per-seed difference, all scenarios pooled, with a 95% bootstrap CI over seeds. Positive success is better; negative checks and fees are cheaper.

| Policy | Δ success (pts) | Δ incident-window success (pts) | Δ checks / 1,000 intents | Δ fee / intent (paise) |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa-k0.1+schedule` | +0.01 [+0.01, +0.02] | +0.06 [+0.01, +0.11] | -0.0 [-0.1, +0.1] | +1.72 [+1.42, +2.03] |
| `ts-pa-k0.25+schedule` | +0.02 [+0.01, +0.03] | +0.07 [+0.02, +0.12] | -0.1 [-0.2, +0.1] | +2.54 [+2.23, +2.85] |
| `ts-pa-k0.5+schedule` | +0.03 [+0.02, +0.04] | +0.11 [+0.05, +0.16] | -0.2 [-0.3, -0.1] | +3.80 [+3.48, +4.12] |
| `ts-pa-k1+schedule` | +0.04 [+0.03, +0.04] | +0.09 [+0.05, +0.14] | -0.3 [-0.4, -0.1] | +5.17 [+4.80, +5.54] |
| `ts-pa-k2+schedule` | +0.05 [+0.04, +0.06] | +0.11 [+0.06, +0.17] | -0.5 [-0.6, -0.4] | +7.04 [+6.56, +7.50] |
| `ts-pa+schedule+cascade` | +1.03 [+1.02, +1.04] | +5.16 [+5.10, +5.21] | +0.7 [+0.6, +0.8] | +1.81 [+1.53, +2.09] |
| `ts-pa-k0.1+schedule+cascade` | +1.03 [+1.02, +1.04] | +5.13 [+5.08, +5.18] | +0.5 [+0.4, +0.6] | +3.36 [+3.04, +3.67] |
| `ts-pa-k0.25+schedule+cascade` | +1.03 [+1.02, +1.04] | +5.16 [+5.10, +5.21] | +0.5 [+0.4, +0.6] | +4.33 [+4.02, +4.62] |
| `ts-pa-k0.5+schedule+cascade` | +1.04 [+1.03, +1.05] | +5.17 [+5.12, +5.23] | +0.3 [+0.1, +0.4] | +5.38 [+5.02, +5.72] |
| `ts-pa-k1+schedule+cascade` | +1.05 [+1.04, +1.06] | +5.21 [+5.15, +5.27] | +0.2 [+0.0, +0.3] | +6.98 [+6.62, +7.33] |
| `ts-pa-k2+schedule+cascade` | +1.05 [+1.04, +1.06] | +5.24 [+5.18, +5.29] | +0.1 [-0.1, +0.2] | +8.44 [+7.80, +9.09] |

### Trade-off on `pending_surge`

Per-run values; CI over seeds. Δ incident-window success is paired by seed against `ts-pa+schedule`.

| Policy | κ | Cascade | Success % | Incident-window success % | Checks / 1,000 intents | Fee / intent (paise) | Fee / successful intent (paise) | Cascaded intents % | Δ incident-window success (pts) |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | — | no | 93.85 [93.83, 93.87] | 93.25 [93.14, 93.35] | 23.1 [23.0, 23.3] | 141.80 [141.51, 142.08] | 151.10 [150.79, 151.39] | 0.00 | — |
| `ts-pa-k0.1+schedule` | 0.1 | no | 93.87 [93.85, 93.89] | 93.37 [93.27, 93.48] | 22.9 [22.7, 23.1] | 143.81 [143.49, 144.13] | 153.20 [152.87, 153.53] | 0.00 | +0.13 [+0.05, +0.21] |
| `ts-pa-k0.25+schedule` | 0.25 | no | 93.88 [93.86, 93.90] | 93.47 [93.37, 93.56] | 22.9 [22.7, 23.1] | 144.78 [144.43, 145.12] | 154.22 [153.84, 154.58] | 0.00 | +0.22 [+0.14, +0.29] |
| `ts-pa-k0.5+schedule` | 0.5 | no | 93.90 [93.88, 93.92] | 93.59 [93.50, 93.68] | 22.5 [22.3, 22.7] | 145.89 [145.46, 146.33] | 155.37 [154.93, 155.84] | 0.00 | +0.34 [+0.26, +0.42] |
| `ts-pa-k1+schedule` | 1 | no | 93.90 [93.88, 93.93] | 93.68 [93.58, 93.77] | 22.4 [22.2, 22.6] | 147.42 [146.97, 147.89] | 156.99 [156.51, 157.47] | 0.00 | +0.43 [+0.36, +0.50] |
| `ts-pa-k2+schedule` | 2 | no | 93.92 [93.90, 93.94] | 93.75 [93.64, 93.85] | 22.2 [22.0, 22.3] | 149.58 [148.97, 150.16] | 159.25 [158.62, 159.89] | 0.00 | +0.50 [+0.40, +0.60] |
| `ts-pa+schedule+cascade` | — | yes | 94.70 [94.68, 94.72] | 94.08 [94.00, 94.16] | 23.5 [23.3, 23.7] | 143.22 [142.94, 143.47] | 151.24 [150.95, 151.51] | 0.90 [0.90, 0.91] | +0.83 [+0.74, +0.93] |
| `ts-pa-k0.1+schedule+cascade` | 0.1 | yes | 94.71 [94.69, 94.73] | 94.17 [94.07, 94.26] | 23.2 [23.0, 23.3] | 144.97 [144.66, 145.27] | 153.07 [152.74, 153.39] | 0.90 [0.89, 0.90] | +0.92 [+0.83, +1.01] |
| `ts-pa-k0.25+schedule+cascade` | 0.25 | yes | 94.72 [94.70, 94.74] | 94.29 [94.19, 94.38] | 23.0 [22.8, 23.3] | 146.13 [145.81, 146.45] | 154.27 [153.93, 154.59] | 0.89 [0.89, 0.90] | +1.04 [+0.94, +1.14] |
| `ts-pa-k0.5+schedule+cascade` | 0.5 | yes | 94.73 [94.71, 94.75] | 94.40 [94.30, 94.49] | 22.7 [22.5, 22.8] | 147.01 [146.61, 147.40] | 155.19 [154.78, 155.61] | 0.90 [0.89, 0.90] | +1.15 [+1.04, +1.25] |
| `ts-pa-k1+schedule+cascade` | 1 | yes | 94.75 [94.72, 94.77] | 94.48 [94.38, 94.57] | 22.5 [22.4, 22.7] | 149.03 [148.63, 149.43] | 157.29 [156.88, 157.70] | 0.89 [0.89, 0.90] | +1.23 [+1.14, +1.33] |
| `ts-pa-k2+schedule+cascade` | 2 | yes | 94.74 [94.73, 94.76] | 94.51 [94.42, 94.59] | 22.3 [22.2, 22.5] | 150.43 [149.79, 151.03] | 158.78 [158.09, 159.40] | 0.89 [0.88, 0.90] | +1.26 [+1.18, +1.35] |

### Trade-off on `upi_2025_03_replay`

Per-run values; CI over seeds. Δ incident-window success is paired by seed against `ts-pa+schedule`.

| Policy | κ | Cascade | Success % | Incident-window success % | Checks / 1,000 intents | Fee / intent (paise) | Fee / successful intent (paise) | Cascaded intents % | Δ incident-window success (pts) |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | — | no | 91.46 [91.44, 91.48] | 59.06 [58.90, 59.20] | 28.7 [28.5, 29.0] | 140.86 [140.50, 141.22] | 154.01 [153.64, 154.39] | 0.00 | — |
| `ts-pa-k0.1+schedule` | 0.1 | no | 91.47 [91.45, 91.50] | 59.15 [58.98, 59.33] | 28.8 [28.6, 29.1] | 142.83 [142.46, 143.21] | 156.15 [155.74, 156.55] | 0.00 | +0.09 [-0.05, +0.24] |
| `ts-pa-k0.25+schedule` | 0.25 | no | 91.47 [91.45, 91.49] | 59.04 [58.88, 59.22] | 28.8 [28.6, 29.0] | 143.41 [142.99, 143.84] | 156.78 [156.32, 157.26] | 0.00 | -0.01 [-0.16, +0.14] |
| `ts-pa-k0.5+schedule` | 0.5 | no | 91.49 [91.47, 91.51] | 59.11 [58.92, 59.30] | 28.6 [28.5, 28.8] | 144.93 [144.41, 145.44] | 158.42 [157.85, 158.99] | 0.00 | +0.05 [-0.12, +0.21] |
| `ts-pa-k1+schedule` | 1 | no | 91.49 [91.46, 91.51] | 59.11 [58.92, 59.30] | 28.6 [28.4, 28.8] | 145.62 [144.97, 146.26] | 159.17 [158.46, 159.85] | 0.00 | +0.05 [-0.09, +0.20] |
| `ts-pa-k2+schedule` | 2 | no | 91.50 [91.48, 91.52] | 59.17 [59.00, 59.34] | 28.5 [28.3, 28.7] | 147.29 [146.52, 148.07] | 160.97 [160.13, 161.82] | 0.00 | +0.11 [-0.02, +0.24] |
| `ts-pa+schedule+cascade` | — | yes | 93.31 [93.29, 93.34] | 74.38 [74.24, 74.52] | 31.7 [31.5, 31.9] | 144.91 [144.57, 145.24] | 155.29 [154.94, 155.65] | 2.75 [2.73, 2.76] | +15.33 [+15.15, +15.50] |
| `ts-pa-k0.1+schedule+cascade` | 0.1 | yes | 93.31 [93.29, 93.33] | 74.29 [74.16, 74.42] | 31.5 [31.3, 31.7] | 146.56 [146.12, 146.96] | 157.06 [156.59, 157.51] | 2.73 [2.72, 2.75] | +15.24 [+15.06, +15.41] |
| `ts-pa-k0.25+schedule+cascade` | 0.25 | yes | 93.32 [93.29, 93.34] | 74.30 [74.16, 74.46] | 31.5 [31.3, 31.7] | 147.35 [146.92, 147.75] | 157.91 [157.46, 158.34] | 2.74 [2.72, 2.75] | +15.25 [+15.08, +15.41] |
| `ts-pa-k0.5+schedule+cascade` | 0.5 | yes | 93.32 [93.29, 93.34] | 74.33 [74.17, 74.49] | 31.2 [31.0, 31.4] | 148.54 [148.05, 149.02] | 159.18 [158.66, 159.69] | 2.73 [2.72, 2.75] | +15.27 [+15.09, +15.46] |
| `ts-pa-k1+schedule+cascade` | 1 | yes | 93.33 [93.31, 93.36] | 74.40 [74.25, 74.55] | 31.1 [30.9, 31.3] | 149.75 [149.22, 150.27] | 160.45 [159.89, 161.01] | 2.73 [2.72, 2.74] | +15.34 [+15.16, +15.52] |
| `ts-pa-k2+schedule+cascade` | 2 | yes | 93.32 [93.30, 93.34] | 74.33 [74.19, 74.48] | 31.1 [30.8, 31.3] | 150.95 [149.87, 151.95] | 161.75 [160.64, 162.82] | 2.73 [2.71, 2.74] | +15.28 [+15.10, +15.46] |

![Success vs status checks over κ](charts/feedback-cost-holdout-tradeoff-checks.png)

![Success vs PSP fees over κ](charts/feedback-cost-holdout-tradeoff-fees.png)

Per-scenario charts below show the first 5 policies listed.

### bank_degradation

bank-b declines and pends more on every PSP and its status API shrinks to 20% for 90 minutes.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.29 [93.27, 93.31] | 61.82 [61.52, 62.12] | 12.79 [12.76, 12.82] | 1.00 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 37.1 [35.9, 38.3] | 77.1 [76.9, 77.4] | 0 |
| `ts-pa-k0.1+schedule` | 93.30 [93.28, 93.32] | 61.96 [61.60, 62.32] | 12.79 [12.76, 12.82] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 37.9 [36.6, 39.2] | 76.9 [76.6, 77.2] | 0 |
| `ts-pa-k0.25+schedule` | 93.31 [93.29, 93.33] | 61.95 [61.64, 62.27] | 12.79 [12.76, 12.81] | 1.00 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.5] | 37.2 [35.9, 38.5] | 77.0 [76.7, 77.2] | 0 |
| `ts-pa-k0.5+schedule` | 93.32 [93.30, 93.34] | 62.01 [61.70, 62.33] | 12.80 [12.77, 12.83] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.5] | 37.8 [36.5, 39.2] | 76.9 [76.7, 77.2] | 0 |
| `ts-pa-k1+schedule` | 93.32 [93.30, 93.34] | 61.88 [61.54, 62.20] | 12.80 [12.77, 12.83] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.5] | 38.8 [37.4, 40.1] | 76.9 [76.6, 77.2] | 0 |
| `ts-pa-k2+schedule` | 93.33 [93.31, 93.36] | 61.90 [61.55, 62.24] | 12.79 [12.77, 12.82] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 37.6 [36.4, 38.9] | 76.9 [76.7, 77.1] | 0 |
| `ts-pa+schedule+cascade` | 94.49 [94.47, 94.51] | 81.01 [80.79, 81.21] | 12.96 [12.93, 12.99] | 1.00 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 37.0 [35.8, 38.3] | 77.1 [76.8, 77.3] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 94.49 [94.47, 94.51] | 80.79 [80.55, 81.04] | 12.95 [12.92, 12.98] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.6] | 37.5 [36.3, 38.6] | 77.1 [76.8, 77.3] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 94.49 [94.47, 94.51] | 80.84 [80.59, 81.09] | 12.96 [12.93, 12.99] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.5] | 37.9 [36.7, 39.0] | 77.0 [76.7, 77.2] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 94.49 [94.47, 94.51] | 80.75 [80.53, 80.98] | 12.95 [12.93, 12.98] | 1.00 [1.00, 1.01] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.5] | 36.9 [35.6, 38.2] | 77.1 [76.9, 77.4] | 0 |
| `ts-pa-k1+schedule+cascade` | 94.50 [94.48, 94.52] | 80.84 [80.61, 81.08] | 12.95 [12.92, 12.98] | 1.00 [1.00, 1.01] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.5] | 37.5 [36.5, 38.5] | 77.2 [76.9, 77.4] | 0 |
| `ts-pa-k2+schedule+cascade` | 94.50 [94.48, 94.52] | 81.07 [80.83, 81.31] | 12.95 [12.93, 12.99] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 37.9 [36.7, 39.0] | 77.0 [76.8, 77.2] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 10.6 [9.7, 11.5] | 92.5 [86.2, 99.3] | 4.00 |
| `ts-pa-k0.1+schedule` | 100.0 | 9.5 [8.8, 10.4] | 97.5 [88.1, 108.5] | 3.98 [3.92, 4.04] |
| `ts-pa-k0.25+schedule` | 100.0 | 9.1 [8.4, 9.8] | 97.2 [90.0, 105.0] | 4.08 [4.02, 4.16] |
| `ts-pa-k0.5+schedule` | 100.0 | 8.5 [7.7, 9.3] | 128.1 [114.6, 143.0] | 4.06 [3.98, 4.16] |
| `ts-pa-k1+schedule` | 100.0 | 7.2 [6.4, 8.1] | 172.1 [154.8, 190.2] | 4.12 [4.00, 4.26] |
| `ts-pa-k2+schedule` | 100.0 | 5.5 [5.0, 6.1] | 213.7 [195.0, 232.1] | 4.16 [4.02, 4.30] |
| `ts-pa+schedule+cascade` | 100.0 | 8.4 [7.9, 8.9] | 88.9 [83.3, 94.9] | 4.02 [4.00, 4.06] |
| `ts-pa-k0.1+schedule+cascade` | 100.0 | 7.4 [6.7, 8.1] | 93.9 [87.8, 100.3] | 4.02 [4.00, 4.06] |
| `ts-pa-k0.25+schedule+cascade` | 100.0 | 6.9 [6.3, 7.5] | 107.3 [97.8, 117.3] | 4.06 [4.00, 4.14] |
| `ts-pa-k0.5+schedule+cascade` | 100.0 | 6.7 [6.0, 7.5] | 122.7 [110.5, 136.2] | 4.06 [4.00, 4.14] |
| `ts-pa-k1+schedule+cascade` | 100.0 | 5.9 [5.3, 6.4] | 178.6 [159.4, 198.3] | 4.12 [4.02, 4.26] |
| `ts-pa-k2+schedule+cascade` | 100.0 | 5.1 [4.5, 5.7] | 214.6 [197.5, 231.0] | 4.28 [4.14, 4.44] |

![Success rate over time, bank_degradation](charts/feedback-cost-holdout-bank_degradation.png)

### flapping

psp-b flaps for two hours: about 2 minutes broken in every 6.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.84 [93.82, 93.86] | 93.50 [93.44, 93.56] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 [1.9, 2.1] | 2.5 [2.5, 2.5] | 37.9 [36.6, 39.2] | 76.9 [76.7, 77.2] | 0 |
| `ts-pa-k0.1+schedule` | 93.85 [93.83, 93.87] | 93.51 [93.45, 93.56] | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 39.2 [37.7, 40.7] | 76.6 [76.3, 76.8] | 0 |
| `ts-pa-k0.25+schedule` | 93.86 [93.84, 93.88] | 93.51 [93.45, 93.57] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 38.6 [37.2, 40.0] | 76.7 [76.5, 77.0] | 0 |
| `ts-pa-k0.5+schedule` | 93.87 [93.85, 93.89] | 93.54 [93.48, 93.61] | 12.87 [12.84, 12.90] | 1.01 [1.01, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 39.2 [37.7, 40.7] | 76.7 [76.4, 77.0] | 0 |
| `ts-pa-k1+schedule` | 93.87 [93.85, 93.89] | 93.50 [93.44, 93.56] | 12.87 [12.84, 12.90] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.3 [37.8, 40.8] | 76.5 [76.2, 76.8] | 0 |
| `ts-pa-k2+schedule` | 93.87 [93.85, 93.89] | 93.46 [93.37, 93.54] | 12.86 [12.83, 12.89] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.1 [37.6, 40.6] | 76.6 [76.4, 76.9] | 0 |
| `ts-pa+schedule+cascade` | 94.74 [94.72, 94.76] | 94.70 [94.65, 94.75] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.2 [36.8, 39.6] | 76.7 [76.4, 77.0] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 94.75 [94.73, 94.77] | 94.70 [94.64, 94.75] | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.6 [2.5, 2.6] | 39.0 [37.7, 40.3] | 76.6 [76.4, 76.9] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 94.74 [94.72, 94.76] | 94.69 [94.63, 94.75] | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 | 2.6 [2.5, 2.6] | 39.3 [38.1, 40.6] | 76.5 [76.3, 76.8] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 94.75 [94.73, 94.77] | 94.71 [94.66, 94.77] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.01] | 2.0 [1.9, 2.0] | 2.6 [2.5, 2.6] | 38.8 [37.3, 40.3] | 76.8 [76.5, 77.0] | 0 |
| `ts-pa-k1+schedule+cascade` | 94.76 [94.74, 94.78] | 94.73 [94.67, 94.79] | 13.00 [12.97, 13.03] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.8 [38.6, 41.0] | 76.7 [76.4, 76.9] | 0 |
| `ts-pa-k2+schedule+cascade` | 94.75 [94.73, 94.77] | 94.71 [94.65, 94.76] | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 [1.9, 2.0] | 2.6 [2.5, 2.6] | 39.2 [38.0, 40.4] | 76.6 [76.4, 76.8] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 8.5 [7.0, 10.2] | 28.5 [23.1, 35.8] | 0.00 |
| `ts-pa-k0.1+schedule` | 100.0 | 8.2 [6.3, 10.3] | 27.9 [24.6, 31.4] | 0.00 |
| `ts-pa-k0.25+schedule` | 100.0 | 8.6 [6.9, 10.4] | 28.4 [23.9, 33.6] | 0.04 [0.00, 0.10] |
| `ts-pa-k0.5+schedule` | 100.0 | 10.5 [8.6, 12.7] | 34.1 [29.5, 39.0] | 0.02 [0.00, 0.06] |
| `ts-pa-k1+schedule` | 100.0 | 10.9 [8.2, 13.8] | 40.6 [27.2, 57.0] | 0.02 [0.00, 0.06] |
| `ts-pa-k2+schedule` | 100.0 | 12.4 [7.8, 18.2] | 61.0 [45.3, 79.4] | 0.06 [0.00, 0.16] |
| `ts-pa+schedule+cascade` | 100.0 | 6.5 [5.4, 7.6] | 28.7 [25.5, 31.9] | 0.00 |
| `ts-pa-k0.1+schedule+cascade` | 100.0 | 8.6 [6.6, 11.2] | 27.4 [24.8, 30.1] | 0.00 |
| `ts-pa-k0.25+schedule+cascade` | 100.0 | 10.0 [7.7, 12.7] | 28.9 [25.1, 33.0] | 0.00 |
| `ts-pa-k0.5+schedule+cascade` | 100.0 | 12.4 [9.1, 16.2] | 30.0 [26.1, 34.5] | 0.02 [0.00, 0.06] |
| `ts-pa-k1+schedule+cascade` | 100.0 | 10.7 [8.0, 13.9] | 37.9 [27.0, 51.3] | 0.02 [0.00, 0.06] |
| `ts-pa-k2+schedule+cascade` | 100.0 | 11.1 [7.4, 15.3] | 53.5 [38.2, 71.7] | 0.06 [0.00, 0.14] |

![Success rate over time, flapping](charts/feedback-cost-holdout-flapping.png)

### peak_rush

Traffic rises 2.5x for two hours in the evening peak; psp-c strains under the load.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.83 [93.81, 93.85] | 93.66 [93.63, 93.70] | 15.75 [15.71, 15.78] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.5 [37.3, 39.5] | 76.8 [76.6, 77.0] | 0 |
| `ts-pa-k0.1+schedule` | 93.84 [93.82, 93.86] | 93.68 [93.65, 93.71] | 15.75 [15.72, 15.79] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.8 [38.5, 41.1] | 76.6 [76.3, 76.8] | 0 |
| `ts-pa-k0.25+schedule` | 93.85 [93.83, 93.87] | 93.69 [93.66, 93.73] | 15.75 [15.72, 15.78] | 1.01 [1.01, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 39.3 [38.2, 40.5] | 76.7 [76.5, 76.9] | 0 |
| `ts-pa-k0.5+schedule` | 93.87 [93.85, 93.88] | 93.72 [93.69, 93.75] | 15.76 [15.73, 15.80] | 1.02 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.9 [37.8, 40.0] | 76.6 [76.3, 76.8] | 0 |
| `ts-pa-k1+schedule` | 93.88 [93.86, 93.90] | 93.74 [93.71, 93.78] | 15.76 [15.73, 15.80] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.1 [37.9, 40.4] | 76.6 [76.3, 76.8] | 0 |
| `ts-pa-k2+schedule` | 93.89 [93.87, 93.91] | 93.77 [93.73, 93.80] | 15.76 [15.73, 15.79] | 1.02 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.6 [2.5, 2.6] | 39.5 [38.3, 40.6] | 76.6 [76.4, 76.8] | 0 |
| `ts-pa+schedule+cascade` | 94.74 [94.73, 94.76] | 94.74 [94.71, 94.77] | 15.91 [15.88, 15.95] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.7 [37.5, 40.0] | 76.7 [76.4, 76.9] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 94.75 [94.73, 94.77] | 94.74 [94.71, 94.77] | 15.91 [15.88, 15.95] | 1.01 [1.01, 1.02] | 2.1 [2.0, 2.1] | 2.6 [2.5, 2.6] | 39.4 [38.3, 40.5] | 76.6 [76.4, 76.8] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 94.75 [94.73, 94.77] | 94.75 [94.71, 94.78] | 15.92 [15.88, 15.95] | 1.02 [1.01, 1.02] | 2.0 | 2.6 [2.5, 2.6] | 39.5 [38.4, 40.7] | 76.4 [76.2, 76.7] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 94.76 [94.74, 94.78] | 94.76 [94.73, 94.79] | 15.92 [15.88, 15.95] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.8 [37.5, 40.1] | 76.8 [76.6, 77.0] | 0 |
| `ts-pa-k1+schedule+cascade` | 94.76 [94.74, 94.78] | 94.75 [94.72, 94.78] | 15.92 [15.88, 15.95] | 1.01 [1.01, 1.02] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.6] | 39.0 [38.1, 39.9] | 76.8 [76.5, 77.0] | 0 |
| `ts-pa-k2+schedule+cascade` | 94.76 [94.75, 94.78] | 94.75 [94.72, 94.78] | 15.91 [15.88, 15.95] | 1.01 [1.01, 1.02] | 2.0 | 2.6 [2.5, 2.6] | 39.4 [38.3, 40.5] | 76.5 [76.3, 76.8] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 96.0 [90.0, 100.0] | 34.7 [29.0, 40.9] | 17.7 [12.9, 23.3] | 0.00 |
| `ts-pa-k0.1+schedule` | 86.0 [76.0, 94.0] | 44.4 [38.4, 50.8] | 18.0 [12.8, 23.9] | 0.02 [0.00, 0.06] |
| `ts-pa-k0.25+schedule` | 88.0 [78.0, 96.0] | 43.1 [36.7, 49.9] | 14.1 [9.4, 19.3] | 0.02 [0.00, 0.06] |
| `ts-pa-k0.5+schedule` | 76.0 [64.0, 88.0] | 46.4 [38.0, 55.5] | 29.4 [20.3, 41.2] | 0.02 [0.00, 0.06] |
| `ts-pa-k1+schedule` | 68.0 [54.0, 80.0] | 46.8 [37.1, 56.9] | 28.7 [16.7, 43.5] | 0.04 [0.00, 0.10] |
| `ts-pa-k2+schedule` | 52.0 [38.0, 66.0] | 58.0 [48.3, 67.9] | 42.8 [26.7, 61.3] | 0.02 [0.00, 0.06] |
| `ts-pa+schedule+cascade` | 96.0 [90.0, 100.0] | 38.2 [32.6, 44.4] | 17.7 [12.9, 23.0] | 0.00 |
| `ts-pa-k0.1+schedule+cascade` | 90.0 [80.0, 98.0] | 39.8 [33.9, 46.2] | 15.9 [11.1, 21.2] | 0.00 |
| `ts-pa-k0.25+schedule+cascade` | 88.0 [78.0, 96.0] | 38.2 [32.4, 44.7] | 22.8 [15.9, 31.1] | 0.00 |
| `ts-pa-k0.5+schedule+cascade` | 84.0 [74.0, 94.0] | 49.2 [40.9, 58.5] | 29.0 [20.2, 39.3] | 0.04 [0.00, 0.10] |
| `ts-pa-k1+schedule+cascade` | 68.0 [56.0, 80.0] | 48.6 [39.5, 58.2] | 31.1 [22.6, 40.3] | 0.10 [0.02, 0.18] |
| `ts-pa-k2+schedule+cascade` | 62.0 [48.0, 74.0] | 61.6 [50.6, 72.9] | 30.1 [21.1, 40.1] | 0.06 [0.00, 0.14] |

![Success rate over time, peak_rush](charts/feedback-cost-holdout-peak_rush.png)

### pending_surge

psp-b's UPI attempts go pending instead of failing for 75 minutes; most pending ones fail, very slowly.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.85 [93.83, 93.87] | 93.25 [93.14, 93.35] | 12.86 [12.83, 12.89] | 1.02 [1.02, 1.03] | 2.0 | 2.6 [2.6, 2.6] | 41.1 [39.7, 42.5] | 76.2 [75.9, 76.4] | 0 |
| `ts-pa-k0.1+schedule` | 93.87 [93.85, 93.89] | 93.37 [93.27, 93.48] | 12.87 [12.84, 12.90] | 1.02 [1.02, 1.03] | 2.0 | 2.6 [2.6, 2.7] | 41.8 [40.2, 43.4] | 76.1 [75.8, 76.4] | 0 |
| `ts-pa-k0.25+schedule` | 93.88 [93.86, 93.90] | 93.47 [93.37, 93.56] | 12.87 [12.84, 12.90] | 1.03 [1.02, 1.03] | 2.0 [2.0, 2.1] | 2.6 [2.6, 2.7] | 41.8 [40.5, 43.1] | 75.9 [75.7, 76.2] | 0 |
| `ts-pa-k0.5+schedule` | 93.90 [93.88, 93.92] | 93.59 [93.50, 93.68] | 12.88 [12.85, 12.90] | 1.02 [1.02, 1.03] | 2.0 | 2.6 [2.6, 2.6] | 41.1 [39.7, 42.5] | 76.2 [75.9, 76.5] | 0 |
| `ts-pa-k1+schedule` | 93.90 [93.88, 93.93] | 93.68 [93.58, 93.77] | 12.87 [12.85, 12.90] | 1.02 [1.01, 1.03] | 2.0 [2.0, 2.1] | 2.6 [2.6, 2.6] | 40.4 [38.8, 41.9] | 76.2 [75.9, 76.5] | 0 |
| `ts-pa-k2+schedule` | 93.92 [93.90, 93.94] | 93.75 [93.65, 93.85] | 12.88 [12.85, 12.90] | 1.02 [1.01, 1.03] | 2.0 | 2.6 [2.6, 2.6] | 40.1 [38.7, 41.6] | 76.2 [75.9, 76.4] | 0 |
| `ts-pa+schedule+cascade` | 94.70 [94.68, 94.72] | 94.08 [94.00, 94.16] | 12.99 [12.96, 13.02] | 1.03 [1.02, 1.03] | 2.0 [1.9, 2.1] | 2.6 [2.6, 2.7] | 41.4 [39.9, 43.0] | 75.9 [75.6, 76.1] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 94.71 [94.69, 94.73] | 94.17 [94.08, 94.26] | 12.99 [12.96, 13.02] | 1.03 [1.02, 1.03] | 2.0 [2.0, 2.1] | 2.6 [2.6, 2.7] | 41.8 [40.5, 43.2] | 76.0 [75.7, 76.2] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 94.72 [94.70, 94.74] | 94.29 [94.20, 94.38] | 13.00 [12.97, 13.03] | 1.03 [1.02, 1.03] | 2.0 [2.0, 2.1] | 2.6 [2.6, 2.7] | 41.4 [39.9, 42.9] | 76.0 [75.7, 76.2] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 94.73 [94.71, 94.75] | 94.40 [94.30, 94.50] | 12.99 [12.96, 13.02] | 1.02 [1.01, 1.03] | 2.0 [2.0, 2.1] | 2.6 [2.6, 2.6] | 40.9 [39.3, 42.5] | 76.2 [75.9, 76.4] | 0 |
| `ts-pa-k1+schedule+cascade` | 94.75 [94.72, 94.77] | 94.48 [94.38, 94.57] | 13.00 [12.97, 13.03] | 1.02 [1.01, 1.02] | 2.0 [1.9, 2.1] | 2.6 [2.6, 2.6] | 41.2 [40.0, 42.3] | 76.2 [76.0, 76.4] | 0 |
| `ts-pa-k2+schedule+cascade` | 94.74 [94.73, 94.76] | 94.51 [94.42, 94.59] | 12.99 [12.96, 13.02] | 1.02 [1.01, 1.03] | 2.0 | 2.6 [2.6, 2.6] | 40.5 [39.3, 41.7] | 76.3 [76.1, 76.5] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 78.0 [66.0, 88.0] | 27.2 [23.1, 31.8] | 25.3 [18.9, 32.2] | 0.00 |
| `ts-pa-k0.1+schedule` | 98.0 [94.0, 100.0] | 33.4 [29.5, 37.4] | 48.9 [45.0, 52.8] | 0.02 [0.00, 0.06] |
| `ts-pa-k0.25+schedule` | 92.0 [84.0, 98.0] | 39.5 [34.7, 44.4] | 61.4 [56.1, 66.9] | 0.00 |
| `ts-pa-k0.5+schedule` | 74.0 [62.0, 86.0] | 46.8 [41.7, 51.8] | 64.6 [58.9, 70.4] | 0.00 |
| `ts-pa-k1+schedule` | 58.0 [44.0, 72.0] | 44.2 [38.7, 49.6] | 63.5 [57.8, 68.9] | 0.04 [0.00, 0.10] |
| `ts-pa-k2+schedule` | 44.0 [30.0, 58.0] | 48.0 [40.5, 55.0] | 100.2 [75.5, 129.3] | 0.04 [0.00, 0.10] |
| `ts-pa+schedule+cascade` | 82.0 [70.0, 92.0] | 29.5 [25.2, 34.1] | 30.6 [24.9, 36.5] | 0.00 |
| `ts-pa-k0.1+schedule+cascade` | 96.0 [90.0, 100.0] | 32.2 [28.2, 36.4] | 53.2 [47.9, 58.6] | 0.00 |
| `ts-pa-k0.25+schedule+cascade` | 92.0 [84.0, 98.0] | 38.8 [34.3, 43.3] | 59.4 [54.5, 64.6] | 0.04 [0.00, 0.10] |
| `ts-pa-k0.5+schedule+cascade` | 76.0 [64.0, 88.0] | 44.1 [39.0, 49.4] | 62.7 [56.1, 69.5] | 0.00 |
| `ts-pa-k1+schedule+cascade` | 40.0 [26.0, 54.0] | 39.4 [32.3, 46.5] | 68.2 [60.1, 75.9] | 0.08 [0.02, 0.16] |
| `ts-pa-k2+schedule+cascade` | 38.0 [24.0, 52.0] | 44.1 [36.4, 51.9] | 68.3 [57.2, 80.8] | 0.04 [0.00, 0.10] |

![Success rate over time, pending_surge](charts/feedback-cost-holdout-pending_surge.png)

### psp_latency_spike

psp-a answers ten times slower and times out more often for an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.85 [93.83, 93.87] | 93.35 [93.27, 93.43] | 12.86 [12.83, 12.89] | 0.98 [0.98, 0.99] | 2.0 | 2.4 [2.4, 2.4] | 36.2 [34.9, 37.4] | 77.5 [77.2, 77.7] | 0 |
| `ts-pa-k0.1+schedule` | 93.87 [93.85, 93.89] | 93.43 [93.35, 93.51] | 12.87 [12.84, 12.89] | 0.99 [0.99, 1.00] | 2.0 | 2.4 [2.4, 2.5] | 38.1 [36.8, 39.5] | 77.1 [76.8, 77.4] | 0 |
| `ts-pa-k0.25+schedule` | 93.88 [93.86, 93.90] | 93.47 [93.39, 93.55] | 12.86 [12.83, 12.89] | 0.99 [0.99, 1.00] | 2.0 | 2.5 [2.4, 2.5] | 37.3 [36.1, 38.6] | 77.2 [76.9, 77.4] | 0 |
| `ts-pa-k0.5+schedule` | 93.90 [93.88, 93.91] | 93.56 [93.48, 93.63] | 12.87 [12.85, 12.90] | 1.00 [0.99, 1.00] | 2.0 | 2.5 [2.4, 2.5] | 37.4 [36.0, 38.8] | 77.1 [76.8, 77.4] | 0 |
| `ts-pa-k1+schedule` | 93.91 [93.89, 93.93] | 93.64 [93.56, 93.72] | 12.87 [12.84, 12.90] | 1.00 [0.99, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.4, 2.5] | 38.3 [36.8, 39.7] | 76.9 [76.6, 77.2] | 0 |
| `ts-pa-k2+schedule` | 93.93 [93.91, 93.95] | 93.71 [93.63, 93.79] | 12.88 [12.85, 12.90] | 1.00 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 37.9 [36.7, 39.1] | 76.9 [76.7, 77.1] | 0 |
| `ts-pa+schedule+cascade` | 94.71 [94.69, 94.73] | 94.27 [94.19, 94.34] | 12.99 [12.96, 13.02] | 0.99 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.5] | 36.7 [35.6, 37.8] | 77.2 [77.0, 77.4] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 94.72 [94.70, 94.74] | 94.31 [94.25, 94.38] | 12.99 [12.96, 13.02] | 0.99 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.5] | 37.4 [36.3, 38.6] | 77.1 [76.9, 77.3] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 94.72 [94.70, 94.74] | 94.33 [94.25, 94.40] | 12.99 [12.96, 13.02] | 1.00 [0.99, 1.00] | 2.0 | 2.4 [2.4, 2.5] | 37.7 [36.7, 38.8] | 77.0 [76.8, 77.3] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 94.73 [94.71, 94.75] | 94.42 [94.34, 94.49] | 12.99 [12.96, 13.02] | 1.00 [0.99, 1.00] | 2.0 | 2.5 [2.4, 2.5] | 38.4 [36.9, 39.9] | 77.1 [76.8, 77.3] | 0 |
| `ts-pa-k1+schedule+cascade` | 94.74 [94.72, 94.76] | 94.46 [94.38, 94.53] | 12.99 [12.96, 13.02] | 1.00 [0.99, 1.00] | 2.0 [1.9, 2.1] | 2.5 [2.4, 2.5] | 38.5 [37.4, 39.6] | 77.1 [76.9, 77.3] | 0 |
| `ts-pa-k2+schedule+cascade` | 94.74 [94.72, 94.76] | 94.48 [94.41, 94.56] | 12.99 [12.96, 13.02] | 1.00 [0.99, 1.01] | 2.0 | 2.5 [2.5, 2.5] | 38.5 [37.2, 39.8] | 76.9 [76.7, 77.2] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 11.4 [10.1, 12.7] | 22.1 [19.6, 24.8] | 0.00 |
| `ts-pa-k0.1+schedule` | 100.0 | 13.8 [12.3, 15.2] | 22.0 [19.8, 24.3] | 0.00 |
| `ts-pa-k0.25+schedule` | 100.0 | 14.2 [12.2, 16.1] | 27.3 [24.2, 30.9] | 0.00 |
| `ts-pa-k0.5+schedule` | 98.0 [94.0, 100.0] | 17.7 [14.9, 20.8] | 31.3 [27.1, 36.0] | 0.00 |
| `ts-pa-k1+schedule` | 84.0 [74.0, 94.0] | 21.9 [17.8, 26.2] | 36.0 [31.5, 40.9] | 0.02 [0.00, 0.06] |
| `ts-pa-k2+schedule` | 74.0 [62.0, 86.0] | 24.3 [19.7, 29.0] | 39.7 [33.9, 46.5] | 0.00 |
| `ts-pa+schedule+cascade` | 100.0 | 11.5 [10.0, 13.1] | 27.3 [22.7, 32.4] | 0.00 |
| `ts-pa-k0.1+schedule+cascade` | 100.0 | 12.6 [11.1, 14.3] | 27.9 [24.7, 31.7] | 0.00 |
| `ts-pa-k0.25+schedule+cascade` | 100.0 | 13.7 [11.6, 16.0] | 27.6 [24.5, 30.8] | 0.02 [0.00, 0.06] |
| `ts-pa-k0.5+schedule+cascade` | 96.0 [90.0, 100.0] | 20.5 [16.8, 24.6] | 31.6 [27.3, 36.2] | 0.00 |
| `ts-pa-k1+schedule+cascade` | 94.0 [86.0, 100.0] | 21.4 [17.0, 26.0] | 31.8 [28.0, 35.8] | 0.02 [0.00, 0.06] |
| `ts-pa-k2+schedule+cascade` | 74.0 [62.0, 86.0] | 20.1 [15.8, 24.8] | 36.7 [30.8, 43.2] | 0.02 [0.00, 0.06] |

![Success rate over time, psp_latency_spike](charts/feedback-cost-holdout-psp_latency_spike.png)

### psp_partial_outage

psp-a fails 45% of UPI attempts for 70 minutes in the evening peak, with 5-minute ramps.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.84 [93.82, 93.86] | 93.12 [93.03, 93.21] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.1 [36.9, 39.4] | 76.8 [76.6, 77.1] | 0 |
| `ts-pa-k0.1+schedule` | 93.85 [93.83, 93.87] | 93.13 [93.05, 93.22] | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 39.3 [38.0, 40.7] | 76.6 [76.3, 76.9] | 0 |
| `ts-pa-k0.25+schedule` | 93.86 [93.84, 93.88] | 93.17 [93.07, 93.27] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.3 [37.1, 39.6] | 76.7 [76.5, 77.0] | 0 |
| `ts-pa-k0.5+schedule` | 93.87 [93.85, 93.89] | 93.11 [93.00, 93.21] | 12.87 [12.85, 12.90] | 1.01 [1.00, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 39.0 [37.3, 40.6] | 76.7 [76.4, 77.0] | 0 |
| `ts-pa-k1+schedule` | 93.87 [93.85, 93.89] | 93.00 [92.89, 93.12] | 12.87 [12.84, 12.90] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.9 [38.3, 41.5] | 76.6 [76.3, 76.9] | 0 |
| `ts-pa-k2+schedule` | 93.88 [93.86, 93.90] | 92.95 [92.81, 93.09] | 12.87 [12.84, 12.90] | 1.01 [1.01, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 38.8 [37.2, 40.3] | 76.6 [76.4, 76.9] | 0 |
| `ts-pa+schedule+cascade` | 94.74 [94.72, 94.75] | 94.75 [94.68, 94.82] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.5 [37.3, 39.8] | 76.8 [76.5, 77.0] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 94.74 [94.72, 94.76] | 94.72 [94.63, 94.81] | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.6 [2.5, 2.6] | 39.9 [38.5, 41.3] | 76.5 [76.3, 76.8] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 94.75 [94.73, 94.77] | 94.74 [94.65, 94.83] | 12.99 [12.97, 13.02] | 1.01 [1.01, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 40.2 [38.9, 41.4] | 76.5 [76.2, 76.8] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 94.75 [94.72, 94.77] | 94.70 [94.60, 94.79] | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 [1.9, 2.0] | 2.6 [2.5, 2.6] | 39.1 [37.6, 40.6] | 76.7 [76.4, 76.9] | 0 |
| `ts-pa-k1+schedule+cascade` | 94.75 [94.73, 94.77] | 94.73 [94.64, 94.81] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.01] | 2.0 [1.9, 2.1] | 2.5 [2.5, 2.5] | 39.1 [38.0, 40.1] | 76.8 [76.6, 77.0] | 0 |
| `ts-pa-k2+schedule+cascade` | 94.75 [94.73, 94.77] | 94.73 [94.65, 94.81] | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 | 2.6 [2.5, 2.6] | 39.8 [38.5, 41.0] | 76.6 [76.3, 76.8] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 8.9 [7.7, 10.2] | 20.0 [17.0, 23.0] | 0.00 |
| `ts-pa-k0.1+schedule` | 96.0 [90.0, 100.0] | 9.2 [8.2, 10.4] | 10.0 [7.3, 12.6] | 0.02 [0.00, 0.06] |
| `ts-pa-k0.25+schedule` | 100.0 | 9.4 [8.3, 10.6] | 9.8 [7.1, 12.6] | 0.00 |
| `ts-pa-k0.5+schedule` | 100.0 | 10.4 [8.8, 12.1] | 9.9 [7.5, 12.6] | 0.00 |
| `ts-pa-k1+schedule` | 96.0 [90.0, 100.0] | 8.9 [7.3, 10.6] | 6.5 [4.7, 8.8] | 0.00 |
| `ts-pa-k2+schedule` | 96.0 [90.0, 100.0] | 11.6 [9.1, 14.8] | 7.3 [5.1, 9.8] | 0.00 |
| `ts-pa+schedule+cascade` | 98.0 [94.0, 100.0] | 12.5 [10.4, 14.9] | 17.6 [14.9, 20.3] | 0.00 |
| `ts-pa-k0.1+schedule+cascade` | 100.0 | 10.7 [9.1, 12.5] | 14.4 [11.4, 17.4] | 0.00 |
| `ts-pa-k0.25+schedule+cascade` | 98.0 [94.0, 100.0] | 10.2 [8.8, 11.8] | 13.3 [8.2, 20.4] | 0.00 |
| `ts-pa-k0.5+schedule+cascade` | 98.0 [94.0, 100.0] | 9.3 [8.0, 10.9] | 8.9 [6.4, 12.0] | 0.00 |
| `ts-pa-k1+schedule+cascade` | 100.0 | 9.8 [8.4, 11.2] | 6.8 [4.9, 8.9] | 0.02 [0.00, 0.06] |
| `ts-pa-k2+schedule+cascade` | 96.0 [90.0, 100.0] | 9.4 [7.6, 11.6] | 9.0 [6.4, 12.3] | 0.02 [0.00, 0.06] |

![Success rate over time, psp_partial_outage](charts/feedback-cost-holdout-psp_partial_outage.png)

### quiet_day

No incidents: a weekend-shaped day (later morning, heavier evening), for measuring false alarms.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.89 [93.87, 93.91] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.8 [37.5, 40.2] | 76.8 [76.6, 77.1] | 0 |
| `ts-pa-k0.1+schedule` | 93.90 [93.88, 93.92] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 2.0 [1.9, 2.0] | 2.5 [2.5, 2.6] | 38.9 [37.4, 40.3] | 76.7 [76.4, 77.0] | 0 |
| `ts-pa-k0.25+schedule` | 93.91 [93.89, 93.93] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 39.3 [37.9, 40.7] | 76.7 [76.4, 76.9] | 0 |
| `ts-pa-k0.5+schedule` | 93.92 [93.90, 93.93] | — | 12.88 [12.85, 12.91] | 1.01 [1.00, 1.02] | 2.0 [1.9, 2.0] | 2.5 [2.5, 2.6] | 38.9 [37.5, 40.3] | 76.7 [76.4, 76.9] | 0 |
| `ts-pa-k1+schedule` | 93.93 [93.91, 93.95] | — | 12.87 [12.84, 12.90] | 1.01 [1.01, 1.02] | 2.0 [1.9, 2.1] | 2.5 [2.5, 2.6] | 39.3 [37.8, 40.8] | 76.7 [76.4, 76.9] | 0 |
| `ts-pa-k2+schedule` | 93.94 [93.92, 93.97] | — | 12.88 [12.85, 12.91] | 1.01 [1.00, 1.01] | 2.0 [1.9, 2.0] | 2.5 [2.5, 2.6] | 37.9 [36.6, 39.1] | 76.7 [76.5, 77.0] | 0 |
| `ts-pa+schedule+cascade` | 94.74 [94.71, 94.76] | — | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.6 [37.3, 39.8] | 76.9 [76.6, 77.1] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 94.75 [94.73, 94.77] | — | 13.00 [12.97, 13.03] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.8 [38.6, 41.1] | 76.7 [76.5, 77.0] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 94.75 [94.73, 94.77] | — | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 39.6 [38.2, 41.0] | 76.6 [76.3, 76.8] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 94.76 [94.74, 94.78] | — | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.5 [38.0, 41.0] | 76.7 [76.4, 77.0] | 0 |
| `ts-pa-k1+schedule+cascade` | 94.76 [94.74, 94.78] | — | 13.00 [12.97, 13.02] | 1.01 [1.00, 1.01] | 2.0 [1.9, 2.0] | 2.5 [2.5, 2.6] | 38.6 [37.2, 40.1] | 76.7 [76.5, 77.0] | 0 |
| `ts-pa-k2+schedule+cascade` | 94.76 [94.74, 94.78] | — | 13.00 [12.97, 13.03] | 1.01 [1.00, 1.02] | 2.0 [1.9, 2.0] | 2.5 [2.5, 2.6] | 38.9 [37.5, 40.4] | 76.8 [76.5, 77.0] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | — | — | — | 0.00 |
| `ts-pa-k0.1+schedule` | — | — | — | 0.00 |
| `ts-pa-k0.25+schedule` | — | — | — | 0.02 [0.00, 0.06] |
| `ts-pa-k0.5+schedule` | — | — | — | 0.00 |
| `ts-pa-k1+schedule` | — | — | — | 0.00 |
| `ts-pa-k2+schedule` | — | — | — | 0.00 |
| `ts-pa+schedule+cascade` | — | — | — | 0.00 |
| `ts-pa-k0.1+schedule+cascade` | — | — | — | 0.00 |
| `ts-pa-k0.25+schedule+cascade` | — | — | — | 0.00 |
| `ts-pa-k0.5+schedule+cascade` | — | — | — | 0.02 [0.00, 0.06] |
| `ts-pa-k1+schedule+cascade` | — | — | — | 0.02 [0.00, 0.06] |
| `ts-pa-k2+schedule+cascade` | — | — | — | 0.00 |

![Success rate over time, quiet_day](charts/feedback-cost-holdout-quiet_day.png)

### slow_drift

psp-d degrades slowly over four hours to +18% technical declines and +3% pending, then recovers.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.80 [93.79, 93.82] | 93.63 [93.59, 93.67] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.8 [37.4, 40.1] | 76.8 [76.5, 77.0] | 0 |
| `ts-pa-k0.1+schedule` | 93.81 [93.79, 93.83] | 93.62 [93.58, 93.66] | 12.86 [12.83, 12.88] | 1.01 [1.00, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 39.2 [37.9, 40.6] | 76.6 [76.3, 76.8] | 0 |
| `ts-pa-k0.25+schedule` | 93.82 [93.80, 93.84] | 93.63 [93.59, 93.67] | 12.85 [12.82, 12.88] | 1.01 [1.00, 1.01] | 2.0 [1.9, 2.0] | 2.5 [2.5, 2.6] | 38.6 [37.2, 39.9] | 76.9 [76.6, 77.2] | 0 |
| `ts-pa-k0.5+schedule` | 93.82 [93.80, 93.84] | 93.60 [93.57, 93.64] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.7 [37.3, 40.0] | 76.7 [76.5, 77.0] | 0 |
| `ts-pa-k1+schedule` | 93.82 [93.80, 93.84] | 93.59 [93.55, 93.63] | 12.86 [12.84, 12.89] | 1.01 [1.00, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 39.4 [37.9, 40.9] | 76.7 [76.4, 77.0] | 0 |
| `ts-pa-k2+schedule` | 93.82 [93.80, 93.84] | 93.58 [93.53, 93.62] | 12.86 [12.83, 12.89] | 1.01 [1.01, 1.02] | 2.0 [1.9, 2.0] | 2.6 [2.5, 2.6] | 39.3 [38.0, 40.7] | 76.7 [76.4, 77.0] | 0 |
| `ts-pa+schedule+cascade` | 94.72 [94.71, 94.74] | 94.70 [94.67, 94.73] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.2 [37.0, 39.4] | 76.8 [76.5, 77.0] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 94.73 [94.71, 94.75] | 94.69 [94.65, 94.72] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.01] | 2.0 [1.9, 2.1] | 2.5 [2.5, 2.6] | 38.8 [37.5, 40.1] | 76.8 [76.6, 77.0] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 94.73 [94.71, 94.75] | 94.71 [94.67, 94.74] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.02] | 2.0 | 2.5 [2.5, 2.6] | 38.8 [37.5, 40.0] | 76.7 [76.5, 77.0] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 94.73 [94.71, 94.75] | 94.70 [94.67, 94.73] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.8 [37.3, 40.3] | 76.7 [76.4, 77.0] | 0 |
| `ts-pa-k1+schedule+cascade` | 94.73 [94.71, 94.75] | 94.69 [94.66, 94.73] | 13.00 [12.97, 13.03] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.9 [37.7, 40.1] | 76.6 [76.4, 76.9] | 0 |
| `ts-pa-k2+schedule+cascade` | 94.73 [94.72, 94.75] | 94.69 [94.65, 94.72] | 12.99 [12.96, 13.02] | 1.01 [1.01, 1.02] | 2.0 [1.9, 2.0] | 2.6 [2.5, 2.6] | 39.6 [38.1, 41.2] | 76.6 [76.4, 76.9] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 75.8 [71.5, 80.4] | 18.7 [15.9, 21.7] | 0.00 |
| `ts-pa-k0.1+schedule` | 100.0 | 64.9 [60.4, 69.5] | 22.4 [18.7, 26.6] | 0.00 |
| `ts-pa-k0.25+schedule` | 100.0 | 70.7 [65.4, 76.0] | 17.7 [14.7, 21.0] | 0.00 |
| `ts-pa-k0.5+schedule` | 100.0 | 66.3 [61.7, 71.0] | 20.9 [17.5, 24.5] | 0.00 |
| `ts-pa-k1+schedule` | 100.0 | 62.8 [56.6, 69.3] | 20.7 [17.4, 24.5] | 0.00 |
| `ts-pa-k2+schedule` | 100.0 | 60.2 [55.0, 66.0] | 25.5 [20.8, 30.4] | 0.04 [0.00, 0.10] |
| `ts-pa+schedule+cascade` | 100.0 | 66.8 [61.9, 72.1] | 19.8 [15.4, 25.4] | 0.00 |
| `ts-pa-k0.1+schedule+cascade` | 100.0 | 69.3 [64.8, 73.9] | 17.4 [14.8, 20.1] | 0.00 |
| `ts-pa-k0.25+schedule+cascade` | 100.0 | 65.0 [60.4, 69.6] | 24.3 [20.2, 28.7] | 0.00 |
| `ts-pa-k0.5+schedule+cascade` | 100.0 | 63.9 [59.7, 68.3] | 25.2 [21.0, 29.9] | 0.00 |
| `ts-pa-k1+schedule+cascade` | 100.0 | 61.1 [56.0, 66.3] | 22.8 [19.1, 26.8] | 0.00 |
| `ts-pa-k2+schedule+cascade` | 100.0 | 59.7 [52.5, 67.8] | 23.2 [17.0, 30.8] | 0.06 [0.00, 0.14] |

![Success rate over time, slow_drift](charts/feedback-cost-holdout-slow_drift.png)

### upi_2025_03_replay

Approximate replay of the March 2025 UPI disruption: UPI success near 50-60% for about an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 91.46 [91.44, 91.48] | 59.06 [58.90, 59.21] | 12.70 [12.67, 12.73] | 0.92 [0.91, 0.92] | 2.1 [2.0, 2.1] | 2.0 [2.0, 2.1] | 30.6 [29.7, 31.5] | 79.4 [79.2, 79.6] | 0 |
| `ts-pa-k0.1+schedule` | 91.47 [91.45, 91.50] | 59.15 [58.97, 59.33] | 12.71 [12.68, 12.74] | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.0, 2.1] | 31.7 [30.8, 32.6] | 79.1 [78.9, 79.3] | 0 |
| `ts-pa-k0.25+schedule` | 91.47 [91.45, 91.49] | 59.04 [58.88, 59.21] | 12.70 [12.67, 12.73] | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.0, 2.1] | 31.0 [30.2, 31.8] | 79.2 [79.0, 79.4] | 0 |
| `ts-pa-k0.5+schedule` | 91.49 [91.47, 91.51] | 59.11 [58.93, 59.30] | 12.71 [12.69, 12.74] | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.0, 2.1] | 31.2 [30.2, 32.1] | 79.2 [79.0, 79.4] | 0 |
| `ts-pa-k1+schedule` | 91.49 [91.46, 91.51] | 59.11 [58.93, 59.30] | 12.71 [12.68, 12.74] | 0.92 [0.92, 0.93] | 2.1 [2.0, 2.2] | 2.1 [2.0, 2.1] | 30.8 [29.8, 31.7] | 79.2 [79.0, 79.5] | 0 |
| `ts-pa-k2+schedule` | 91.50 [91.48, 91.53] | 59.17 [59.00, 59.34] | 12.71 [12.68, 12.74] | 0.92 [0.92, 0.93] | 2.1 [2.0, 2.2] | 2.1 [2.0, 2.1] | 31.2 [30.4, 31.9] | 79.1 [78.9, 79.3] | 0 |
| `ts-pa+schedule+cascade` | 93.31 [93.29, 93.34] | 74.38 [74.24, 74.52] | 12.90 [12.87, 12.92] | 0.91 [0.91, 0.91] | 2.3 [2.2, 2.4] | 2.0 [2.0, 2.0] | 30.0 [29.3, 30.7] | 79.6 [79.4, 79.7] | 0 |
| `ts-pa-k0.1+schedule+cascade` | 93.31 [93.29, 93.33] | 74.29 [74.16, 74.43] | 12.89 [12.87, 12.92] | 0.91 [0.91, 0.92] | 2.1 [2.1, 2.2] | 2.0 [2.0, 2.0] | 30.7 [30.0, 31.4] | 79.4 [79.2, 79.6] | 0 |
| `ts-pa-k0.25+schedule+cascade` | 93.32 [93.29, 93.34] | 74.30 [74.15, 74.45] | 12.90 [12.87, 12.93] | 0.91 [0.91, 0.92] | 2.2 [2.1, 2.3] | 2.0 [2.0, 2.0] | 30.6 [29.7, 31.5] | 79.5 [79.3, 79.7] | 0 |
| `ts-pa-k0.5+schedule+cascade` | 93.32 [93.29, 93.34] | 74.33 [74.17, 74.50] | 12.89 [12.86, 12.93] | 0.91 [0.90, 0.91] | 2.2 [2.1, 2.3] | 2.0 [2.0, 2.0] | 29.7 [29.0, 30.5] | 79.7 [79.5, 79.9] | 0 |
| `ts-pa-k1+schedule+cascade` | 93.33 [93.31, 93.36] | 74.40 [74.25, 74.55] | 12.90 [12.87, 12.93] | 0.91 [0.90, 0.91] | 2.2 [2.1, 2.4] | 2.0 [2.0, 2.0] | 30.0 [29.3, 30.8] | 79.7 [79.5, 79.9] | 0 |
| `ts-pa-k2+schedule+cascade` | 93.32 [93.30, 93.34] | 74.33 [74.20, 74.47] | 12.90 [12.87, 12.93] | 0.91 [0.90, 0.91] | 2.1 [2.0, 2.2] | 2.0 [2.0, 2.0] | 30.2 [29.5, 31.0] | 79.7 [79.5, 79.9] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 5.6 [5.4, 5.8] | 180.4 [180.2, 180.5] | 0.02 [0.00, 0.06] |
| `ts-pa-k0.1+schedule` | 100.0 | 5.7 [5.5, 5.9] | 180.5 | 0.00 |
| `ts-pa-k0.25+schedule` | 100.0 | 5.5 [5.3, 5.7] | 180.5 | 0.00 |
| `ts-pa-k0.5+schedule` | 100.0 | 5.4 [5.1, 5.6] | 180.5 | 0.06 [0.00, 0.16] |
| `ts-pa-k1+schedule` | 100.0 | 5.4 [5.2, 5.7] | 180.5 | 0.02 [0.00, 0.06] |
| `ts-pa-k2+schedule` | 100.0 | 4.9 [4.7, 5.1] | 180.5 | 0.04 [0.00, 0.10] |
| `ts-pa+schedule+cascade` | 100.0 | 5.2 [5.0, 5.4] | 180.3 [180.0, 180.5] | 0.00 |
| `ts-pa-k0.1+schedule+cascade` | 100.0 | 5.3 [5.1, 5.5] | 180.5 | 0.00 |
| `ts-pa-k0.25+schedule+cascade` | 100.0 | 5.1 [5.0, 5.3] | 180.5 | 0.00 |
| `ts-pa-k0.5+schedule+cascade` | 100.0 | 5.2 [5.0, 5.3] | 180.5 | 0.02 [0.00, 0.06] |
| `ts-pa-k1+schedule+cascade` | 100.0 | 4.8 [4.6, 5.0] | 180.5 | 0.04 [0.00, 0.10] |
| `ts-pa-k2+schedule+cascade` | 100.0 | 4.7 [4.5, 4.8] | 180.5 | 0.04 [0.00, 0.10] |

![Success rate over time, upi_2025_03_replay](charts/feedback-cost-holdout-upi_2025_03_replay.png)

<!-- END GENERATED feedback-cost-holdout -->

<!-- BEGIN GENERATED ope-holdout -->
## Off-policy evaluation with pending outcomes on holdout scenarios

Generated by `scripts\experiments.cmd --set holdout --policies ts+schedule,static+schedule,wrr+schedule --seeds 50 --report ope --intents 100000 --ope-log ts+schedule`. Set **holdout**, 9 scenarios, seeds 1–50, 99,098–123,154 intents per run. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice with identical results hashes (R6).

Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every 10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a budget-matched comparison; marked †). One attempt per intent: no cascade.

Metrics: **success** = intents that eventually moved money (ground truth, pending included) / intents. **Incident-window success** = the same over intents that arrived while an incident was active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one bank received in one second. **Resolution** = time from attempt creation until the router learned the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run.

Outage detection (DESIGN §8.5): every run has a CUSUM detector per PSP and per (PSP, payer bank) on the technical-failure signal (technical declines and timeouts count as failures, successes as not, pending attempts when resolved), with the frozen configuration from `config/detector.yaml` (δ = 0.02, h₁ = 12, h₂ = 24, h_r = 3, cool-down 5 min, ρ = 0.05; thresholds tuned on train scenarios only). It routes only in `-elim` policies and watches as a shadow everywhere else. **Detected** = detectable incidents (those that change failures) with a target key (the incident's (PSP, bank) paths, and its PSPs when it covers every bank) unhealthy before the incident ends. **Detection delay** = incident start to the first unhealthy target key, over detected incidents. **Recovery** = incident end until every target key is healthy again. **False alarms / day** = keys turning unhealthy outside every incident targeting them (plus 30 min after its end), per simulated day; on `quiet_day` every alarm is false.

### All scenarios pooled

Per seed, the plain average over scenarios; CI over seeds. Detection is pooled over incidents (detected %, delay) and simulated days (false alarms) of all scenarios.

| Policy | Success % | Incident-window success % | NPCI violations | Detected % | Detection delay (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.22] | 0 | 99.0 [98.0, 99.8] | 22.6 [21.6, 23.6] | 0.45 [0.45, 0.46] |
| `static+schedule` | 93.19 [93.17, 93.21] | 84.89 [84.83, 84.96] | 0 | 37.5 | 3.4 [3.2, 3.5] | 0.11 [0.11, 0.12] |
| `wrr+schedule` | 93.19 [93.17, 93.21] | 82.11 [82.05, 82.17] | 0 | 100.0 | 15.1 [14.6, 15.7] | 0.45 [0.44, 0.45] |

### Off-policy evaluation with pending outcomes (H4)

Off-policy evaluation (DESIGN §9): `ts+schedule` runs online and logs every decision with its propensity and what the router later learned (PSP response, then webhook or status check, with times). Each target is estimated from that log alone and compared with its own online run on the same (scenario, seed): arrivals are identical, so the window's intents are the same. **Targets**: `static+schedule`, `wrr+schedule`, and `ts+schedule` itself on-policy (every weight 1, and its truth is the logging run itself, same intents and outcomes: its errors come from censoring alone; off-policy targets also carry the Bernoulli noise of a separate online run and the importance weights' variance). **Windows**: each incident's [start, end) over the intents it covers, and each whole hour with no incident active nor ended in the previous 30 min (*normal*); windows ending later than 1 h before arrivals stop are left out. **Cutoff**: the window is estimated from a log snapshot taken 1 min, 10 min or 1 h after it ends; a row whose outcome was not learned by then is *pending at cutoff*. **Truth**: the target run's eventual success rate (ground truth, pending included) over the same intents.

Estimators: DM (outcome model per (PSP, method, payer bank) on the window's rows, shrunk to (PSP, method), PSP and the window mean with 10 pseudo-rows), IPS, SNIPS and DR (DM + importance-weighted residuals). Treatments of pending rows: **drop** (naive A: rows and their contexts removed), **as-failure** (naive B: reward 0), **aware** (IPS/SNIPS weight observed rows by 1 / P(observed by the cutoff | PSP, bank, pending/timeout, outcome); DM imputes q(a) for pending rows; DR uses both). The censoring model is the router's resolution life table (DESIGN §8.2 defaults) learned from the log only; observe probabilities are floored at 0.05. Everything was fixed before any run. **Bias** = mean of (estimate − truth) in percentage points; **RMSE** = √(mean squared error); each pooled over a seed's scenarios and windows of a type, then 95% bootstrap CI over seeds.

#### Rows pending at the cutoff

Mean over seeds of the per-seed mean over windows; 95% bootstrap CI over seeds.

| Window | Windows per seed | Rows per window | Pending at 1 min % | Pending at 10 min % | Pending at 1 h % |
| --- | ---: | ---: | ---: | ---: | ---: |
| normal | 182.0 | 3860 [3856, 3863] | 0.34 [0.33, 0.35] | 0.23 [0.23, 0.24] | 0.10 [0.09, 0.10] |
| incident | 9.0 | 16013 [15995, 16030] | 0.50 [0.48, 0.51] | 0.36 [0.35, 0.37] | 0.16 [0.16, 0.17] |

#### H4: target `static+schedule`, all scenarios pooled

| Estimator (Bias (pts)) | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-drop` | -0.34 [-0.46, -0.23] | -0.40 [-0.52, -0.28] | -0.44 [-0.57, -0.32] | -0.38 [-0.49, -0.26] | -0.40 [-0.51, -0.29] | -0.43 [-0.54, -0.32] |
| `dm-as-failure` | -0.74 [-0.86, -0.61] | -0.64 [-0.77, -0.52] | -0.55 [-0.67, -0.42] | -0.74 [-0.85, -0.63] | -0.66 [-0.77, -0.56] | -0.55 [-0.66, -0.44] |
| `dm-aware` | -0.51 [-0.63, -0.40] | -0.51 [-0.63, -0.38] | -0.49 [-0.62, -0.37] | -0.48 [-0.59, -0.37] | -0.48 [-0.59, -0.37] | -0.47 [-0.59, -0.36] |
| `ips-drop` | +9.80 [+8.63, +10.94] | +9.77 [+8.59, +10.90] | +9.73 [+8.58, +10.89] | +11.77 [+11.30, +12.26] | +11.74 [+11.27, +12.22] | +11.70 [+11.22, +12.18] |
| `ips-as-failure` | +9.45 [+8.30, +10.58] | +9.53 [+8.36, +10.67] | +9.63 [+8.44, +10.77] | +11.35 [+10.88, +11.82] | +11.43 [+10.97, +11.91] | +11.56 [+11.10, +12.04] |
| `ips-aware` | +9.56 [+8.40, +10.73] | +9.59 [+8.41, +10.74] | +9.64 [+8.47, +10.81] | +11.62 [+11.15, +12.10] | +11.60 [+11.14, +12.09] | +11.61 [+11.14, +12.09] |
| `snips-drop` | +0.04 [-0.28, +0.34] | -0.04 [-0.36, +0.28] | -0.08 [-0.40, +0.24] | +0.08 [-0.07, +0.24] | +0.05 [-0.10, +0.21] | +0.02 [-0.13, +0.18] |
| `snips-as-failure` | -0.34 [-0.66, -0.04] | -0.27 [-0.59, +0.04] | -0.18 [-0.51, +0.12] | -0.28 [-0.43, -0.13] | -0.20 [-0.35, -0.05] | -0.09 [-0.24, +0.06] |
| `snips-aware` | -0.01 [-0.32, +0.29] | -0.07 [-0.40, +0.24] | -0.09 [-0.42, +0.22] | +0.02 [-0.13, +0.17] | +0.00 [-0.15, +0.16] | +0.01 [-0.15, +0.16] |
| `dr-drop` | +0.05 [-0.31, +0.39] | -0.03 [-0.41, +0.31] | -0.07 [-0.44, +0.27] | +0.18 [+0.03, +0.35] | +0.16 [-0.01, +0.32] | +0.12 [-0.04, +0.29] |
| `dr-as-failure` | -0.32 [-0.67, +0.01] | -0.26 [-0.62, +0.07] | -0.18 [-0.54, +0.17] | -0.18 [-0.33, -0.03] | -0.10 [-0.25, +0.06] | +0.01 [-0.14, +0.18] |
| `dr-aware` | +0.00 [-0.35, +0.34] | -0.06 [-0.43, +0.28] | -0.08 [-0.45, +0.27] | +0.13 [-0.03, +0.29] | +0.11 [-0.05, +0.27] | +0.11 [-0.05, +0.27] |

| Estimator (RMSE (pts)) | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-drop` | 2.26 [1.94, 2.57] | 2.29 [1.96, 2.61] | 2.30 [1.97, 2.62] | 1.20 [1.07, 1.34] | 1.21 [1.08, 1.34] | 1.23 [1.10, 1.36] |
| `dm-as-failure` | 2.43 [2.09, 2.76] | 2.37 [2.04, 2.70] | 2.32 [2.00, 2.66] | 1.37 [1.23, 1.51] | 1.32 [1.19, 1.46] | 1.28 [1.15, 1.41] |
| `dm-aware` | 2.30 [1.97, 2.61] | 2.32 [1.98, 2.65] | 2.31 [1.97, 2.63] | 1.23 [1.10, 1.36] | 1.23 [1.10, 1.36] | 1.24 [1.11, 1.37] |
| `ips-drop` | 24.29 [21.65, 27.05] | 24.28 [21.60, 26.97] | 24.24 [21.62, 27.03] | 14.15 [13.59, 14.79] | 14.13 [13.56, 14.77] | 14.09 [13.52, 14.73] |
| `ips-as-failure` | 24.09 [21.38, 26.93] | 24.14 [21.41, 26.89] | 24.18 [21.51, 27.02] | 13.85 [13.30, 14.50] | 13.91 [13.33, 14.57] | 13.99 [13.42, 14.64] |
| `ips-aware` | 24.14 [21.49, 26.88] | 24.17 [21.55, 26.96] | 24.19 [21.55, 27.02] | 14.03 [13.47, 14.68] | 14.02 [13.46, 14.68] | 14.02 [13.46, 14.66] |
| `snips-drop` | 5.54 [4.36, 6.64] | 5.63 [4.47, 6.72] | 5.62 [4.47, 6.69] | 1.62 [1.45, 1.80] | 1.62 [1.44, 1.79] | 1.62 [1.44, 1.80] |
| `snips-as-failure` | 5.66 [4.53, 6.71] | 5.65 [4.52, 6.71] | 5.63 [4.51, 6.72] | 1.62 [1.45, 1.80] | 1.61 [1.44, 1.78] | 1.61 [1.43, 1.78] |
| `snips-aware` | 5.54 [4.37, 6.64] | 5.63 [4.50, 6.72] | 5.63 [4.46, 6.70] | 1.62 [1.45, 1.80] | 1.62 [1.44, 1.79] | 1.62 [1.45, 1.79] |
| `dr-drop` | 5.72 [4.39, 6.95] | 5.83 [4.53, 7.02] | 5.82 [4.55, 7.06] | 1.72 [1.54, 1.90] | 1.71 [1.53, 1.89] | 1.70 [1.52, 1.89] |
| `dr-as-failure` | 5.79 [4.54, 6.96] | 5.84 [4.58, 7.02] | 5.82 [4.54, 7.03] | 1.69 [1.51, 1.87] | 1.68 [1.50, 1.85] | 1.68 [1.51, 1.87] |
| `dr-aware` | 5.68 [4.39, 6.91] | 5.83 [4.55, 7.06] | 5.81 [4.56, 7.01] | 1.71 [1.52, 1.90] | 1.70 [1.53, 1.89] | 1.70 [1.52, 1.89] |

Paired difference in mean absolute error, censoring-aware minus naive, per seed (pts; negative means the censoring-aware estimator is closer to the truth); 95% bootstrap CI over seeds.

| Estimator | vs | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-aware` | drop | +0.04 [+0.02, +0.05] | +0.02 [+0.02, +0.03] | +0.01 [+0.01, +0.02] | +0.04 [+0.03, +0.05] | +0.03 [+0.02, +0.04] | +0.02 [+0.01, +0.02] |
| `dm-aware` | as-failure | -0.11 [-0.13, -0.09] | -0.06 [-0.07, -0.05] | -0.02 [-0.03, -0.02] | -0.12 [-0.15, -0.09] | -0.08 [-0.10, -0.06] | -0.04 [-0.05, -0.03] |
| `ips-aware` | drop | -0.17 [-0.18, -0.15] | -0.13 [-0.14, -0.12] | -0.06 [-0.07, -0.06] | -0.15 [-0.17, -0.13] | -0.14 [-0.15, -0.13] | -0.09 [-0.09, -0.08] |
| `ips-aware` | as-failure | +0.09 [+0.09, +0.10] | +0.05 [+0.05, +0.06] | +0.01 [+0.01, +0.01] | +0.24 [+0.21, +0.27] | +0.15 [+0.14, +0.16] | +0.04 [+0.04, +0.05] |
| `snips-aware` | drop | -0.00 [-0.01, +0.00] | +0.00 [-0.00, +0.00] | -0.00 [-0.00, +0.00] | -0.00 [-0.01, +0.01] | -0.00 [-0.01, +0.01] | -0.00 [-0.00, +0.00] |
| `snips-aware` | as-failure | -0.03 [-0.09, +0.02] | -0.00 [-0.03, +0.02] | -0.00 [-0.02, +0.01] | +0.00 [-0.03, +0.03] | +0.01 [-0.02, +0.03] | +0.01 [-0.00, +0.03] |
| `dr-aware` | drop | -0.01 [-0.03, -0.00] | -0.00 [-0.01, +0.00] | -0.00 [-0.00, +0.00] | -0.01 [-0.02, +0.01] | -0.00 [-0.01, +0.00] | -0.00 [-0.00, +0.00] |
| `dr-aware` | as-failure | -0.02 [-0.10, +0.04] | +0.01 [-0.02, +0.03] | -0.00 [-0.02, +0.01] | +0.02 [-0.01, +0.06] | +0.02 [-0.01, +0.04] | +0.02 [+0.00, +0.03] |

![Bias by cutoff, static+schedule, normal windows](charts/ope-holdout-ope-bias-static-schedule-normal.png)

![Bias by cutoff, static+schedule, incident windows](charts/ope-holdout-ope-bias-static-schedule-incident.png)

#### H4: target `wrr+schedule`, all scenarios pooled

| Estimator (Bias (pts)) | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-drop` | -0.36 [-0.41, -0.31] | -0.40 [-0.45, -0.34] | -0.44 [-0.49, -0.39] | +0.06 [-0.02, +0.13] | +0.02 [-0.06, +0.09] | -0.05 [-0.13, +0.03] |
| `dm-as-failure` | -0.71 [-0.77, -0.66] | -0.63 [-0.69, -0.58] | -0.54 [-0.59, -0.48] | -0.43 [-0.51, -0.36] | -0.35 [-0.43, -0.27] | -0.23 [-0.31, -0.16] |
| `dm-aware` | -0.51 [-0.56, -0.46] | -0.50 [-0.56, -0.45] | -0.48 [-0.54, -0.43] | -0.08 [-0.16, -0.00] | -0.09 [-0.16, -0.01] | -0.10 [-0.17, -0.02] |
| `ips-drop` | +8.65 [+8.10, +9.18] | +8.62 [+8.07, +9.16] | +8.59 [+8.06, +9.13] | +9.21 [+8.92, +9.50] | +9.20 [+8.93, +9.49] | +9.18 [+8.90, +9.48] |
| `ips-as-failure` | +8.30 [+7.76, +8.85] | +8.38 [+7.83, +8.93] | +8.49 [+7.95, +9.04] | +8.81 [+8.53, +9.09] | +8.91 [+8.62, +9.19] | +9.05 [+8.76, +9.33] |
| `ips-aware` | +8.40 [+7.86, +8.94] | +8.44 [+7.88, +8.99] | +8.51 [+7.96, +9.05] | +9.06 [+8.78, +9.35] | +9.07 [+8.79, +9.36] | +9.09 [+8.81, +9.38] |
| `snips-drop` | -0.01 [-0.16, +0.14] | -0.05 [-0.21, +0.10] | -0.09 [-0.25, +0.06] | +0.23 [+0.09, +0.37] | +0.13 [-0.01, +0.26] | -0.01 [-0.15, +0.14] |
| `snips-as-failure` | -0.36 [-0.52, -0.21] | -0.29 [-0.45, -0.14] | -0.19 [-0.35, -0.03] | -0.46 [-0.60, -0.31] | -0.37 [-0.51, -0.23] | -0.24 [-0.38, -0.10] |
| `snips-aware` | -0.06 [-0.22, +0.09] | -0.08 [-0.24, +0.07] | -0.10 [-0.26, +0.06] | +0.05 [-0.09, +0.20] | -0.01 [-0.15, +0.12] | -0.05 [-0.19, +0.09] |
| `dr-drop` | +0.08 [-0.07, +0.23] | +0.04 [-0.12, +0.19] | +0.00 [-0.15, +0.15] | +0.37 [+0.23, +0.50] | +0.28 [+0.15, +0.41] | +0.17 [+0.04, +0.31] |
| `dr-as-failure` | -0.27 [-0.43, -0.12] | -0.20 [-0.36, -0.05] | -0.10 [-0.26, +0.05] | -0.25 [-0.38, -0.11] | -0.15 [-0.29, -0.02] | -0.03 [-0.16, +0.11] |
| `dr-aware` | +0.04 [-0.12, +0.18] | +0.01 [-0.15, +0.16] | -0.01 [-0.16, +0.14] | +0.22 [+0.08, +0.35] | +0.16 [+0.04, +0.30] | +0.14 [+0.01, +0.28] |

| Estimator (RMSE (pts)) | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-drop` | 1.02 [0.93, 1.12] | 1.04 [0.94, 1.13] | 1.06 [0.96, 1.15] | 1.24 [1.16, 1.32] | 1.22 [1.14, 1.30] | 1.20 [1.13, 1.28] |
| `dm-as-failure` | 1.23 [1.14, 1.33] | 1.17 [1.07, 1.27] | 1.11 [1.01, 1.21] | 1.33 [1.24, 1.41] | 1.28 [1.19, 1.36] | 1.23 [1.14, 1.31] |
| `dm-aware` | 1.09 [0.99, 1.19] | 1.08 [0.99, 1.18] | 1.08 [0.98, 1.17] | 1.20 [1.12, 1.28] | 1.20 [1.12, 1.27] | 1.20 [1.12, 1.27] |
| `ips-drop` | 13.62 [12.92, 14.41] | 13.58 [12.86, 14.36] | 13.56 [12.85, 14.32] | 9.95 [9.68, 10.23] | 9.94 [9.67, 10.22] | 9.92 [9.65, 10.20] |
| `ips-as-failure` | 13.38 [12.65, 14.15] | 13.42 [12.70, 14.19] | 13.49 [12.78, 14.27] | 9.62 [9.35, 9.89] | 9.70 [9.43, 9.97] | 9.81 [9.53, 10.08] |
| `ips-aware` | 13.45 [12.74, 14.24] | 13.46 [12.74, 14.22] | 13.50 [12.78, 14.26] | 9.82 [9.54, 10.09] | 9.83 [9.55, 10.10] | 9.84 [9.56, 10.12] |
| `snips-drop` | 2.54 [2.21, 2.86] | 2.54 [2.21, 2.88] | 2.54 [2.21, 2.87] | 1.55 [1.40, 1.69] | 1.43 [1.29, 1.57] | 1.38 [1.25, 1.50] |
| `snips-as-failure` | 2.64 [2.31, 2.97] | 2.60 [2.27, 2.93] | 2.55 [2.22, 2.90] | 1.48 [1.34, 1.62] | 1.44 [1.30, 1.57] | 1.40 [1.27, 1.53] |
| `snips-aware` | 2.54 [2.21, 2.88] | 2.54 [2.21, 2.88] | 2.54 [2.20, 2.87] | 1.46 [1.32, 1.59] | 1.39 [1.26, 1.52] | 1.38 [1.26, 1.49] |
| `dr-drop` | 2.45 [2.16, 2.75] | 2.46 [2.16, 2.76] | 2.46 [2.16, 2.76] | 1.51 [1.35, 1.66] | 1.42 [1.28, 1.56] | 1.38 [1.25, 1.51] |
| `dr-as-failure` | 2.54 [2.25, 2.84] | 2.52 [2.22, 2.83] | 2.47 [2.17, 2.78] | 1.42 [1.30, 1.55] | 1.39 [1.27, 1.52] | 1.38 [1.25, 1.49] |
| `dr-aware` | 2.44 [2.15, 2.75] | 2.46 [2.16, 2.76] | 2.46 [2.16, 2.76] | 1.45 [1.30, 1.58] | 1.38 [1.25, 1.51] | 1.38 [1.25, 1.50] |

Paired difference in mean absolute error, censoring-aware minus naive, per seed (pts; negative means the censoring-aware estimator is closer to the truth); 95% bootstrap CI over seeds.

| Estimator | vs | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-aware` | drop | +0.08 [+0.07, +0.09] | +0.06 [+0.05, +0.07] | +0.03 [+0.02, +0.03] | -0.01 [-0.03, -0.00] | -0.01 [-0.02, +0.00] | -0.00 [-0.01, +0.01] |
| `dm-aware` | as-failure | -0.16 [-0.17, -0.15] | -0.10 [-0.11, -0.09] | -0.04 [-0.04, -0.03] | -0.14 [-0.18, -0.11] | -0.09 [-0.12, -0.07] | -0.04 [-0.06, -0.02] |
| `ips-aware` | drop | -0.19 [-0.20, -0.17] | -0.14 [-0.15, -0.13] | -0.07 [-0.07, -0.06] | -0.15 [-0.16, -0.14] | -0.13 [-0.14, -0.12] | -0.09 [-0.09, -0.08] |
| `ips-aware` | as-failure | +0.09 [+0.09, +0.10] | +0.05 [+0.05, +0.05] | +0.01 [+0.01, +0.01] | +0.24 [+0.23, +0.26] | +0.16 [+0.15, +0.17] | +0.05 [+0.04, +0.05] |
| `snips-aware` | drop | -0.00 [-0.01, +0.00] | -0.00 [-0.00, +0.00] | -0.00 [-0.00, +0.00] | -0.05 [-0.08, -0.00] | -0.03 [-0.06, +0.00] | +0.00 [-0.01, +0.01] |
| `snips-aware` | as-failure | -0.04 [-0.06, -0.01] | -0.02 [-0.05, +0.00] | +0.00 [-0.01, +0.01] | -0.02 [-0.10, +0.05] | -0.04 [-0.09, +0.01] | -0.01 [-0.04, +0.03] |
| `dr-aware` | drop | -0.01 [-0.01, -0.00] | -0.00 [-0.01, -0.00] | -0.00 [-0.00, +0.00] | -0.03 [-0.06, +0.00] | -0.02 [-0.04, +0.00] | -0.00 [-0.01, +0.00] |
| `dr-aware` | as-failure | -0.02 [-0.05, +0.01] | -0.01 [-0.04, +0.01] | +0.01 [-0.01, +0.02] | +0.02 [-0.04, +0.08] | -0.01 [-0.05, +0.04] | +0.01 [-0.02, +0.04] |

![Bias by cutoff, wrr+schedule, normal windows](charts/ope-holdout-ope-bias-wrr-schedule-normal.png)

![Bias by cutoff, wrr+schedule, incident windows](charts/ope-holdout-ope-bias-wrr-schedule-incident.png)

#### H4: target `ts+schedule` (on-policy), all scenarios pooled

| Estimator (Bias (pts)) | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-drop` | +0.22 [+0.21, +0.22] | +0.19 [+0.19, +0.20] | +0.15 [+0.15, +0.16] | +0.15 [+0.14, +0.15] | +0.12 [+0.12, +0.13] | +0.09 [+0.08, +0.09] |
| `dm-as-failure` | -0.09 [-0.10, -0.08] | -0.02 [-0.03, -0.02] | +0.06 [+0.06, +0.07] | -0.23 [-0.24, -0.22] | -0.15 [-0.16, -0.15] | -0.04 [-0.04, -0.03] |
| `dm-aware` | +0.09 [+0.08, +0.09] | +0.10 [+0.09, +0.10] | +0.11 [+0.11, +0.11] | +0.03 [+0.03, +0.04] | +0.03 [+0.03, +0.04] | +0.04 [+0.04, +0.04] |
| `ips-drop` | +0.10 [+0.10, +0.10] | +0.07 [+0.07, +0.07] | +0.03 [+0.03, +0.03] | +0.10 [+0.10, +0.11] | +0.08 [+0.08, +0.08] | +0.04 [+0.04, +0.04] |
| `ips-as-failure` | -0.22 [-0.22, -0.21] | -0.15 [-0.15, -0.14] | -0.06 [-0.07, -0.06] | -0.28 [-0.28, -0.27] | -0.20 [-0.20, -0.19] | -0.08 [-0.09, -0.08] |
| `ips-aware` | -0.13 [-0.14, -0.12] | -0.10 [-0.10, -0.09] | -0.05 [-0.05, -0.05] | -0.07 [-0.07, -0.06] | -0.06 [-0.07, -0.06] | -0.04 [-0.05, -0.04] |
| `snips-drop` | +0.10 [+0.10, +0.10] | +0.07 [+0.07, +0.07] | +0.03 [+0.03, +0.03] | +0.10 [+0.10, +0.11] | +0.08 [+0.08, +0.08] | +0.04 [+0.04, +0.04] |
| `snips-as-failure` | -0.22 [-0.22, -0.21] | -0.15 [-0.15, -0.14] | -0.06 [-0.07, -0.06] | -0.28 [-0.28, -0.27] | -0.20 [-0.20, -0.19] | -0.08 [-0.09, -0.08] |
| `snips-aware` | +0.05 [+0.05, +0.06] | +0.04 [+0.04, +0.04] | +0.02 [+0.02, +0.03] | +0.03 [+0.02, +0.03] | +0.02 [+0.02, +0.03] | +0.02 [+0.02, +0.02] |
| `dr-drop` | +0.10 [+0.10, +0.10] | +0.07 [+0.07, +0.07] | +0.03 [+0.03, +0.03] | +0.10 [+0.10, +0.11] | +0.08 [+0.08, +0.08] | +0.04 [+0.04, +0.04] |
| `dr-as-failure` | -0.22 [-0.22, -0.21] | -0.15 [-0.15, -0.14] | -0.06 [-0.07, -0.06] | -0.28 [-0.28, -0.27] | -0.20 [-0.20, -0.19] | -0.08 [-0.09, -0.08] |
| `dr-aware` | +0.05 [+0.04, +0.05] | +0.04 [+0.03, +0.04] | +0.02 [+0.02, +0.02] | +0.02 [+0.02, +0.03] | +0.02 [+0.01, +0.02] | +0.02 [+0.01, +0.02] |

| Estimator (RMSE (pts)) | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-drop` | 0.25 [0.25, 0.26] | 0.22 [0.22, 0.23] | 0.18 [0.18, 0.19] | 0.20 [0.19, 0.20] | 0.17 [0.16, 0.17] | 0.11 [0.11, 0.12] |
| `dm-as-failure` | 0.17 [0.17, 0.18] | 0.14 [0.13, 0.15] | 0.13 [0.12, 0.13] | 0.31 [0.29, 0.32] | 0.21 [0.20, 0.22] | 0.08 [0.07, 0.08] |
| `dm-aware` | 0.15 [0.14, 0.15] | 0.15 [0.14, 0.15] | 0.15 [0.14, 0.16] | 0.09 [0.09, 0.10] | 0.09 [0.08, 0.09] | 0.07 [0.07, 0.07] |
| `ips-drop` | 0.13 [0.13, 0.14] | 0.10 [0.09, 0.11] | 0.06 [0.05, 0.06] | 0.15 [0.15, 0.16] | 0.12 [0.12, 0.13] | 0.07 [0.06, 0.07] |
| `ips-as-failure` | 0.25 [0.24, 0.26] | 0.18 [0.17, 0.19] | 0.09 [0.08, 0.10] | 0.34 [0.33, 0.36] | 0.24 [0.24, 0.25] | 0.11 [0.10, 0.11] |
| `ips-aware` | 0.18 [0.17, 0.19] | 0.14 [0.13, 0.15] | 0.08 [0.07, 0.09] | 0.11 [0.09, 0.12] | 0.09 [0.08, 0.09] | 0.06 [0.06, 0.06] |
| `snips-drop` | 0.13 [0.13, 0.14] | 0.10 [0.09, 0.11] | 0.06 [0.05, 0.06] | 0.15 [0.15, 0.16] | 0.12 [0.12, 0.13] | 0.07 [0.06, 0.07] |
| `snips-as-failure` | 0.25 [0.24, 0.26] | 0.18 [0.17, 0.19] | 0.09 [0.08, 0.10] | 0.34 [0.33, 0.36] | 0.24 [0.24, 0.25] | 0.11 [0.10, 0.11] |
| `snips-aware` | 0.10 [0.10, 0.11] | 0.09 [0.08, 0.09] | 0.05 [0.05, 0.06] | 0.08 [0.07, 0.09] | 0.07 [0.06, 0.07] | 0.05 [0.05, 0.05] |
| `dr-drop` | 0.13 [0.13, 0.14] | 0.10 [0.09, 0.11] | 0.06 [0.05, 0.06] | 0.15 [0.15, 0.16] | 0.12 [0.12, 0.13] | 0.07 [0.06, 0.07] |
| `dr-as-failure` | 0.25 [0.24, 0.26] | 0.18 [0.17, 0.19] | 0.09 [0.08, 0.10] | 0.34 [0.33, 0.36] | 0.24 [0.24, 0.25] | 0.11 [0.10, 0.11] |
| `dr-aware` | 0.10 [0.09, 0.11] | 0.08 [0.08, 0.09] | 0.05 [0.05, 0.06] | 0.07 [0.07, 0.08] | 0.06 [0.05, 0.06] | 0.04 [0.04, 0.04] |

Paired difference in mean absolute error, censoring-aware minus naive, per seed (pts; negative means the censoring-aware estimator is closer to the truth); 95% bootstrap CI over seeds.

| Estimator | vs | normal, 1 min | normal, 10 min | normal, 1 h | incident, 1 min | incident, 10 min | incident, 1 h |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `dm-aware` | drop | -0.12 [-0.12, -0.12] | -0.09 [-0.09, -0.08] | -0.04 [-0.04, -0.04] | -0.10 [-0.11, -0.10] | -0.08 [-0.08, -0.07] | -0.04 [-0.04, -0.04] |
| `dm-aware` | as-failure | -0.03 [-0.04, -0.03] | +0.01 [+0.01, +0.02] | +0.03 [+0.03, +0.03] | -0.17 [-0.18, -0.16] | -0.10 [-0.10, -0.09] | -0.00 [-0.00, +0.00] |
| `ips-aware` | drop | +0.03 [+0.02, +0.04] | +0.03 [+0.02, +0.03] | +0.02 [+0.01, +0.02] | -0.04 [-0.05, -0.04] | -0.03 [-0.03, -0.02] | -0.00 [-0.01, +0.00] |
| `ips-aware` | as-failure | -0.08 [-0.08, -0.08] | -0.05 [-0.05, -0.04] | -0.01 [-0.01, -0.01] | -0.20 [-0.21, -0.19] | -0.13 [-0.13, -0.12] | -0.04 [-0.04, -0.03] |
| `snips-aware` | drop | -0.04 [-0.04, -0.04] | -0.02 [-0.02, -0.02] | -0.00 [-0.01, -0.00] | -0.07 [-0.07, -0.07] | -0.05 [-0.05, -0.05] | -0.02 [-0.02, -0.02] |
| `snips-aware` | as-failure | -0.15 [-0.16, -0.14] | -0.10 [-0.10, -0.09] | -0.03 [-0.04, -0.03] | -0.22 [-0.23, -0.22] | -0.15 [-0.16, -0.15] | -0.05 [-0.06, -0.05] |
| `dr-aware` | drop | -0.04 [-0.04, -0.04] | -0.02 [-0.02, -0.02] | -0.01 [-0.01, -0.01] | -0.07 [-0.08, -0.07] | -0.05 [-0.06, -0.05] | -0.02 [-0.02, -0.02] |
| `dr-aware` | as-failure | -0.15 [-0.16, -0.14] | -0.10 [-0.10, -0.09] | -0.03 [-0.04, -0.03] | -0.23 [-0.23, -0.22] | -0.16 [-0.16, -0.15] | -0.06 [-0.06, -0.05] |

![Bias by cutoff, ts+schedule, normal windows](charts/ope-holdout-ope-bias-ts-schedule-normal.png)

![Bias by cutoff, ts+schedule, incident windows](charts/ope-holdout-ope-bias-ts-schedule-incident.png)

#### Incident windows on `pending_surge`

Bias (pts) per target and cutoff, incident windows of this scenario only; 95% bootstrap CI over seeds.

| Target | Estimator | 1 min | 10 min | 1 h |
| --- | --- | ---: | ---: | ---: |
| `static+schedule` | `ips-drop` | +9.43 [+8.19, +10.66] | +9.37 [+8.10, +10.56] | +9.27 [+8.03, +10.46] |
| `static+schedule` | `ips-as-failure` | +8.78 [+7.52, +9.97] | +8.86 [+7.63, +10.04] | +9.00 [+7.78, +10.20] |
| `static+schedule` | `ips-aware` | +9.06 [+7.83, +10.28] | +9.02 [+7.77, +10.22] | +9.04 [+7.79, +10.25] |
| `static+schedule` | `snips-drop` | -0.02 [-0.31, +0.26] | -0.06 [-0.34, +0.23] | -0.09 [-0.38, +0.19] |
| `static+schedule` | `snips-as-failure` | -0.40 [-0.70, -0.11] | -0.33 [-0.63, -0.05] | -0.20 [-0.50, +0.07] |
| `static+schedule` | `snips-aware` | -0.12 [-0.41, +0.17] | -0.13 [-0.42, +0.15] | -0.11 [-0.40, +0.17] |
| `static+schedule` | `dr-drop` | -0.00 [-0.32, +0.31] | -0.04 [-0.36, +0.26] | -0.08 [-0.39, +0.22] |
| `static+schedule` | `dr-as-failure` | -0.39 [-0.71, -0.07] | -0.32 [-0.64, -0.02] | -0.19 [-0.51, +0.12] |
| `static+schedule` | `dr-aware` | -0.09 [-0.42, +0.22] | -0.11 [-0.43, +0.20] | -0.10 [-0.41, +0.21] |
| `wrr+schedule` | `ips-drop` | +8.04 [+6.83, +9.29] | +8.08 [+6.86, +9.33] | +8.11 [+6.88, +9.33] |
| `wrr+schedule` | `ips-as-failure` | +7.45 [+6.23, +8.68] | +7.61 [+6.41, +8.81] | +7.86 [+6.67, +9.07] |
| `wrr+schedule` | `ips-aware` | +7.77 [+6.55, +9.03] | +7.86 [+6.64, +9.07] | +7.92 [+6.71, +9.15] |
| `wrr+schedule` | `snips-drop` | +2.25 [+1.68, +2.80] | +1.47 [+0.91, +2.04] | +0.52 [-0.07, +1.12] |
| `wrr+schedule` | `snips-as-failure` | -1.12 [-1.77, -0.48] | -0.97 [-1.61, -0.35] | -0.75 [-1.36, -0.15] |
| `wrr+schedule` | `snips-aware` | +1.08 [+0.41, +1.73] | +0.56 [-0.05, +1.16] | +0.25 [-0.36, +0.85] |
| `wrr+schedule` | `dr-drop` | +1.90 [+1.31, +2.50] | +1.29 [+0.71, +1.88] | +0.58 [-0.04, +1.18] |
| `wrr+schedule` | `dr-as-failure` | -0.76 [-1.43, -0.08] | -0.61 [-1.27, +0.03] | -0.38 [-1.04, +0.25] |
| `wrr+schedule` | `dr-aware` | +0.98 [+0.31, +1.65] | +0.58 [-0.03, +1.22] | +0.38 [-0.25, +1.01] |
| `ts+schedule` (on-policy) | `ips-drop` | +0.30 [+0.29, +0.32] | +0.25 [+0.24, +0.27] | +0.15 [+0.14, +0.17] |
| `ts+schedule` (on-policy) | `ips-as-failure` | -0.29 [-0.30, -0.27] | -0.21 [-0.23, -0.20] | -0.10 [-0.11, -0.09] |
| `ts+schedule` (on-policy) | `ips-aware` | -0.10 [-0.12, -0.09] | -0.09 [-0.11, -0.08] | -0.06 [-0.07, -0.05] |
| `ts+schedule` (on-policy) | `snips-drop` | +0.30 [+0.29, +0.32] | +0.25 [+0.24, +0.26] | +0.15 [+0.14, +0.17] |
| `ts+schedule` (on-policy) | `snips-as-failure` | -0.29 [-0.30, -0.27] | -0.21 [-0.23, -0.20] | -0.10 [-0.11, -0.09] |
| `ts+schedule` (on-policy) | `snips-aware` | +0.13 [+0.11, +0.14] | +0.12 [+0.11, +0.13] | +0.11 [+0.10, +0.12] |
| `ts+schedule` (on-policy) | `dr-drop` | +0.30 [+0.29, +0.32] | +0.25 [+0.24, +0.27] | +0.15 [+0.14, +0.17] |
| `ts+schedule` (on-policy) | `dr-as-failure` | -0.29 [-0.30, -0.27] | -0.21 [-0.23, -0.20] | -0.10 [-0.11, -0.09] |
| `ts+schedule` (on-policy) | `dr-aware` | +0.08 [+0.07, +0.10] | +0.08 [+0.07, +0.09] | +0.08 [+0.07, +0.09] |

#### Incident windows on `upi_2025_03_replay`

Bias (pts) per target and cutoff, incident windows of this scenario only; 95% bootstrap CI over seeds.

| Target | Estimator | 1 min | 10 min | 1 h |
| --- | --- | ---: | ---: | ---: |
| `static+schedule` | `ips-drop` | +6.44 [+5.54, +7.30] | +6.39 [+5.51, +7.24] | +6.32 [+5.44, +7.16] |
| `static+schedule` | `ips-as-failure` | +5.55 [+4.68, +6.42] | +5.72 [+4.86, +6.57] | +6.04 [+5.18, +6.86] |
| `static+schedule` | `ips-aware` | +6.21 [+5.33, +7.07] | +6.18 [+5.33, +7.05] | +6.17 [+5.30, +7.02] |
| `static+schedule` | `snips-drop` | +0.04 [-0.48, +0.58] | -0.02 [-0.53, +0.49] | -0.11 [-0.64, +0.42] |
| `static+schedule` | `snips-as-failure` | -0.79 [-1.29, -0.28] | -0.64 [-1.14, -0.14] | -0.35 [-0.87, +0.16] |
| `static+schedule` | `snips-aware` | -0.11 [-0.64, +0.42] | -0.13 [-0.65, +0.38] | -0.16 [-0.67, +0.37] |
| `static+schedule` | `dr-drop` | +0.31 [-0.22, +0.82] | +0.24 [-0.26, +0.77] | +0.15 [-0.36, +0.67] |
| `static+schedule` | `dr-as-failure` | -0.53 [-1.02, -0.02] | -0.38 [-0.87, +0.15] | -0.10 [-0.59, +0.41] |
| `static+schedule` | `dr-aware` | +0.15 [-0.37, +0.69] | +0.12 [-0.39, +0.66] | +0.10 [-0.43, +0.62] |
| `wrr+schedule` | `ips-drop` | +6.19 [+5.77, +6.62] | +6.14 [+5.73, +6.57] | +6.06 [+5.64, +6.48] |
| `wrr+schedule` | `ips-as-failure` | +5.31 [+4.89, +5.73] | +5.48 [+5.07, +5.91] | +5.77 [+5.35, +6.19] |
| `wrr+schedule` | `ips-aware` | +5.91 [+5.49, +6.33] | +5.91 [+5.50, +6.34] | +5.90 [+5.49, +6.31] |
| `wrr+schedule` | `snips-drop` | +0.35 [+0.12, +0.59] | +0.31 [+0.08, +0.54] | +0.21 [-0.02, +0.45] |
| `wrr+schedule` | `snips-as-failure` | -0.46 [-0.68, -0.23] | -0.30 [-0.53, -0.07] | -0.04 [-0.27, +0.20] |
| `wrr+schedule` | `snips-aware` | +0.20 [-0.03, +0.44] | +0.20 [-0.04, +0.43] | +0.17 [-0.07, +0.41] |
| `wrr+schedule` | `dr-drop` | +0.55 [+0.31, +0.80] | +0.50 [+0.26, +0.74] | +0.41 [+0.17, +0.64] |
| `wrr+schedule` | `dr-as-failure` | -0.27 [-0.50, -0.05] | -0.11 [-0.34, +0.12] | +0.16 [-0.08, +0.39] |
| `wrr+schedule` | `dr-aware` | +0.39 [+0.15, +0.63] | +0.38 [+0.15, +0.63] | +0.35 [+0.12, +0.59] |
| `ts+schedule` (on-policy) | `ips-drop` | +0.22 [+0.21, +0.24] | +0.18 [+0.16, +0.19] | +0.08 [+0.07, +0.09] |
| `ts+schedule` (on-policy) | `ips-as-failure` | -0.58 [-0.60, -0.56] | -0.43 [-0.45, -0.41] | -0.18 [-0.20, -0.17] |
| `ts+schedule` (on-policy) | `ips-aware` | -0.04 [-0.06, -0.03] | -0.04 [-0.06, -0.03] | -0.07 [-0.08, -0.05] |
| `ts+schedule` (on-policy) | `snips-drop` | +0.22 [+0.21, +0.24] | +0.18 [+0.16, +0.19] | +0.08 [+0.07, +0.09] |
| `ts+schedule` (on-policy) | `snips-as-failure` | -0.58 [-0.60, -0.56] | -0.43 [-0.45, -0.41] | -0.18 [-0.20, -0.17] |
| `ts+schedule` (on-policy) | `snips-aware` | +0.08 [+0.06, +0.10] | +0.06 [+0.05, +0.08] | +0.03 [+0.02, +0.04] |
| `ts+schedule` (on-policy) | `dr-drop` | +0.22 [+0.21, +0.24] | +0.18 [+0.16, +0.19] | +0.08 [+0.07, +0.09] |
| `ts+schedule` (on-policy) | `dr-as-failure` | -0.58 [-0.60, -0.56] | -0.43 [-0.45, -0.41] | -0.18 [-0.20, -0.17] |
| `ts+schedule` (on-policy) | `dr-aware` | +0.07 [+0.05, +0.09] | +0.06 [+0.04, +0.08] | +0.03 [+0.02, +0.04] |

### bank_degradation

bank-b declines and pends more on every PSP and its status API shrinks to 20% for 90 minutes.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.29 [93.27, 93.31] | 61.87 [61.54, 62.19] | 12.79 [12.76, 12.82] | 1.00 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 36.7 [35.6, 37.9] | 77.1 [76.9, 77.3] | 0 |
| `static+schedule` | 93.03 [93.01, 93.05] | 61.77 [61.44, 62.09] | 12.75 [12.73, 12.78] | 0.99 [0.98, 0.99] | 2.0 | 2.4 [2.4, 2.5] | 36.4 [35.3, 37.5] | 77.3 [77.1, 77.6] | 0 |
| `wrr+schedule` | 93.23 [93.21, 93.25] | 62.13 [61.86, 62.41] | 12.78 [12.75, 12.81] | 1.00 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 37.6 [36.4, 38.8] | 77.0 [76.8, 77.3] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 10.5 [9.5, 11.4] | 82.4 [77.9, 87.1] | 4.02 [4.00, 4.06] |
| `static+schedule` | 100.0 | 2.9 [2.7, 3.1] | 15.7 [14.2, 17.3] | 1.02 [1.00, 1.06] |
| `wrr+schedule` | 100.0 | 11.8 [11.0, 12.7] | 44.7 [43.0, 46.4] | 4.02 [4.00, 4.06] |

![Success rate over time, bank_degradation](charts/ope-holdout-bank_degradation.png)

### flapping

psp-b flaps for two hours: about 2 minutes broken in every 6.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.52 [93.45, 93.58] | 12.86 [12.84, 12.89] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.1 [37.8, 40.3] | 76.8 [76.6, 77.1] | 0 |
| `static+schedule` | 93.63 [93.61, 93.65] | 93.59 [93.53, 93.65] | 12.83 [12.81, 12.86] | 1.00 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.5] | 37.9 [36.7, 39.2] | 77.1 [76.8, 77.3] | 0 |
| `wrr+schedule` | 93.05 [93.03, 93.08] | 88.37 [88.30, 88.45] | 12.75 [12.73, 12.78] | 1.00 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.1 [36.7, 39.5] | 76.9 [76.6, 77.1] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 8.7 [6.9, 10.6] | 27.0 [23.8, 30.5] | 0.02 [0.00, 0.06] |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `wrr+schedule` | 100.0 | 1.0 [0.9, 1.0] | 63.4 [58.5, 68.3] | 0.00 |

![Success rate over time, flapping](charts/ope-holdout-flapping.png)

### peak_rush

Traffic rises 2.5x for two hours in the evening peak; psp-c strains under the load.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.68 [93.65, 93.71] | 15.75 [15.71, 15.78] | 1.01 [1.01, 1.02] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.6 [37.7, 39.5] | 76.7 [76.5, 76.9] | 0 |
| `static+schedule` | 92.71 [92.69, 92.72] | 90.56 [90.53, 90.61] | 15.56 [15.53, 15.60] | 0.99 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.5 [2.4, 2.5] | 37.5 [36.4, 38.6] | 77.1 [76.9, 77.3] | 0 |
| `wrr+schedule` | 93.53 [93.51, 93.54] | 92.80 [92.77, 92.84] | 15.70 [15.67, 15.74] | 1.00 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.5] | 37.9 [36.7, 39.1] | 76.9 [76.7, 77.1] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 96.0 [90.0, 100.0] | 34.9 [30.2, 40.0] | 15.3 [11.3, 19.7] | 0.00 |
| `static+schedule` | 100.0 | 3.5 [3.1, 3.8] | 8.9 [5.7, 12.4] | 0.00 |
| `wrr+schedule` | 100.0 | 12.1 [10.3, 14.3] | 4.3 [2.3, 6.5] | 0.00 |

![Success rate over time, peak_rush](charts/ope-holdout-peak_rush.png)

### pending_surge

psp-b's UPI attempts go pending instead of failing for 75 minutes; most pending ones fail, very slowly.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.02 [92.92, 93.12] | 12.86 [12.84, 12.89] | 1.03 [1.03, 1.04] | 2.0 [2.0, 2.1] | 2.7 [2.6, 2.7] | 42.7 [41.4, 44.1] | 75.7 [75.5, 75.9] | 0 |
| `static+schedule` | 93.63 [93.61, 93.65] | 93.69 [93.60, 93.78] | 12.83 [12.81, 12.86] | 1.00 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.5] | 37.9 [36.7, 39.1] | 77.1 [76.8, 77.3] | 0 |
| `wrr+schedule` | 93.29 [93.27, 93.32] | 85.32 [85.18, 85.47] | 12.83 [12.80, 12.86] | 1.16 [1.15, 1.16] | 2.3 [2.2, 2.4] | 3.8 [3.8, 3.9] | 58.5 [57.8, 59.2] | 70.1 [69.9, 70.4] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 98.0 [94.0, 100.0] | 16.0 [14.1, 18.7] | 36.9 [31.2, 42.8] | 0.02 [0.00, 0.06] |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `wrr+schedule` | 100.0 | 10.6 [10.2, 11.0] | 85.0 [79.6, 91.9] | 0.00 |

![Success rate over time, pending_surge](charts/ope-holdout-pending_surge.png)

### psp_latency_spike

psp-a answers ten times slower and times out more often for an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.86 [93.84, 93.88] | 93.38 [93.31, 93.46] | 12.87 [12.84, 12.90] | 0.99 [0.98, 0.99] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.4] | 36.7 [35.5, 38.0] | 77.3 [77.1, 77.6] | 0 |
| `static+schedule` | 93.63 [93.61, 93.65] | 93.54 [93.48, 93.61] | 12.83 [12.81, 12.86] | 1.00 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.5] | 37.9 [36.7, 39.1] | 77.1 [76.8, 77.3] | 0 |
| `wrr+schedule` | 93.75 [93.73, 93.77] | 92.67 [92.58, 92.75] | 12.85 [12.82, 12.88] | 0.96 [0.95, 0.96] | 2.0 [1.9, 2.0] | 2.2 [2.2, 2.3] | 33.9 [32.8, 35.1] | 78.2 [78.0, 78.5] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 13.7 [11.9, 15.7] | 20.9 [19.0, 22.9] | 0.00 |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `wrr+schedule` | 100.0 | 9.4 [8.7, 10.2] | 21.5 [18.2, 24.8] | 0.00 |

![Success rate over time, psp_latency_spike](charts/ope-holdout-psp_latency_spike.png)

### psp_partial_outage

psp-a fails 45% of UPI attempts for 70 minutes in the evening peak, with 5-minute ramps.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.85 [93.83, 93.87] | 93.16 [93.06, 93.26] | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.2 [37.9, 40.5] | 76.7 [76.5, 77.0] | 0 |
| `static+schedule` | 93.63 [93.61, 93.65] | 93.66 [93.57, 93.75] | 12.83 [12.81, 12.86] | 1.00 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.5] | 37.9 [36.7, 39.1] | 77.1 [76.8, 77.3] | 0 |
| `wrr+schedule` | 93.31 [93.28, 93.33] | 84.73 [84.61, 84.87] | 12.83 [12.80, 12.86] | 1.00 [1.00, 1.01] | 2.0 [1.9, 2.0] | 2.5 [2.5, 2.6] | 38.4 [37.0, 39.8] | 76.8 [76.6, 77.1] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 98.0 [94.0, 100.0] | 13.1 [10.7, 15.8] | 18.8 [15.8, 21.7] | 0.00 |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `wrr+schedule` | 100.0 | 4.7 [4.5, 4.9] | 55.0 [50.2, 60.6] | 0.00 |

![Success rate over time, psp_partial_outage](charts/ope-holdout-psp_partial_outage.png)

### quiet_day

No incidents: a weekend-shaped day (later morning, heavier evening), for measuring false alarms.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.89 [93.87, 93.91] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.7 [38.4, 41.0] | 76.6 [76.3, 76.9] | 0 |
| `static+schedule` | 93.63 [93.61, 93.65] | — | 12.83 [12.80, 12.86] | 0.99 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.5 [2.4, 2.5] | 37.3 [36.2, 38.5] | 77.3 [77.0, 77.5] | 0 |
| `wrr+schedule` | 93.83 [93.81, 93.85] | — | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 38.8 [37.5, 40.2] | 76.8 [76.5, 77.1] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | — | — | — | 0.00 |
| `static+schedule` | — | — | — | 0.00 |
| `wrr+schedule` | — | — | — | 0.00 |

![Success rate over time, quiet_day](charts/ope-holdout-quiet_day.png)

### slow_drift

psp-d degrades slowly over four hours to +18% technical declines and +3% pending, then recovers.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 93.81 [93.79, 93.83] | 93.64 [93.60, 93.68] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.3 [37.1, 39.6] | 76.8 [76.5, 77.0] | 0 |
| `static+schedule` | 93.63 [93.61, 93.65] | 93.70 [93.66, 93.73] | 12.83 [12.81, 12.86] | 1.00 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.5] | 37.9 [36.7, 39.1] | 77.1 [76.8, 77.3] | 0 |
| `wrr+schedule` | 93.31 [93.29, 93.33] | 91.92 [91.88, 91.96] | 12.79 [12.77, 12.83] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.5] | 38.1 [36.9, 39.3] | 76.8 [76.6, 77.0] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 78.2 [72.6, 84.2] | 18.0 [14.9, 21.3] | 0.00 |
| `static+schedule` | 0.0 | — | — | 0.00 |
| `wrr+schedule` | 100.0 | 65.7 [61.7, 69.7] | 49.1 [45.0, 54.2] | 0.00 |

![Success rate over time, slow_drift](charts/ope-holdout-slow_drift.png)

### upi_2025_03_replay

Approximate replay of the March 2025 UPI disruption: UPI success near 50-60% for about an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts+schedule` | 91.46 [91.44, 91.49] | 59.08 [58.93, 59.24] | 12.71 [12.68, 12.74] | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.1, 2.1] | 31.4 [30.5, 32.3] | 79.1 [78.9, 79.3] | 0 |
| `static+schedule` | 91.19 [91.17, 91.21] | 58.63 [58.46, 58.81] | 12.67 [12.64, 12.70] | 0.92 [0.92, 0.93] | 2.1 [2.1, 2.2] | 2.1 [2.0, 2.1] | 31.1 [30.4, 31.9] | 79.2 [79.0, 79.4] | 0 |
| `wrr+schedule` | 91.40 [91.37, 91.42] | 58.94 [58.77, 59.12] | 12.70 [12.67, 12.73] | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.0, 2.1] | 31.5 [30.6, 32.3] | 79.2 [79.0, 79.4] | 0 |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts+schedule` | 100.0 | 5.7 [5.5, 5.8] | 180.2 [179.7, 180.5] | 0.02 [0.00, 0.06] |
| `static+schedule` | 100.0 | 3.7 [3.5, 3.8] | 52.8 [48.4, 57.6] | 0.00 |
| `wrr+schedule` | 100.0 | 5.8 [5.6, 6.0] | 137.8 [127.2, 148.3] | 0.00 |

![Success rate over time, upi_2025_03_replay](charts/ope-holdout-upi_2025_03_replay.png)

<!-- END GENERATED ope-holdout -->

## TLA+ model of cascade and status checks

`spec/Railguard.tla` models the cascade rules and the status-check gate (DESIGN §10). Routing and check allocation are left arbitrary, so every property holds for any policy and any allocator. It is a model of the rules, not of the Java code, and its NPCI limits are scaled down to ticks. The model was checked with TLC 2.19 (`tla2tools.jar` v1.7.4) on the dev machine (Windows 11, Temurin 21.0.13, 8 workers). Reproduce with `spec\run-tlc.cmd` (about 40 s); CI runs `spec/run-tlc.sh` on every pull request.

| Model | Configuration | Checked | Distinct states | Depth | Time | Result |
| --- | --- | --- | ---: | ---: | ---: | --- |
| `Railguard.tla` | 2 intents, 2 PSPs, 1 shared bank, symmetry | `TypeOK`, `NoDoubleCharge`, `NoBusinessRetry`, `NoCascadeFromIndeterminate`, `ChecksWithinLimits` | 727,856 | 25 | 25 s | no error |
| `Railguard.tla` | 1 intent, 2 PSPs, no symmetry | the five invariants + `EventuallyFinal` (liveness) | 2,622 | 15 | 4 s | no error |
| `Railguard_broken.tla` | as the first row, cascade also on timeout | `TypeOK`, `NoDoubleCharge` | 227 (stopped at violation) | 5 | 2 s | **`NoDoubleCharge` violated** (TLC exit 12) |

Limits in both main configurations:
- at most 2 attempts per intent;
- a cascade only within 1 tick of the first attempt;
- no status check before an attempt is 1 tick old;
- at most 2 checks per attempt in any 3 ticks;
- 1 check per tick at the bank;
- no non-customer checks in the peak tick of a 2-tick day.

The liveness property needs fairness on status checks, and holds even if every webhook is lost. With 2 intents, liveness and no symmetry, the space is 2.9M distinct states, too slow for CI, so safety and liveness are checked in separate configurations.

**Broken variant rejected.** The shortest counterexample, found by breadth-first search on one worker, has 5 states:

| State | Action | Intent `i1` |
| ---: | --- | --- |
| 1 | initial | created |
| 2 | `Begin` at `p1` | attempting |
| 3 | `Respond`: timeout; the bank had in fact captured the payment | cascading (the bug: a timeout is indeterminate) |
| 4 | `Begin` at `p2` | attempting |
| 5 | `Respond`: success | succeeded; `p1` and `p2` both captured, so the customer is charged twice |

**The model has teeth.** As a one-off local check, not part of CI, single rules were removed from the 1-intent configuration, and TLC caught each one as the matching property:

| Rule removed | Property TLC reports violated |
| --- | --- |
| business decline cascades | `NoBusinessRetry` |
| pending cascades | `NoCascadeFromIndeterminate` |
| no minimum delay | `ChecksWithinLimits` |
| no per-attempt window cap | `ChecksWithinLimits` |
| no bank capacity | `ChecksWithinLimits` |
| no peak-hour cap | `ChecksWithinLimits` |
| no fairness on status checks | `EventuallyFinal`: a lost webhook leaves the intent indeterminate forever |

Weak fairness on status checks is enough in the 1-intent configuration, where no other traffic competes for the bank. The model keeps strong fairness, which is what still holds once other intents take the bank's capacity.

Limitations:
- The model covers 1–2 intents, 2 PSPs, 2 attempts and 1 bank, with time in abstract ticks.
- The token bucket is a fixed per-tick capacity with no burst.
- TLC checks the rules as modelled. The Java classes are tied to them by tests and the simulator's auditor, not by refinement.

<!-- BEGIN GENERATED live-loadtest -->
## Live service: decision latency and throughput

Reproduce with `scripts\loadtest.cmd` (`scripts/loadtest.sh`). This run: service started by the test on a fresh `loadtest` schema, 2026-12-13. Gatling 3.16.1, open model: one virtual user per payment intent, drawn from the baseline world (`scenarios/baseline.yaml`, seed 42): `POST /v1/route`, then `POST /v1/outcomes` with the outcome model's response; a technical decline that may cascade routes again; pending and timeout attempts get their final outcome by `POST /v1/webhooks/{psp}` 2–20 s later. After an unmeasured 30 s warm-up at the first level's rate, each level ramps for 10 s, holds for 60 s and pauses 15 s before the next; only requests started in the hold are measured. Latency is client-side (request sent to response handled), in ms.

A level is **sustainable** when route p99 ≤ 50 ms and errors (non-2xx, timeout or connection failure, all endpoints) ≤ 0.10%. A level is **saturated** when errors exceed 1.00% or routes done/s (OK routes that finished in the hold) fall below 95% of the offered rate, i.e. requests queue faster than the router clears them. The ladder runs past SLO failures and stops after the first saturated level.

| Offered intents/s | HTTP req/s sent | Routes done/s | Route p50 | Route p99 | Route p999 | Route max | Outcome p50 | Outcome p99 | Outcome p999 | Requests | Errors | SLO |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 10 | 21 | 10 | 15.04 | 32.64 | 39.87 | 39.87 | 5.33 | 15.49 | 20.61 | 1231 | 0 (0.00%) | pass |
| 15 | 31 | 15 | 9.58 | 24.43 | 32.50 | 32.50 | 4.05 | 7.98 | 19.66 | 1834 | 0 (0.00%) | pass |
| 20 | 41 | 20 | 8.98 | 13.07 | 15.45 | 18.22 | 3.67 | 7.08 | 9.04 | 2443 | 0 (0.00%) | pass |
| 30 | 61 | 30 | 7.98 | 12.94 | 17.18 | 20.45 | 3.37 | 7.15 | 13.00 | 3675 | 0 (0.00%) | pass |
| 40 | 82 | 40 | 7.61 | 15.62 | 34.94 | 35.94 | 3.65 | 12.25 | 31.10 | 4908 | 0 (0.00%) | pass |
| 50 | 102 | 50 | 47.04 | 1124.35 | 1163.26 | 1172.48 | 43.68 | 1102.85 | 1154.05 | 6111 | 0 (0.00%) | **fail** |
| 60 | 123 | 61 | 7.06 | 357.89 | 374.53 | 377.60 | 3.88 | 354.82 | 375.04 | 7371 | 0 (0.00%) | **fail** |
| 80 | 163 | 81 | 7.26 | 191.74 | 211.20 | 218.75 | 5.43 | 186.75 | 209.02 | 9782 | 0 (0.00%) | **fail** |
| 100 | 192 | 90 | 3790.85 | 7364.61 | 7372.80 | 7376.90 | 3794.94 | 7364.61 | 7372.80 | 11548 | 0 (0.00%) | **fail**, saturated |
| 150 | — | — | — | — | — | — | — | — | — | — | — | not run |
| 200 | — | — | — | — | — | — | — | — | — | — | — | not run |
| 300 | — | — | — | — | — | — | — | — | — | — | — | not run |
| 400 | — | — | — | — | — | — | — | — | — | — | — | not run |
| 600 | — | — | — | — | — | — | — | — | — | — | — | not run |
| 800 | — | — | — | — | — | — | — | — | — | — | — | not run |
| 1000 | — | — | — | — | — | — | — | — | — | — | — | not run |
| 1500 | — | — | — | — | — | — | — | — | — | — | — | not run |
| 2000 | — | — | — | — | — | — | — | — | — | — | — | not run |

**Max sustainable rate: 40 intents/s** (82 HTTP req/s, 40 routing decisions/s), the highest level tested that meets the SLO along with every lower level. Route p50 / p99 / p999 there: 7.61 / 15.62 / 34.94 ms.

**Throughput limit: 80 intents/s** (163 HTTP req/s), the highest level the router kept up with (the next level saturated). Route p50 / p99 / p999 there: 7.26 / 191.74 / 211.20 ms.

Machine (load generator and service on the same host, sharing its CPU):

- CPU: 11th Gen Intel(R) Core(TM) i5-11320H @ 3.20GHz
- Logical cores: 8
- RAM: 15.7 GiB
- OS: Windows 11 10.0 (amd64)
- JDK: Eclipse Adoptium 21.0.13.1+2-LTS
- Postgres: 16.15 (compose)
- Service JVM: -Xms1g -Xmx1g, virtual threads, default settings

Per-level CSV: `docs/results/live-loadtest.csv`.
<!-- END GENERATED live-loadtest -->

**Reading the live numbers (hand-written; on the machine above, 2026-12-13).**
- **The tail comes from Postgres, not routing.** A warm `/v1/route` spends about 14.5 ms in the service (Micrometer, sequential requests). About 10 ms of that is three Postgres round trips of about 3.2 ms each (Hikari usage time). Each request makes 3–5 synchronous writes inside the router's single lock (DESIGN §12).
- **Docker Desktop adds most of the cost.** The same insert commits in about 0.8 ms inside the container, so its port forwarding on Windows adds about 2.4 ms per round trip.
- **Stalls set the tail.** A 35 s JFR recording at 10 intents/s showed no GC, a nearly idle CPU, and 83 Postgres socket reads of 10–45 ms. Every request queued on the lock waits out each stall. That is why route p99 jumps between nearby levels: 50 intents/s failed in this run, then 60 and 80 recovered to under 400 ms.
- **The max sustainable rate is not stable here.** Three full runs with the same command gave below 10 intents/s (10 failed at route p99 57.6 ms), 60 and 40 intents/s.
  - The first two runs used earlier ladder rules. The first stopped at the first SLO failure. The second ran past failures but counted routes by start time, so it missed the queueing at 80–100 intents/s.
  - The throughput limit was 80 intents/s in the run above, and the queue was already growing at 80–100 intents/s in the second run.
- **Treat these as numbers for this dev setup.** A Linux host with local Postgres should do much better. A production design would take Postgres writes out of the lock.

<!-- BEGIN GENERATED key-results-holdout -->
## Key results on holdout scenarios

Generated by `scripts\experiments.cmd --set holdout --policies ts-pa+schedule,ts-pa+schedule+cascade,ts+schedule,ts-pa+voi,ts-pa+voi+cascade,ts+naive --seeds 50 --report key-results --intents 100000`. Set **holdout**, 9 scenarios, seeds 1–50, 99,098–123,154 intents per run. Each cell is the mean over seeds with a 95% percentile bootstrap CI over seeds (10,000 resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice with identical results hashes (R6).

Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every 10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a budget-matched comparison; marked †). Policies ending in `+cascade` retry a technical decline once, at a PSP not tried yet for the intent, if it arrives within 60 s of the first attempt (DESIGN §8.6); business declines and pending or timed-out attempts never cascade. Every other policy makes one attempt per intent.

Metrics: **success** = intents that eventually moved money (ground truth, pending included) / intents. **Incident-window success** = the same over intents that arrived while an incident was active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one bank received in one second. **Resolution** = time from attempt creation until the router learned the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run.

Outage detection (DESIGN §8.5): every run has a CUSUM detector per PSP and per (PSP, payer bank) on the technical-failure signal (technical declines and timeouts count as failures, successes as not, pending attempts when resolved), with the frozen configuration from `config/detector.yaml` (δ = 0.02, h₁ = 12, h₂ = 24, h_r = 3, cool-down 5 min, ρ = 0.05; thresholds tuned on train scenarios only). It routes only in `-elim` policies and watches as a shadow everywhere else. **Detected** = detectable incidents (those that change failures) with a target key (the incident's (PSP, bank) paths, and its PSPs when it covers every bank) unhealthy before the incident ends. **Detection delay** = incident start to the first unhealthy target key, over detected incidents. **Recovery** = incident end until every target key is healthy again. **False alarms / day** = keys turning unhealthy outside every incident targeting them (plus 30 min after its end), per simulated day; on `quiet_day` every alarm is false.

Pending-aware variants (DESIGN §8.2) are `ts` plus pseudo-counts for attempts the router has not                     resolved yet, decayed like `ts`'s own counts from each attempt's start. `ts-pa`: each such attempt                     ≥ 30 s old counts as q(a) of a success and f(a) of a technical failure, from a decayed actuarial                     life table of resolution age per (PSP, payer bank, pending/timeout) pooled toward the PSP and                     global curves (60-min half-life, parents worth 20 pseudo-attempts per age bin), refreshed every                     5 s. `ts-lambda` (ablation): λ = 0.5 failures per attempt unresolved after τ = 90 s, no survival                     model. All parameters were fixed before any run and not tuned.

### All scenarios pooled

Per seed, the plain average over scenarios; CI over seeds. Detection is pooled over incidents (detected %, delay) and simulated days (false alarms) of all scenarios.

| Policy | Success % | Incident-window success % | NPCI violations | Detected % | Detection delay (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.12, 85.23] | 0 | 96.8 [95.3, 98.3] | 22.6 [21.5, 23.6] | 0.45 [0.44, 0.45] |
| `ts-pa+schedule+cascade` | 94.54 [94.53, 94.56] | 90.33 [90.28, 90.37] | 0 | 97.0 [95.5, 98.5] | 22.1 [20.7, 23.5] | 0.45 [0.44, 0.45] |
| `ts+schedule` | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.22] | 0 | 99.0 [98.0, 99.8] | 22.6 [21.6, 23.6] | 0.45 [0.45, 0.46] |
| `ts-pa+voi` | 93.52 [93.51, 93.54] | 85.22 [85.17, 85.28] | 0 | 97.5 [95.8, 99.0] | 22.6 [21.5, 23.8] | 0.45 [0.44, 0.45] |
| `ts-pa+voi+cascade` | 94.54 [94.52, 94.56] | 90.28 [90.23, 90.33] | 0 | 97.8 [96.3, 99.0] | 22.3 [21.3, 23.3] | 0.45 [0.45, 0.46] |
| `ts+naive` † | 93.52 [93.50, 93.54] | 85.15 [85.09, 85.21] | 197387 [194836, 199803] | 98.0 [96.8, 99.3] | 22.2 [21.1, 23.3] | 0.46 [0.45, 0.47] |

Check allocators (DESIGN §8.4): `voi` scores each pending payment the gate would let it check now by urgency + P(resolved) × information value (decision relevance and detector suspicion included); `voi-u` (ablation) by urgency alone. Both spend a budget matched to `ts+schedule` on the same scenario and seed: x% of its checks, earned per routed intent (`@x`; no suffix = 100%). Every check still goes through the NPCI gate. Weights and parameters were fixed before any run. Δ columns are paired by seed against `ts+schedule`: mean per-seed difference with a 95% bootstrap CI over seeds.

### Equal-budget check

Budget = x% of the checks `ts+schedule` sent on the same (scenario, seed); tolerance ±1%. `ts+schedule` sent 2,402 checks per run on average.

| Policy | Budget | Runs | Mean spend vs budget | Worst gap | Within ±1% |
| --- | ---: | ---: | ---: | ---: | --- |
| `ts-pa+voi` | 100% | 450 | -0.042% | 0.048% | yes, every run |
| `ts-pa+voi+cascade` | 100% | 450 | -0.042% | 0.048% | yes, every run |

### H1: detection delay at equal budget

Minutes from incident start to the first unhealthy target key, with a missed incident counted as its full length (the tuning rule, so a policy cannot look faster by missing incidents). Lower is better. Scenarios with detectable incidents only.

| Scenario | `ts+schedule` | `ts-pa+voi` | Δ `ts-pa+voi` | `ts-pa+voi+cascade` | Δ `ts-pa+voi+cascade` |
| --- | ---: | ---: | ---: | ---: | ---: |
| All scenarios pooled | 23.32 [22.03, 24.65] | 24.64 [23.10, 26.30] | +1.32 [-0.80, +3.45] | 23.80 [22.54, 25.17] | +0.49 [-1.31, +2.26] |
| `bank_degradation` | 10.47 [9.56, 11.40] | 10.92 [10.13, 11.69] | +0.45 [-0.75, +1.64] | 8.60 [7.86, 9.35] | -1.87 [-2.97, -0.79] |
| `flapping` | 8.71 [6.95, 10.60] | 7.04 [5.83, 8.27] | -1.68 [-3.81, +0.39] | 7.79 [6.06, 9.65] | -0.93 [-3.48, +1.58] |
| `peak_rush` | 38.34 [32.12, 45.72] | 44.01 [35.73, 53.09] | +5.67 [-4.29, +16.42] | 42.35 [34.87, 50.69] | +4.01 [-6.85, +14.83] |
| `pending_surge` | 17.16 [14.42, 20.89] | 36.29 [31.04, 41.96] | +19.13 [+12.67, +25.51] | 33.27 [28.32, 38.68] | +16.11 [+9.73, +22.48] |
| `psp_latency_spike` | 13.71 [11.92, 15.72] | 11.19 [9.88, 12.53] | -2.52 [-4.92, -0.22] | 12.56 [11.05, 14.13] | -1.15 [-3.61, +1.29] |
| `psp_partial_outage` | 14.25 [11.22, 17.82] | 10.38 [9.19, 11.65] | -3.87 [-7.71, -0.62] | 9.02 [7.77, 10.38] | -5.24 [-9.01, -2.06] |
| `slow_drift` | 78.20 [72.55, 84.21] | 71.68 [66.63, 76.75] | -6.52 [-13.33, +0.44] | 71.48 [66.61, 76.83] | -6.72 [-13.98, +0.74] |
| `upi_2025_03_replay` | 5.69 [5.52, 5.84] | 5.59 [5.40, 5.78] | -0.10 [-0.31, +0.12] | 5.36 [5.21, 5.51] | -0.33 [-0.52, -0.13] |

### H2: incident-window success at equal budget

Share of intents that eventually moved money, over intents that arrived during an incident in the segments it covers. Higher is better. Pooled = per-seed average over scenarios with incidents.

| Scenario | `ts+schedule` | `ts-pa+voi` | Δ `ts-pa+voi` | `ts-pa+voi+cascade` | Δ `ts-pa+voi+cascade` |
| --- | ---: | ---: | ---: | ---: | ---: |
| All scenarios pooled | 85.17 [85.11, 85.22] | 85.22 [85.17, 85.28] | +0.06 [-0.00, +0.11] | 90.28 [90.23, 90.33] | +5.11 [+5.06, +5.16] |
| `bank_degradation` | 61.87 [61.54, 62.19] | 62.01 [61.62, 62.40] | +0.14 [-0.20, +0.49] | 80.80 [80.56, 81.04] | +18.94 [+18.60, +19.26] |
| `flapping` | 93.52 [93.46, 93.58] | 93.51 [93.46, 93.56] | -0.01 [-0.04, +0.03] | 94.72 [94.66, 94.77] | +1.20 [+1.17, +1.23] |
| `peak_rush` | 93.68 [93.65, 93.72] | 93.66 [93.62, 93.69] | -0.02 [-0.04, -0.00] | 94.73 [94.70, 94.76] | +1.05 [+1.03, +1.07] |
| `pending_surge` | 93.02 [92.92, 93.12] | 93.33 [93.22, 93.44] | +0.31 [+0.22, +0.39] | 94.09 [94.01, 94.17] | +1.07 [+0.98, +1.16] |
| `psp_latency_spike` | 93.38 [93.31, 93.46] | 93.36 [93.27, 93.44] | -0.03 [-0.08, +0.02] | 94.21 [94.13, 94.30] | +0.83 [+0.77, +0.90] |
| `psp_partial_outage` | 93.16 [93.06, 93.26] | 93.22 [93.13, 93.32] | +0.06 [-0.03, +0.15] | 94.70 [94.62, 94.77] | +1.54 [+1.45, +1.62] |
| `slow_drift` | 93.64 [93.60, 93.68] | 93.63 [93.59, 93.67] | -0.01 [-0.03, +0.01] | 94.69 [94.65, 94.73] | +1.05 [+1.03, +1.07] |
| `upi_2025_03_replay` | 59.08 [58.93, 59.24] | 59.08 [58.91, 59.25] | -0.01 [-0.13, +0.12] | 74.31 [74.17, 74.44] | +15.22 [+15.06, +15.40] |

### H3: limits, peak load and resolution speed on `upi_2025_03_replay`

NPCI violations = auditor R4 + R5 counts per run. Peak calls/s = the most status calls one bank received in one second. Resolution = attempt creation until the router learned the final outcome (120 min = not within 2 h). † bypasses NPCI limits (not budget-matched).

| Policy | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations | Δ resolution p90 (min) | Δ resolved ≤ 10 min (pts) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 0.92 [0.91, 0.92] | 2.1 [2.0, 2.1] | 2.0 [2.0, 2.1] | 30.6 [29.7, 31.5] | 79.4 [79.2, 79.6] | 0 | -0.76 [-1.64, +0.14] | +0.24 [+0.04, +0.44] |
| `ts-pa+schedule+cascade` | 0.91 [0.91, 0.91] | 2.3 [2.2, 2.4] | 2.0 [2.0, 2.0] | 30.0 [29.3, 30.7] | 79.6 [79.4, 79.7] | 0 | -1.36 [-2.30, -0.46] | +0.42 [+0.20, +0.65] |
| `ts+schedule` | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.1, 2.1] | 31.4 [30.5, 32.3] | 79.1 [78.9, 79.3] | 0 | — | — |
| `ts-pa+voi` | 0.93 [0.92, 0.93] | 1.4 [1.3, 1.5] | 2.2 [2.2, 2.3] | 37.0 [35.8, 38.2] | 80.0 [79.7, 80.2] | 0 | +5.65 [+4.43, +6.89] | +0.83 [+0.58, +1.06] |
| `ts-pa+voi+cascade` | 0.83 [0.83, 0.84] | 1.3 [1.2, 1.4] | 2.2 [2.2, 2.2] | 41.7 [40.5, 42.9] | 79.5 [79.3, 79.7] | 0 | +10.32 [+9.20, +11.45] | +0.37 [+0.16, +0.59] |
| `ts+naive` † | 71.15 [70.22, 72.07] | 7.2 [7.0, 7.5] | 2.0 [2.0, 2.0] | 26.8 [26.2, 27.4] | 81.1 [81.0, 81.3] | 233773 [230852, 236740] | -4.57 [-5.46, -3.77] | +2.00 [+1.80, +2.20] |

### Headline: `ts+schedule` vs `ts-pa+voi`

![Success rate over time, pending_surge, equal check budget](charts/headline-holdout-pending_surge.png)

![Success rate over time, upi_2025_03_replay, equal check budget](charts/headline-holdout-upi_2025_03_replay.png)

Feedback-cost-aware routing (DESIGN §8.3): `-k<κ>` scores PSP p as θ̃ₚ − κ · ĉₚ, where ĉₚ is the estimated status checks per payment on p for the payment's bank: ĉ(p, b) = r̂(p, b) · k̂(p). r̂ is the decayed share of p's responses that were pending or timed out (15-min half-life; PSP-level prior 2% worth 50 responses, bank level pooled toward it with weight 10) and k̂ the decayed status checks sent per indeterminate attempt of p (60-min half-life, prior 1 check worth 20 attempts). The same penalty applies to the Monte Carlo propensity draws, so logged propensities stay exact. A κ variant draws the same random numbers as its family, so `-k0` decides exactly like it. κ values and estimator parameters were fixed before any run; no κ is selected from these results. Fees are the scenario's per-attempt PSP fees, so a cascade pays twice. Checks are spent by the resolver, so with the `schedule` resolver the check count is an outcome of routing, not a fixed budget.

### Trade-off: success vs status checks vs fees

All scenarios pooled: per seed, the plain average over scenarios (incident-window success over scenarios with incidents); 95% bootstrap CI over seeds.

| Policy | κ | Cascade | Success % | Incident-window success % | Checks / 1,000 intents | Fee / intent (paise) | Fee / successful intent (paise) | Cascaded intents % |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | — | no | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.23] | 23.3 [23.1, 23.4] | 141.17 [140.93, 141.39] | 150.96 [150.72, 151.19] | 0.00 |
| `ts-pa+schedule+cascade` | — | yes | 94.54 [94.53, 94.56] | 90.33 [90.28, 90.38] | 24.0 [23.8, 24.1] | 142.97 [142.76, 143.17] | 151.23 [151.02, 151.44] | 1.20 [1.19, 1.21] |
| `ts+schedule` | — | no | 93.52 [93.50, 93.54] | 85.17 [85.11, 85.22] | 23.5 [23.3, 23.6] | 140.80 [140.62, 140.98] | 150.57 [150.37, 150.75] | 0.00 |
| `ts-pa+voi` | — | no | 93.52 [93.51, 93.54] | 85.22 [85.17, 85.28] | 23.5 [23.3, 23.6] | 141.22 [141.09, 141.35] | 151.01 [150.87, 151.14] | 0.00 |
| `ts-pa+voi+cascade` | — | yes | 94.54 [94.52, 94.56] | 90.28 [90.23, 90.33] | 23.5 [23.3, 23.6] | 142.91 [142.77, 143.04] | 151.17 [151.03, 151.31] | 1.20 [1.19, 1.20] |
| `ts+naive` † | — | no | 93.52 [93.50, 93.54] | 85.15 [85.09, 85.21] | 1841.3 [1816.6, 1864.9] | 141.06 [140.84, 141.29] | 150.84 [150.60, 151.08] | 0.00 |

### Paired differences vs `ts-pa+schedule`

Mean per-seed difference, all scenarios pooled, with a 95% bootstrap CI over seeds. Positive success is better; negative checks and fees are cheaper.

| Policy | Δ success (pts) | Δ incident-window success (pts) | Δ checks / 1,000 intents | Δ fee / intent (paise) |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule+cascade` | +1.03 [+1.02, +1.04] | +5.16 [+5.10, +5.21] | +0.7 [+0.6, +0.8] | +1.81 [+1.53, +2.09] |
| `ts+schedule` | +0.00 [-0.01, +0.01] | -0.00 [-0.06, +0.05] | +0.2 [+0.1, +0.4] | -0.36 [-0.66, -0.07] |
| `ts-pa+voi` | +0.01 [-0.00, +0.01] | +0.05 [-0.00, +0.11] | +0.2 [+0.1, +0.3] | +0.05 [-0.17, +0.28] |
| `ts-pa+voi+cascade` | +1.02 [+1.01, +1.03] | +5.11 [+5.05, +5.16] | +0.2 [+0.1, +0.3] | +1.74 [+1.56, +1.93] |
| `ts+naive` † | +0.01 [-0.00, +0.01] | -0.02 [-0.08, +0.03] | +1818.1 [+1794.0, +1841.9] | -0.10 [-0.40, +0.20] |

### Trade-off on `pending_surge`

Per-run values; CI over seeds. Δ incident-window success is paired by seed against `ts-pa+schedule`.

| Policy | κ | Cascade | Success % | Incident-window success % | Checks / 1,000 intents | Fee / intent (paise) | Fee / successful intent (paise) | Cascaded intents % | Δ incident-window success (pts) |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | — | no | 93.85 [93.83, 93.87] | 93.25 [93.14, 93.35] | 23.1 [23.0, 23.3] | 141.80 [141.51, 142.08] | 151.10 [150.79, 151.39] | 0.00 | — |
| `ts-pa+schedule+cascade` | — | yes | 94.70 [94.68, 94.72] | 94.08 [94.00, 94.16] | 23.5 [23.3, 23.7] | 143.22 [142.94, 143.47] | 151.24 [150.95, 151.51] | 0.90 [0.90, 0.91] | +0.83 [+0.74, +0.93] |
| `ts+schedule` | — | no | 93.84 [93.82, 93.86] | 93.02 [92.92, 93.12] | 23.7 [23.5, 23.9] | 141.40 [141.17, 141.63] | 150.69 [150.45, 150.93] | 0.00 | -0.23 [-0.32, -0.14] |
| `ts-pa+voi` | — | no | 93.86 [93.83, 93.88] | 93.33 [93.22, 93.44] | 23.6 [23.5, 23.8] | 141.59 [141.34, 141.84] | 150.86 [150.60, 151.13] | 0.00 | +0.08 [-0.00, +0.16] |
| `ts-pa+voi+cascade` | — | yes | 94.70 [94.68, 94.72] | 94.09 [94.01, 94.17] | 23.6 [23.5, 23.8] | 143.27 [143.00, 143.53] | 151.29 [151.01, 151.56] | 0.90 [0.89, 0.91] | +0.84 [+0.76, +0.92] |
| `ts+naive` † | — | no | 93.84 [93.82, 93.86] | 93.01 [92.91, 93.11] | 1938.4 [1904.4, 1971.9] | 141.75 [141.49, 142.00] | 151.06 [150.78, 151.33] | 0.00 | -0.24 [-0.32, -0.15] |

### Trade-off on `upi_2025_03_replay`

Per-run values; CI over seeds. Δ incident-window success is paired by seed against `ts-pa+schedule`.

| Policy | κ | Cascade | Success % | Incident-window success % | Checks / 1,000 intents | Fee / intent (paise) | Fee / successful intent (paise) | Cascaded intents % | Δ incident-window success (pts) |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | — | no | 91.46 [91.44, 91.48] | 59.06 [58.90, 59.20] | 28.7 [28.5, 29.0] | 140.86 [140.50, 141.22] | 154.01 [153.64, 154.39] | 0.00 | — |
| `ts-pa+schedule+cascade` | — | yes | 93.31 [93.29, 93.34] | 74.38 [74.24, 74.52] | 31.7 [31.5, 31.9] | 144.91 [144.57, 145.24] | 155.29 [154.94, 155.65] | 2.75 [2.73, 2.76] | +15.33 [+15.15, +15.50] |
| `ts+schedule` | — | no | 91.46 [91.44, 91.49] | 59.08 [58.93, 59.24] | 29.0 [28.8, 29.2] | 140.57 [140.27, 140.85] | 153.70 [153.39, 154.01] | 0.00 | +0.03 [-0.10, +0.16] |
| `ts-pa+voi` | — | no | 91.46 [91.44, 91.48] | 59.08 [58.91, 59.25] | 29.0 [28.8, 29.2] | 141.10 [140.80, 141.40] | 154.27 [153.93, 154.60] | 0.00 | +0.02 [-0.10, +0.14] |
| `ts-pa+voi+cascade` | — | yes | 93.31 [93.29, 93.32] | 74.31 [74.17, 74.44] | 29.0 [28.8, 29.2] | 144.82 [144.52, 145.12] | 155.21 [154.89, 155.54] | 2.73 [2.72, 2.75] | +15.25 [+15.07, +15.44] |
| `ts+naive` † | — | no | 91.46 [91.44, 91.49] | 59.04 [58.88, 59.21] | 2230.3 [2200.5, 2260.3] | 140.77 [140.40, 141.13] | 153.91 [153.50, 154.30] | 0.00 | -0.02 [-0.18, +0.15] |

![Success vs status checks over κ](charts/key-results-holdout-tradeoff-checks.png)

![Success vs PSP fees over κ](charts/key-results-holdout-tradeoff-fees.png)

Per-scenario charts below show the first 5 policies listed.

### bank_degradation

bank-b declines and pends more on every PSP and its status API shrinks to 20% for 90 minutes.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.29 [93.27, 93.31] | 61.82 [61.52, 62.12] | 12.79 [12.76, 12.82] | 1.00 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 37.1 [35.9, 38.3] | 77.1 [76.9, 77.4] | 0 |
| `ts-pa+schedule+cascade` | 94.49 [94.47, 94.51] | 81.01 [80.79, 81.21] | 12.96 [12.93, 12.99] | 1.00 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 37.0 [35.8, 38.3] | 77.1 [76.8, 77.3] | 0 |
| `ts+schedule` | 93.29 [93.27, 93.31] | 61.87 [61.54, 62.19] | 12.79 [12.76, 12.82] | 1.00 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.5] | 36.7 [35.6, 37.9] | 77.1 [76.9, 77.3] | 0 |
| `ts-pa+voi` | 93.29 [93.27, 93.31] | 62.01 [61.62, 62.40] | 12.79 [12.76, 12.82] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 40.1 [38.9, 41.4] | 78.2 [78.0, 78.5] | 0 |
| `ts-pa+voi+cascade` | 94.48 [94.46, 94.50] | 80.80 [80.56, 81.04] | 12.95 [12.92, 12.98] | 0.98 [0.97, 0.98] | 1.0 | 2.6 [2.6, 2.6] | 39.7 [38.4, 41.0] | 78.2 [78.0, 78.5] | 0 |
| `ts+naive` † | 93.30 [93.27, 93.32] | 61.72 [61.39, 62.05] | 12.79 [12.76, 12.81] | 78.63 [77.42, 79.78] | 6.0 [5.8, 6.2] | 2.4 [2.3, 2.4] | 30.9 [30.1, 31.7] | 79.2 [79.0, 79.4] | 194343 [191247, 197376] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 10.6 [9.7, 11.5] | 92.5 [86.2, 99.3] | 4.00 |
| `ts-pa+schedule+cascade` | 100.0 | 8.4 [7.9, 8.9] | 88.9 [83.3, 94.9] | 4.02 [4.00, 4.06] |
| `ts+schedule` | 100.0 | 10.5 [9.5, 11.4] | 82.4 [77.9, 87.1] | 4.02 [4.00, 4.06] |
| `ts-pa+voi` | 100.0 | 10.9 [10.1, 11.7] | 88.2 [83.1, 93.5] | 4.00 |
| `ts-pa+voi+cascade` | 100.0 | 8.6 [7.8, 9.3] | 98.4 [89.9, 107.9] | 4.04 [4.00, 4.10] |
| `ts+naive` † | 100.0 | 10.8 [9.9, 11.7] | 89.9 [83.4, 97.6] | 4.06 [4.00, 4.14] |

![Success rate over time, bank_degradation](charts/key-results-holdout-bank_degradation.png)

### flapping

psp-b flaps for two hours: about 2 minutes broken in every 6.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.84 [93.82, 93.86] | 93.50 [93.44, 93.56] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 [1.9, 2.1] | 2.5 [2.5, 2.5] | 37.9 [36.6, 39.2] | 76.9 [76.7, 77.2] | 0 |
| `ts-pa+schedule+cascade` | 94.74 [94.72, 94.76] | 94.70 [94.65, 94.75] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.2 [36.8, 39.6] | 76.7 [76.4, 77.0] | 0 |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.52 [93.45, 93.58] | 12.86 [12.84, 12.89] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.1 [37.8, 40.3] | 76.8 [76.6, 77.1] | 0 |
| `ts-pa+voi` | 93.85 [93.83, 93.87] | 93.51 [93.46, 93.56] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 40.1 [39.0, 41.3] | 78.2 [77.9, 78.4] | 0 |
| `ts-pa+voi+cascade` | 94.73 [94.71, 94.75] | 94.72 [94.67, 94.77] | 12.99 [12.96, 13.02] | 1.00 [0.99, 1.01] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 40.7 [39.4, 42.0] | 78.2 [77.9, 78.4] | 0 |
| `ts+naive` † | 93.85 [93.83, 93.87] | 93.54 [93.48, 93.60] | 12.86 [12.83, 12.89] | 79.40 [78.26, 80.58] | 5.2 [5.0, 5.3] | 2.4 [2.4, 2.4] | 32.1 [31.2, 32.9] | 78.9 [78.6, 79.1] | 183148 [180375, 185995] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 8.5 [7.0, 10.2] | 28.5 [23.1, 35.8] | 0.00 |
| `ts-pa+schedule+cascade` | 100.0 | 6.5 [5.4, 7.6] | 28.7 [25.5, 31.9] | 0.00 |
| `ts+schedule` | 100.0 | 8.7 [6.9, 10.6] | 27.0 [23.8, 30.5] | 0.02 [0.00, 0.06] |
| `ts-pa+voi` | 100.0 | 7.0 [5.8, 8.3] | 28.4 [25.3, 31.6] | 0.00 |
| `ts-pa+voi+cascade` | 100.0 | 7.8 [6.1, 9.6] | 26.5 [23.3, 29.7] | 0.00 |
| `ts+naive` † | 100.0 | 8.6 [7.1, 10.2] | 25.9 [22.7, 30.2] | 0.02 [0.00, 0.06] |

![Success rate over time, flapping](charts/key-results-holdout-flapping.png)

### peak_rush

Traffic rises 2.5x for two hours in the evening peak; psp-c strains under the load.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.83 [93.81, 93.85] | 93.66 [93.63, 93.70] | 15.75 [15.71, 15.78] | 1.01 [1.00, 1.01] | 2.1 [2.0, 2.2] | 2.5 [2.5, 2.5] | 38.5 [37.3, 39.5] | 76.8 [76.6, 77.0] | 0 |
| `ts-pa+schedule+cascade` | 94.74 [94.73, 94.76] | 94.74 [94.71, 94.77] | 15.91 [15.88, 15.95] | 1.01 [1.01, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.7 [37.5, 40.0] | 76.7 [76.4, 76.9] | 0 |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.68 [93.65, 93.71] | 15.75 [15.71, 15.78] | 1.01 [1.01, 1.02] | 2.1 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.6 [37.7, 39.5] | 76.7 [76.5, 76.9] | 0 |
| `ts-pa+voi` | 93.83 [93.81, 93.85] | 93.66 [93.62, 93.69] | 15.75 [15.72, 15.79] | 1.01 [1.00, 1.02] | 1.1 [1.0, 1.2] | 2.6 [2.6, 2.6] | 41.5 [40.3, 42.6] | 78.0 [77.8, 78.2] | 0 |
| `ts-pa+voi+cascade` | 94.75 [94.73, 94.76] | 94.73 [94.70, 94.76] | 15.91 [15.88, 15.95] | 1.00 [1.00, 1.01] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 41.5 [40.4, 42.8] | 78.0 [77.8, 78.2] | 0 |
| `ts+naive` † | 93.84 [93.82, 93.85] | 93.66 [93.63, 93.70] | 15.76 [15.72, 15.79] | 79.96 [78.85, 81.02] | 6.5 [6.3, 6.8] | 2.4 [2.4, 2.4] | 32.0 [31.4, 32.7] | 78.9 [78.7, 79.1] | 224551 [221575, 227486] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 96.0 [90.0, 100.0] | 34.7 [29.0, 40.9] | 17.7 [12.9, 23.3] | 0.00 |
| `ts-pa+schedule+cascade` | 96.0 [90.0, 100.0] | 38.2 [32.6, 44.4] | 17.7 [12.9, 23.0] | 0.00 |
| `ts+schedule` | 96.0 [90.0, 100.0] | 34.9 [30.2, 40.0] | 15.3 [11.3, 19.7] | 0.00 |
| `ts-pa+voi` | 88.0 [78.0, 96.0] | 33.7 [29.2, 38.3] | 15.1 [11.2, 19.2] | 0.00 |
| `ts-pa+voi+cascade` | 94.0 [86.0, 100.0] | 37.4 [31.6, 44.0] | 13.1 [9.7, 16.6] | 0.02 [0.00, 0.06] |
| `ts+naive` † | 90.0 [82.0, 98.0] | 41.3 [35.5, 47.3] | 23.3 [17.5, 29.7] | 0.00 |

![Success rate over time, peak_rush](charts/key-results-holdout-peak_rush.png)

### pending_surge

psp-b's UPI attempts go pending instead of failing for 75 minutes; most pending ones fail, very slowly.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.85 [93.83, 93.87] | 93.25 [93.14, 93.35] | 12.86 [12.83, 12.89] | 1.02 [1.02, 1.03] | 2.0 | 2.6 [2.6, 2.6] | 41.1 [39.7, 42.5] | 76.2 [75.9, 76.4] | 0 |
| `ts-pa+schedule+cascade` | 94.70 [94.68, 94.72] | 94.08 [94.00, 94.16] | 12.99 [12.96, 13.02] | 1.03 [1.02, 1.03] | 2.0 [1.9, 2.1] | 2.6 [2.6, 2.7] | 41.4 [39.9, 43.0] | 75.9 [75.6, 76.1] | 0 |
| `ts+schedule` | 93.84 [93.82, 93.86] | 93.02 [92.92, 93.12] | 12.86 [12.84, 12.89] | 1.03 [1.03, 1.04] | 2.0 [2.0, 2.1] | 2.7 [2.6, 2.7] | 42.7 [41.4, 44.1] | 75.7 [75.5, 75.9] | 0 |
| `ts-pa+voi` | 93.86 [93.83, 93.88] | 93.33 [93.22, 93.44] | 12.87 [12.84, 12.90] | 1.04 [1.03, 1.05] | 1.1 [1.0, 1.1] | 2.7 [2.7, 2.7] | 43.3 [42.0, 44.7] | 77.4 [77.1, 77.6] | 0 |
| `ts-pa+voi+cascade` | 94.70 [94.68, 94.72] | 94.09 [94.01, 94.17] | 12.99 [12.96, 13.02] | 1.04 [1.03, 1.05] | 1.0 [1.0, 1.1] | 2.7 [2.7, 2.7] | 43.1 [41.7, 44.4] | 77.3 [77.1, 77.6] | 0 |
| `ts+naive` † | 93.84 [93.82, 93.86] | 93.01 [92.92, 93.11] | 12.86 [12.84, 12.89] | 85.27 [83.87, 86.64] | 5.4 [5.2, 5.6] | 2.5 [2.5, 2.5] | 35.1 [34.2, 35.9] | 77.8 [77.6, 78.1] | 202447 [198969, 205792] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 78.0 [66.0, 88.0] | 27.2 [23.1, 31.8] | 25.3 [18.9, 32.2] | 0.00 |
| `ts-pa+schedule+cascade` | 82.0 [70.0, 92.0] | 29.5 [25.2, 34.1] | 30.6 [24.9, 36.5] | 0.00 |
| `ts+schedule` | 98.0 [94.0, 100.0] | 16.0 [14.1, 18.7] | 36.9 [31.2, 42.8] | 0.02 [0.00, 0.06] |
| `ts-pa+voi` | 92.0 [84.0, 98.0] | 32.9 [28.3, 38.0] | 33.9 [28.6, 39.4] | 0.02 [0.00, 0.06] |
| `ts-pa+voi+cascade` | 88.0 [78.0, 96.0] | 27.6 [24.3, 30.8] | 30.9 [25.1, 37.1] | 0.00 |
| `ts+naive` † | 98.0 [94.0, 100.0] | 15.3 [12.7, 18.3] | 32.4 [26.6, 38.7] | 0.00 |

![Success rate over time, pending_surge](charts/key-results-holdout-pending_surge.png)

### psp_latency_spike

psp-a answers ten times slower and times out more often for an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.85 [93.83, 93.87] | 93.35 [93.27, 93.43] | 12.86 [12.83, 12.89] | 0.98 [0.98, 0.99] | 2.0 | 2.4 [2.4, 2.4] | 36.2 [34.9, 37.4] | 77.5 [77.2, 77.7] | 0 |
| `ts-pa+schedule+cascade` | 94.71 [94.69, 94.73] | 94.27 [94.19, 94.34] | 12.99 [12.96, 13.02] | 0.99 [0.99, 1.00] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.5] | 36.7 [35.6, 37.8] | 77.2 [77.0, 77.4] | 0 |
| `ts+schedule` | 93.86 [93.84, 93.88] | 93.38 [93.31, 93.46] | 12.87 [12.84, 12.90] | 0.99 [0.98, 0.99] | 2.0 [2.0, 2.1] | 2.4 [2.4, 2.4] | 36.7 [35.5, 38.0] | 77.3 [77.1, 77.6] | 0 |
| `ts-pa+voi` | 93.86 [93.84, 93.88] | 93.36 [93.27, 93.44] | 12.87 [12.84, 12.90] | 0.99 [0.98, 1.00] | 1.0 [1.0, 1.1] | 2.5 [2.5, 2.5] | 38.1 [36.8, 39.6] | 78.8 [78.5, 79.0] | 0 |
| `ts-pa+voi+cascade` | 94.70 [94.68, 94.72] | 94.21 [94.13, 94.30] | 12.99 [12.96, 13.01] | 0.98 [0.97, 0.99] | 1.0 [1.0, 1.1] | 2.5 [2.5, 2.5] | 39.5 [38.4, 40.6] | 78.5 [78.3, 78.7] | 0 |
| `ts+naive` † | 93.87 [93.84, 93.89] | 93.39 [93.32, 93.46] | 12.87 [12.84, 12.90] | 77.54 [76.32, 78.73] | 5.1 [4.9, 5.3] | 2.3 [2.3, 2.3] | 30.7 [29.9, 31.5] | 79.4 [79.2, 79.7] | 184145 [181249, 187056] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 11.4 [10.1, 12.7] | 22.1 [19.6, 24.8] | 0.00 |
| `ts-pa+schedule+cascade` | 100.0 | 11.5 [10.0, 13.1] | 27.3 [22.7, 32.4] | 0.00 |
| `ts+schedule` | 100.0 | 13.7 [11.9, 15.7] | 20.9 [19.0, 22.9] | 0.00 |
| `ts-pa+voi` | 100.0 | 11.2 [9.9, 12.5] | 27.6 [23.1, 33.0] | 0.00 |
| `ts-pa+voi+cascade` | 100.0 | 12.6 [11.0, 14.2] | 24.1 [20.8, 27.8] | 0.00 |
| `ts+naive` † | 100.0 | 13.1 [11.7, 14.5] | 22.3 [20.1, 24.6] | 0.00 |

![Success rate over time, psp_latency_spike](charts/key-results-holdout-psp_latency_spike.png)

### psp_partial_outage

psp-a fails 45% of UPI attempts for 70 minutes in the evening peak, with 5-minute ramps.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.84 [93.82, 93.86] | 93.12 [93.03, 93.21] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.1 [36.9, 39.4] | 76.8 [76.6, 77.1] | 0 |
| `ts-pa+schedule+cascade` | 94.74 [94.72, 94.75] | 94.75 [94.68, 94.82] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.5 [37.3, 39.8] | 76.8 [76.5, 77.0] | 0 |
| `ts+schedule` | 93.85 [93.83, 93.87] | 93.16 [93.06, 93.26] | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.2 [37.9, 40.5] | 76.7 [76.5, 77.0] | 0 |
| `ts-pa+voi` | 93.85 [93.83, 93.87] | 93.22 [93.13, 93.31] | 12.86 [12.83, 12.89] | 1.01 [1.01, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 41.0 [39.7, 42.3] | 78.1 [77.8, 78.4] | 0 |
| `ts-pa+voi+cascade` | 94.74 [94.72, 94.76] | 94.70 [94.62, 94.77] | 12.99 [12.96, 13.02] | 1.00 [0.99, 1.01] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.7] | 41.2 [39.8, 42.7] | 78.0 [77.7, 78.3] | 0 |
| `ts+naive` † | 93.85 [93.83, 93.87] | 93.19 [93.10, 93.28] | 12.87 [12.84, 12.90] | 79.41 [78.18, 80.67] | 5.0 [4.8, 5.2] | 2.4 [2.4, 2.4] | 32.1 [31.3, 32.9] | 78.9 [78.6, 79.1] | 184540 [181755, 187301] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 8.9 [7.7, 10.2] | 20.0 [17.0, 23.0] | 0.00 |
| `ts-pa+schedule+cascade` | 98.0 [94.0, 100.0] | 12.5 [10.4, 14.9] | 17.6 [14.9, 20.3] | 0.00 |
| `ts+schedule` | 98.0 [94.0, 100.0] | 13.1 [10.7, 15.8] | 18.8 [15.8, 21.7] | 0.00 |
| `ts-pa+voi` | 100.0 | 10.4 [9.2, 11.7] | 20.3 [17.0, 23.6] | 0.00 |
| `ts-pa+voi+cascade` | 100.0 | 9.0 [7.8, 10.4] | 21.5 [17.5, 25.5] | 0.02 [0.00, 0.06] |
| `ts+naive` † | 96.0 [90.0, 100.0] | 13.3 [11.1, 15.9] | 18.0 [15.3, 20.7] | 0.00 |

![Success rate over time, psp_partial_outage](charts/key-results-holdout-psp_partial_outage.png)

### quiet_day

No incidents: a weekend-shaped day (later morning, heavier evening), for measuring false alarms.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.89 [93.87, 93.91] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.8 [37.5, 40.2] | 76.8 [76.6, 77.1] | 0 |
| `ts-pa+schedule+cascade` | 94.74 [94.71, 94.76] | — | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.6 [37.3, 39.8] | 76.9 [76.6, 77.1] | 0 |
| `ts+schedule` | 93.89 [93.87, 93.91] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 39.7 [38.4, 41.0] | 76.6 [76.3, 76.9] | 0 |
| `ts-pa+voi` | 93.90 [93.88, 93.92] | — | 12.87 [12.84, 12.90] | 1.01 [1.00, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.7] | 40.8 [39.6, 42.0] | 78.0 [77.8, 78.3] | 0 |
| `ts-pa+voi+cascade` | 94.74 [94.72, 94.76] | — | 12.99 [12.96, 13.02] | 1.00 [0.99, 1.01] | 1.0 | 2.6 [2.6, 2.7] | 40.9 [39.3, 42.5] | 77.9 [77.6, 78.2] | 0 |
| `ts+naive` † | 93.89 [93.87, 93.91] | — | 12.87 [12.84, 12.90] | 78.75 [77.64, 79.87] | 5.2 [5.0, 5.4] | 2.4 [2.4, 2.4] | 31.8 [31.0, 32.7] | 79.0 [78.8, 79.2] | 183045 [180540, 185502] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | — | — | — | 0.00 |
| `ts-pa+schedule+cascade` | — | — | — | 0.00 |
| `ts+schedule` | — | — | — | 0.00 |
| `ts-pa+voi` | — | — | — | 0.00 |
| `ts-pa+voi+cascade` | — | — | — | 0.00 |
| `ts+naive` † | — | — | — | 0.02 [0.00, 0.06] |

![Success rate over time, quiet_day](charts/key-results-holdout-quiet_day.png)

### slow_drift

psp-d degrades slowly over four hours to +18% technical declines and +3% pending, then recovers.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 93.80 [93.79, 93.82] | 93.63 [93.59, 93.67] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 [2.0, 2.1] | 2.5 [2.5, 2.6] | 38.8 [37.4, 40.1] | 76.8 [76.5, 77.0] | 0 |
| `ts-pa+schedule+cascade` | 94.72 [94.71, 94.74] | 94.70 [94.67, 94.73] | 12.99 [12.96, 13.02] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.2 [37.0, 39.4] | 76.8 [76.5, 77.0] | 0 |
| `ts+schedule` | 93.81 [93.79, 93.83] | 93.64 [93.60, 93.68] | 12.86 [12.83, 12.89] | 1.01 [1.00, 1.01] | 2.0 | 2.5 [2.5, 2.6] | 38.3 [37.1, 39.6] | 76.8 [76.5, 77.0] | 0 |
| `ts-pa+voi` | 93.81 [93.79, 93.83] | 93.63 [93.59, 93.67] | 12.86 [12.83, 12.89] | 1.01 [1.01, 1.02] | 1.0 [1.0, 1.1] | 2.6 [2.6, 2.6] | 41.2 [39.7, 42.8] | 78.2 [77.9, 78.4] | 0 |
| `ts-pa+voi+cascade` | 94.73 [94.71, 94.75] | 94.69 [94.66, 94.72] | 12.99 [12.96, 13.02] | 1.00 [1.00, 1.01] | 1.0 | 2.6 [2.6, 2.7] | 41.9 [40.5, 43.3] | 77.8 [77.6, 78.1] | 0 |
| `ts+naive` † | 93.82 [93.80, 93.84] | 93.63 [93.60, 93.67] | 12.86 [12.83, 12.89] | 78.94 [77.66, 80.22] | 5.0 [4.8, 5.2] | 2.4 [2.4, 2.4] | 31.5 [30.5, 32.4] | 79.0 [78.8, 79.3] | 186487 [183517, 189529] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 75.8 [71.5, 80.4] | 18.7 [15.9, 21.7] | 0.00 |
| `ts-pa+schedule+cascade` | 100.0 | 66.8 [61.9, 72.1] | 19.8 [15.4, 25.4] | 0.00 |
| `ts+schedule` | 100.0 | 78.2 [72.6, 84.2] | 18.0 [14.9, 21.3] | 0.00 |
| `ts-pa+voi` | 100.0 | 71.7 [66.6, 76.9] | 18.0 [15.1, 21.2] | 0.00 |
| `ts-pa+voi+cascade` | 100.0 | 71.5 [66.5, 76.9] | 21.5 [18.2, 25.1] | 0.00 |
| `ts+naive` † | 100.0 | 71.0 [66.0, 75.9] | 17.3 [14.6, 20.2] | 0.00 |

![Success rate over time, slow_drift](charts/key-results-holdout-slow_drift.png)

### upi_2025_03_replay

Approximate replay of the March 2025 UPI disruption: UPI success near 50-60% for about an hour in the evening.

| Policy | Success % | Incident-window success % | GMV (₹ cr) | Checks per indeterminate | Peak calls/s, one bank | Resolution p50 (min) | Resolution p90 (min) | Resolved ≤ 10 min % | NPCI violations |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 91.46 [91.44, 91.48] | 59.06 [58.90, 59.21] | 12.70 [12.67, 12.73] | 0.92 [0.91, 0.92] | 2.1 [2.0, 2.1] | 2.0 [2.0, 2.1] | 30.6 [29.7, 31.5] | 79.4 [79.2, 79.6] | 0 |
| `ts-pa+schedule+cascade` | 93.31 [93.29, 93.34] | 74.38 [74.24, 74.52] | 12.90 [12.87, 12.92] | 0.91 [0.91, 0.91] | 2.3 [2.2, 2.4] | 2.0 [2.0, 2.0] | 30.0 [29.3, 30.7] | 79.6 [79.4, 79.7] | 0 |
| `ts+schedule` | 91.46 [91.44, 91.49] | 59.08 [58.93, 59.24] | 12.71 [12.68, 12.74] | 0.92 [0.92, 0.93] | 2.0 [2.0, 2.1] | 2.1 [2.1, 2.1] | 31.4 [30.5, 32.3] | 79.1 [78.9, 79.3] | 0 |
| `ts-pa+voi` | 91.46 [91.44, 91.48] | 59.08 [58.91, 59.25] | 12.70 [12.67, 12.73] | 0.93 [0.92, 0.93] | 1.4 [1.3, 1.5] | 2.2 [2.2, 2.3] | 37.0 [35.8, 38.2] | 80.0 [79.7, 80.2] | 0 |
| `ts-pa+voi+cascade` | 93.31 [93.29, 93.32] | 74.31 [74.17, 74.44] | 12.90 [12.86, 12.93] | 0.83 [0.83, 0.84] | 1.3 [1.2, 1.4] | 2.2 [2.2, 2.2] | 41.7 [40.5, 42.9] | 79.5 [79.3, 79.7] | 0 |
| `ts+naive` † | 91.46 [91.44, 91.49] | 59.04 [58.88, 59.20] | 12.71 [12.68, 12.73] | 71.15 [70.22, 72.07] | 7.2 [7.0, 7.5] | 2.0 [2.0, 2.0] | 26.8 [26.2, 27.4] | 81.1 [81.0, 81.3] | 233773 [230852, 236740] |

| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |
| --- | ---: | ---: | ---: | ---: |
| `ts-pa+schedule` | 100.0 | 5.6 [5.4, 5.8] | 180.4 [180.2, 180.5] | 0.02 [0.00, 0.06] |
| `ts-pa+schedule+cascade` | 100.0 | 5.2 [5.0, 5.4] | 180.3 [180.0, 180.5] | 0.00 |
| `ts+schedule` | 100.0 | 5.7 [5.5, 5.8] | 180.2 [179.7, 180.5] | 0.02 [0.00, 0.06] |
| `ts-pa+voi` | 100.0 | 5.6 [5.4, 5.8] | 180.5 | 0.00 |
| `ts-pa+voi+cascade` | 100.0 | 5.4 [5.2, 5.5] | 180.5 | 0.00 |
| `ts+naive` † | 100.0 | 5.8 [5.6, 6.0] | 180.3 [179.9, 180.5] | 0.02 [0.00, 0.06] |

![Success rate over time, upi_2025_03_replay](charts/key-results-holdout-upi_2025_03_replay.png)

<!-- END GENERATED key-results-holdout -->
