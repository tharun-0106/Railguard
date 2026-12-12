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
