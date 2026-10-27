# Validation on psf/black: cutoff 2024-01-01

Scores use only commits before 2024-01-01 (cutoff commit `db9c592967`), weights from config/weights.json (churn 0.4, ownership 0.3, coupling 0.3), untuned. Outcome: distinct bug issues closed 2024-01-01 .. 2026-10-27 whose merged fix PR touched the file.

**Files: 50** (scored by `risk.py --until 2024-01-01` and present at the cutoff).

## Outcome: `black_bugs.csv` (labels: T: bug)

- Bug issues found: 290; linked to a merged PR: 146 (**50.3% linking rate**)
- Bug fixes counted on these 50 files: 205 (file × issue); files with ≥ 1 fix: 25 of 50
- Random ranking: expected top-10 hit rate 5.0/10, expected share of fixes in top 10: 20%

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.80 | 4.0e-12 | [0.63, 0.90] | 0.76 | 1.0e-10 | 10/10 | 83% |
| churn | 0.79 | 6.4e-12 | [0.63, 0.89] | 0.78 | 1.9e-11 | 10/10 | 74% |
| ownership | 0.68 | 6.7e-08 | [0.50, 0.80] | 0.42 | 0.002 | 10/10 | 44% |
| coupling | 0.84 | 3.5e-14 | [0.70, 0.93] | 0.73 | 2.2e-09 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.47 | 6.1e-04 | [0.19, 0.72] | -0.08 | 0.559 | 4/10 | 45% |

Partial Spearman, risk vs bug fixes controlling for size: **ρ = 0.78** (p = 4.4e-11, df = 47)

All bug-CSV paths match a file in the validation set.

## Outcome: `black_bugs_wide.csv` (labels: T: bug,C: crash,C: invalid code,C: unstable formatting)

- Bug issues found: 293; linked to a merged PR: 149 (**50.9% linking rate**)
- Bug fixes counted on these 50 files: 208 (file × issue); files with ≥ 1 fix: 25 of 50
- Random ranking: expected top-10 hit rate 5.0/10, expected share of fixes in top 10: 20%

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.80 | 4.0e-12 | [0.63, 0.90] | 0.76 | 2.2e-10 | 10/10 | 83% |
| churn | 0.79 | 6.4e-12 | [0.63, 0.89] | 0.77 | 5.3e-11 | 10/10 | 73% |
| ownership | 0.68 | 6.7e-08 | [0.50, 0.80] | 0.42 | 0.003 | 10/10 | 44% |
| coupling | 0.84 | 3.5e-14 | [0.70, 0.93] | 0.72 | 3.5e-09 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.47 | 6.1e-04 | [0.19, 0.72] | -0.08 | 0.562 | 4/10 | 45% |

Partial Spearman, risk vs bug fixes controlling for size: **ρ = 0.78** (p = 4.4e-11, df = 47)

All bug-CSV paths match a file in the validation set.

## Method notes

- Signals are the 0..1 values risk.py feeds into the score (capped at the 95th percentile), so several files can tie at 1.0; Spearman uses average ranks.
- Top-10 ties are broken by path; "tied at cut" counts files sharing the 10th value, where the hit count partly depends on that arbitrary order.
- Size is non-blank lines at the cutoff commit.
- Bootstrap: 10000 resamples of files, seed 0, percentile interval.
- Partial Spearman: Pearson partial correlation on ranks, t-test with n − 3 df.

## Caveats

- **~50% linking**: about half of the bug issues have no merged PR we could find, so the outcome is an undercount and may be biased toward fixes that follow GitHub's linking conventions.
- **Small sample**: 50 files. Confidence intervals are wide; p-values are rough and the files are not independent (fixes often touch several of them together).
- **File splits are not tracked**: rename tracking follows moves, not splits, so history of code that moved into a new file stays with the old one, and files created after the cutoff are left out entirely.
- **Size outliers**: the largest scored files are `profiling/dict_huge.py` (41440 lines), `profiling/list_huge.py` (22431 lines), `profiling/dict_big.py` (8001 lines). If these are data or benchmark files, they dominate Pearson for size; the rank-based measures are less affected. They are kept because risk.py scores them.
- One repository, one cutoff; the weights are provisional and were not tuned here.
