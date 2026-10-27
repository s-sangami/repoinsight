# Validation on psf/black: cutoff 2024-01-01

## Summary

Risk scores built only from commits before 2024-01-01 (cutoff commit `db9c592967`; weights churn 0.4, ownership 0.3, coupling 0.3, untuned) rank the 50 scored files that existed then. The outcome is the number of distinct bug issues per file whose merged fix PR touched it after the cutoff.

**Main result:** risk vs bug fixes has Spearman ρ = 0.80 (95% CI [0.63, 0.90]); 10 of its top 10 files had a bug fix (random: 5.0) and they hold 83% of all fixes (random: 20%). Controlling for size, ρ = 0.78. The wide label set gives ρ = 0.80.

**Caveats:**

- **~50% linking** (146/290 = 50.3% for `T: bug`): about half of bug issues have no merged PR we could find, so the outcome is an undercount and may favour fixes that follow GitHub's linking conventions.
- **Small sample**: 50 files. Intervals are wide and the files are not independent (one fix often touches several).
- **File splits are not tracked**: rename tracking follows moves, not splits, so code moved into a new file keeps its history in the old one, and files created after the cutoff are left out.
- One repository; weights are provisional and were not tuned. The secondary analyses below are supplementary and do not change the main result.

## Main result

### `black_bugs.csv` (labels: T: bug)

- Bug issues found: 290; linked to a merged PR: 146 (**50.3% linking rate**)
- Fixes counted on these 50 files: 205 (file × issue); files with ≥ 1 fix: 25 of 50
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

### `black_bugs_wide.csv` (labels: T: bug,C: crash,C: invalid code,C: unstable formatting)

- Bug issues found: 293; linked to a merged PR: 149 (**50.9% linking rate**)
- Fixes counted on these 50 files: 208 (file × issue); files with ≥ 1 fix: 25 of 50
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

## Secondary analyses

Everything below is supplementary; the main result above is unchanged by it.

### A. Activity baseline (a ceiling, not a fair predictor)

Commits per file **after** the cutoff, added as a predictor. It uses future data, so it shows how far an activity-only ranking could go with hindsight; it is not available at the cutoff.

**`black_bugs.csv`**

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.80 | 4.0e-12 | [0.63, 0.90] | 0.76 | 1.0e-10 | 10/10 | 83% |
| churn | 0.79 | 6.4e-12 | [0.63, 0.89] | 0.78 | 1.9e-11 | 10/10 | 74% |
| ownership | 0.68 | 6.7e-08 | [0.50, 0.80] | 0.42 | 0.002 | 10/10 | 44% |
| coupling | 0.84 | 3.5e-14 | [0.70, 0.93] | 0.73 | 2.2e-09 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.47 | 6.1e-04 | [0.19, 0.72] | -0.08 | 0.559 | 4/10 | 45% |
| activity (future) | 0.89 | 6.5e-18 | [0.79, 0.94] | 0.97 | 1.4e-29 | 10/10 | 82% |

Takeaway: future activity reaches ρ = 0.89 against risk's 0.80 (10/10 hits, 82% of fixes in its top 10).

**`black_bugs_wide.csv`**

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.80 | 4.0e-12 | [0.63, 0.90] | 0.76 | 2.2e-10 | 10/10 | 83% |
| churn | 0.79 | 6.4e-12 | [0.63, 0.89] | 0.77 | 5.3e-11 | 10/10 | 73% |
| ownership | 0.68 | 6.7e-08 | [0.50, 0.80] | 0.42 | 0.003 | 10/10 | 44% |
| coupling | 0.84 | 3.5e-14 | [0.70, 0.93] | 0.72 | 3.5e-09 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.47 | 6.1e-04 | [0.19, 0.72] | -0.08 | 0.562 | 4/10 | 45% |
| activity (future) | 0.89 | 6.5e-18 | [0.79, 0.94] | 0.96 | 1.4e-28 | 10/10 | 83% |

Takeaway: future activity reaches ρ = 0.89 against risk's 0.80 (10/10 hits, 83% of fixes in its top 10).

### B. Circularity check (fix PRs touching ≤ 5 scored files)

A bug counts against a file only through PRs that changed at most 5 scored files, so broad multi-file PRs (which favour files that change together) cannot drive the result.

**`black_bugs.csv`**: 189 fixes remain of 205; files with ≥ 1 fix: 23 of 50

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.75 | 4.0e-10 | [0.55, 0.87] | 0.75 | 3.3e-10 | 10/10 | 84% |
| churn | 0.75 | 5.0e-10 | [0.56, 0.86] | 0.77 | 5.2e-11 | 10/10 | 75% |
| ownership | 0.62 | 1.3e-06 | [0.42, 0.77] | 0.41 | 0.003 | 9/10 | 44% |
| coupling | 0.78 | 2.9e-11 | [0.60, 0.90] | 0.71 | 6.5e-09 | 9/10 (3 tied at cut) | 74% |
| size (LOC) | 0.48 | 4.2e-04 | [0.21, 0.72] | -0.08 | 0.575 | 4/10 | 46% |

Takeaway: risk ρ = 0.75 (main 0.80); coupling ρ = 0.78 (main 0.84).

**`black_bugs_wide.csv`**: 192 fixes remain of 208; files with ≥ 1 fix: 23 of 50

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.75 | 4.0e-10 | [0.55, 0.87] | 0.74 | 6.8e-10 | 10/10 | 84% |
| churn | 0.75 | 5.0e-10 | [0.56, 0.86] | 0.76 | 1.4e-10 | 10/10 | 74% |
| ownership | 0.62 | 1.3e-06 | [0.42, 0.77] | 0.40 | 0.004 | 9/10 | 45% |
| coupling | 0.78 | 2.9e-11 | [0.60, 0.90] | 0.71 | 9.9e-09 | 9/10 (3 tied at cut) | 74% |
| size (LOC) | 0.48 | 4.2e-04 | [0.21, 0.72] | -0.08 | 0.578 | 4/10 | 46% |

Takeaway: risk ρ = 0.75 (main 0.80); coupling ρ = 0.78 (main 0.84).

### C. Sensitivity: `profiling/` files removed

Those files are dropped from the evaluation set; scores are not recomputed (the 95th-percentile caps stay as in the main run).

**`black_bugs.csv`**: 43 files, 25 with a fix, 205 fixes

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.81 | 5.7e-11 | [0.63, 0.91] | 0.76 | 4.5e-09 | 10/10 | 83% |
| churn | 0.79 | 3.4e-10 | [0.60, 0.90] | 0.78 | 9.8e-10 | 10/10 | 74% |
| ownership | 0.65 | 2.8e-06 | [0.45, 0.79] | 0.39 | 0.011 | 10/10 | 44% |
| coupling | 0.82 | 2.7e-11 | [0.66, 0.92] | 0.71 | 8.0e-08 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.83 | 4.7e-12 | [0.72, 0.89] | 0.70 | 1.6e-07 | 10/10 | 60% |

Takeaway: size Pearson r -0.08 → 0.70, size ρ 0.47 → 0.83; risk ρ 0.80 → 0.81.

**`black_bugs_wide.csv`**: 43 files, 25 with a fix, 208 fixes

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.81 | 5.7e-11 | [0.63, 0.91] | 0.75 | 8.5e-09 | 10/10 | 83% |
| churn | 0.79 | 3.4e-10 | [0.60, 0.90] | 0.76 | 2.4e-09 | 10/10 | 73% |
| ownership | 0.65 | 2.8e-06 | [0.45, 0.79] | 0.38 | 0.011 | 10/10 | 44% |
| coupling | 0.82 | 2.7e-11 | [0.66, 0.92] | 0.71 | 1.1e-07 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.83 | 4.7e-12 | [0.72, 0.89] | 0.69 | 2.7e-07 | 10/10 | 60% |

Takeaway: size Pearson r -0.08 → 0.69, size ρ 0.47 → 0.83; risk ρ 0.80 → 0.81.

### D. Difference tests (paired bootstrap, 95% interval)

Spearman(risk) − Spearman(other), resampling files together (10000 draws). An interval containing 0 means no detectable difference.

| Outcome | Comparison | Difference | 95% interval | Excludes 0? |
|---|---|---|---|---|
| `black_bugs.csv` | risk − churn | +0.005 | [-0.035, +0.050] | no |
| `black_bugs.csv` | risk − coupling | -0.039 | [-0.144, +0.045] | no |
| `black_bugs_wide.csv` | risk − churn | +0.005 | [-0.035, +0.050] | no |
| `black_bugs_wide.csv` | risk − coupling | -0.039 | [-0.144, +0.045] | no |

Takeaway (`T: bug`): risk − churn +0.00 [-0.04, +0.05]; risk − coupling -0.04 [-0.14, +0.04].

### E. AUC and share of fixes in the top 5 / 10 / 15

AUC: probability that a file with ≥ 1 bug fix outranks one without (0.5 = chance). Random ranking puts 5/n, 10/n and 15/n of the fixes in those tops.

**`black_bugs.csv`**

| Predictor | AUC | Top 5 | Top 10 | Top 15 |
|---|---|---|---|---|
| risk | 0.91 | 54% | 83% | 90% |
| churn | 0.90 | 57% | 74% | 90% |
| ownership | 0.86 | 25% | 44% | 56% |
| coupling | 0.91 | 52% | 73% | 88% |
| size (LOC) | 0.74 | 0% | 45% | 59% |
| activity (future) | 0.96 | 60% | 82% | 90% |
| random | 0.50 | 10% | 20% | 30% |

**`black_bugs_wide.csv`**

| Predictor | AUC | Top 5 | Top 10 | Top 15 |
|---|---|---|---|---|
| risk | 0.91 | 53% | 83% | 90% |
| churn | 0.90 | 56% | 73% | 90% |
| ownership | 0.86 | 25% | 44% | 56% |
| coupling | 0.91 | 51% | 73% | 88% |
| size (LOC) | 0.74 | 0% | 45% | 58% |
| activity (future) | 0.96 | 61% | 83% | 90% |
| random | 0.50 | 10% | 20% | 30% |

Takeaway (`T: bug`): risk AUC 0.91; its top 5 / 10 / 15 hold 54% / 83% / 90% of fixes.

### F. Other cutoffs

Main table again, scored with history before each cutoff and fixes merged on/after it. Linking counts come from the cached issue set, filtered by close date.

**`black_bugs.csv`**

Cutoff 2024-07-01 (`b1f7b9f87d`): 53 files, 24 with a fix, 167 fixes; bug issues 201, linked 116 (57.7%)

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.79 | 1.9e-12 | [0.64, 0.89] | 0.75 | 7.9e-11 | 10/10 | 83% |
| churn | 0.79 | 2.5e-12 | [0.64, 0.88] | 0.78 | 7.0e-12 | 10/10 | 71% |
| ownership | 0.66 | 6.4e-08 | [0.49, 0.79] | 0.41 | 0.003 | 10/10 | 41% |
| coupling | 0.83 | 1.7e-14 | [0.69, 0.92] | 0.71 | 2.8e-09 | 10/10 (2 tied at cut) | 83% |
| size (LOC) | 0.52 | 7.1e-05 | [0.26, 0.74] | -0.07 | 0.615 | 4/10 | 42% |

Cutoff 2025-01-01 (`fdabd424e2`): 53 files, 24 with a fix, 154 fixes; bug issues 165, linked 106 (64.2%)

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.79 | 1.3e-12 | [0.65, 0.88] | 0.69 | 1.0e-08 | 10/10 | 70% |
| churn | 0.80 | 6.8e-13 | [0.67, 0.88] | 0.75 | 1.1e-10 | 10/10 | 69% |
| ownership | 0.66 | 8.5e-08 | [0.48, 0.79] | 0.35 | 0.010 | 10/10 | 40% |
| coupling | 0.82 | 5.5e-14 | [0.67, 0.92] | 0.61 | 1.1e-06 | 10/10 (2 tied at cut) | 73% |
| size (LOC) | 0.51 | 8.0e-05 | [0.26, 0.74] | -0.07 | 0.612 | 4/10 | 40% |

**`black_bugs_wide.csv`**

Cutoff 2024-07-01 (`b1f7b9f87d`): 53 files, 24 with a fix, 170 fixes; bug issues 204, linked 119 (58.3%)

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.79 | 1.9e-12 | [0.64, 0.89] | 0.74 | 1.9e-10 | 10/10 | 84% |
| churn | 0.79 | 2.5e-12 | [0.64, 0.88] | 0.77 | 2.4e-11 | 10/10 | 71% |
| ownership | 0.66 | 6.4e-08 | [0.49, 0.79] | 0.40 | 0.003 | 10/10 | 42% |
| coupling | 0.83 | 1.7e-14 | [0.69, 0.92] | 0.70 | 5.1e-09 | 10/10 (2 tied at cut) | 83% |
| size (LOC) | 0.52 | 7.1e-05 | [0.26, 0.74] | -0.07 | 0.618 | 4/10 | 42% |

Cutoff 2025-01-01 (`fdabd424e2`): 53 files, 24 with a fix, 157 fixes; bug issues 168, linked 109 (64.9%)

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.79 | 1.3e-12 | [0.65, 0.88] | 0.68 | 2.0e-08 | 10/10 | 69% |
| churn | 0.80 | 6.8e-13 | [0.67, 0.88] | 0.73 | 3.7e-10 | 10/10 | 68% |
| ownership | 0.66 | 8.5e-08 | [0.48, 0.79] | 0.35 | 0.011 | 10/10 | 41% |
| coupling | 0.82 | 5.5e-14 | [0.67, 0.92] | 0.61 | 1.5e-06 | 10/10 (2 tied at cut) | 73% |
| size (LOC) | 0.51 | 8.0e-05 | [0.26, 0.74] | -0.07 | 0.616 | 4/10 | 39% |

Takeaway (`T: bug`): risk ρ = 0.80 at 2024-01-01; 2024-07-01 ρ = 0.79; 2025-01-01 ρ = 0.79.

### G. Size-controlled comparison (`profiling/` files removed)

Size is the one predictor the benchmark data files distort, so this redoes the size comparison without them. Evaluation set only; scores are not recomputed. Partial Spearman controls for lines of code at the cutoff (n − 3 df).

**`black_bugs.csv`**: 43 files, 25 with a fix

| Predictor | Spearman ρ (plain) | Partial ρ controlling for size | p |
|---|---|---|---|
| risk | 0.81 | 0.49 | 9.8e-04 |
| churn | 0.79 | 0.49 | 0.001 |
| coupling | 0.82 | 0.52 | 4.2e-04 |
| size (LOC) | 0.83 | n/a | |

Partial tests use df = 40. Paired bootstrap, Spearman(risk) − Spearman(size): **-0.02** (95% interval [-0.20, +0.11]; includes 0).

**`black_bugs_wide.csv`**: 43 files, 25 with a fix

| Predictor | Spearman ρ (plain) | Partial ρ controlling for size | p |
|---|---|---|---|
| risk | 0.81 | 0.49 | 9.8e-04 |
| churn | 0.79 | 0.49 | 0.001 |
| coupling | 0.82 | 0.52 | 4.2e-04 |
| size (LOC) | 0.83 | n/a | |

Partial tests use df = 40. Paired bootstrap, Spearman(risk) − Spearman(size): **-0.02** (95% interval [-0.20, +0.11]; includes 0).

#### Mirror check: does size add anything once the signals are known?

Spearman of size with bug fixes, controlling for the named predictor(s) (`profiling/` files removed), and AUC for "file has ≥ 1 bug fix".

**`black_bugs.csv`**

| Size (LOC) vs bug fixes, controlling for | partial ρ | p | df |
|---|---|---|---|
| risk | 0.57 | 7.7e-05 | 40 |
| churn + coupling | 0.55 | 2.0e-04 | 39 |

AUC without `profiling/`: risk 0.89, size 0.97.

**`black_bugs_wide.csv`**

| Size (LOC) vs bug fixes, controlling for | partial ρ | p | df |
|---|---|---|---|
| risk | 0.57 | 7.7e-05 | 40 |
| churn + coupling | 0.55 | 2.0e-04 | 39 |

AUC without `profiling/`: risk 0.89, size 0.97.

Mirror takeaway (`T: bug`): size controlling for risk ρ = 0.57 (p = 7.7e-05); controlling for churn + coupling ρ = 0.55 (p = 2.0e-04).

Takeaway (`T: bug`): with size held fixed, risk ρ = 0.49, churn 0.49, coupling 0.52; risk − size = -0.02 [-0.20, +0.11].

## Method notes

- Signals are the 0..1 values risk.py feeds into the score (capped at the 95th percentile), so several files can tie at 1.0; Spearman uses average ranks.
- Top-10 ties are broken by path; "tied at cut" counts files sharing the 10th value, where the hit count partly depends on that arbitrary order.
- Size is non-blank lines at the cutoff commit.
- Bootstrap: 10000 resamples of files, seed 0, percentile interval.
- Partial Spearman: Pearson partial correlation on ranks, t-test with n − 3 df.
- Bug CSVs come from `link_bugs.py` (issues closed from 2024-01-01); for later cutoffs, rows are filtered by the PR's merge date.
- Size outliers: the largest scored files are `profiling/dict_huge.py` (41440 lines), `profiling/list_huge.py` (22431 lines), `profiling/dict_big.py` (8001 lines).
