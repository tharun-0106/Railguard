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

Performance: 24 simulated hours, about 1M intents and 2.0M events, run in 1.4–1.7 s of wall time on the dev machine (Windows 11, Temurin 21.0.13). The results SHA-256 is identical across reruns with the same seed and differs between seeds.

**Sources.** The target bands are the approximations in DESIGN §6, which are based on public reporting of UPI decline and pending rates. Specific citations are still to be added here. The PSP and bank parameters are synthetic, chosen to meet the targets, and do not describe any real institution. Bootstrap CIs are not reported for calibration; they arrive with the experiment runner.
