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
