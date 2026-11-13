# Validation on pytest-dev/pytest: cutoff 2024-01-01

## Summary

Risk scores built only from commits before 2024-01-01 (cutoff commit `6bec880283`; weights churn 0.4, ownership 0.3, coupling 0.3, untuned) rank the 68 scored files that existed then. The outcome is the number of distinct bug issues per file whose merged fix PR touched it after the cutoff.

**Main result:** risk vs bug fixes has Spearman ρ = 0.67 (95% CI [0.51, 0.79]); 9 of its top 10 files had a bug fix (random: 4.4) and they hold 53% of all fixes (random: 15%). Controlling for size, ρ = 0.21. The wide label set gives ρ = 0.67.

**Caveats:**

- **~49% linking** (85/172 = 49.4% for `type: bug`): about 51% of bug issues have no merged PR we could find, so the outcome is an undercount and may favour fixes that follow GitHub's linking conventions.
- **Small sample**: 68 files. Intervals are wide and the files are not independent (one fix often touches several).
- **File splits are not tracked**: rename tracking follows moves, not splits, so code moved into a new file keeps its history in the old one, and files created after the cutoff are left out.
- One repository; weights are provisional and were not tuned. The secondary analyses below are supplementary and do not change the main result.

Scope: this run scored only files outside the top-level folders bench, extra, scripts, testing (`--exclude-dirs`, per run; config/weights.json is unchanged).

## Main result

### `pytest_bugs.csv` (labels: type: bug)

- Bug issues found: 172; linked to a merged PR: 85 (**49.4% linking rate**)
- Fixes counted on these 68 files: 100 (file × issue); files with ≥ 1 fix: 30 of 68
- Random ranking: expected top-10 hit rate 4.4/10, expected share of fixes in top 10: 15%

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.67 | 4.8e-10 | [0.51, 0.79] | 0.68 | 1.6e-10 | 9/10 | 53% |
| churn | 0.69 | 7.3e-11 | [0.53, 0.81] | 0.72 | 3.5e-12 | 9/10 | 53% |
| ownership | 0.11 | 0.387 | [-0.12, 0.33] | -0.03 | 0.794 | 2/10 | 2% |
| coupling | 0.71 | 1.1e-11 | [0.56, 0.82] | 0.66 | 8.1e-10 | 10/10 | 56% |
| size (LOC) | 0.72 | 3.4e-12 | [0.58, 0.82] | 0.76 | 8.5e-14 | 9/10 | 54% |

Partial Spearman, risk vs bug fixes controlling for size: **ρ = 0.21** (p = 0.094, df = 65)

Bug-CSV paths not in the validation set (issues per file): `src/_pytest/raises.py` (1), `testing/example_scripts/issue_519.py` (4), `testing/python/approx.py` (4), `testing/python/collect.py` (3), `testing/python/fixtures.py` (11), `testing/python/integration.py` (1), `testing/python/metafunc.py` (7), `testing/python/raises.py` (1)

Rows dropped because the fix merged before the cutoff: 5

## Secondary analyses

Everything below is supplementary; the main result above is unchanged by it.

### A. Activity baseline (a ceiling, not a fair predictor)

Commits per file **after** the cutoff, added as a predictor. It uses future data, so it shows how far an activity-only ranking could go with hindsight; it is not available at the cutoff.

**`pytest_bugs.csv`**

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.67 | 4.8e-10 | [0.51, 0.79] | 0.68 | 1.6e-10 | 9/10 | 53% |
| churn | 0.69 | 7.3e-11 | [0.53, 0.81] | 0.72 | 3.5e-12 | 9/10 | 53% |
| ownership | 0.11 | 0.387 | [-0.12, 0.33] | -0.03 | 0.794 | 2/10 | 2% |
| coupling | 0.71 | 1.1e-11 | [0.56, 0.82] | 0.66 | 8.1e-10 | 10/10 | 56% |
| size (LOC) | 0.72 | 3.4e-12 | [0.58, 0.82] | 0.76 | 8.5e-14 | 9/10 | 54% |
| activity (future) | 0.76 | 8.1e-14 | [0.62, 0.86] | 0.90 | 3.5e-26 | 10/10 (2 tied at cut) | 61% |

Takeaway: future activity reaches ρ = 0.76 against risk's 0.67 (10/10 hits, 61% of fixes in its top 10).

### B. Circularity check (fix PRs touching ≤ 5 scored files)

A bug counts against a file only through PRs that changed at most 5 scored files, so broad multi-file PRs (which favour files that change together) cannot drive the result.

**`pytest_bugs.csv`**: 92 fixes remain of 100; files with ≥ 1 fix: 28 of 68

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.65 | 1.6e-09 | [0.49, 0.78] | 0.67 | 3.1e-10 | 9/10 | 53% |
| churn | 0.67 | 3.2e-10 | [0.51, 0.79] | 0.72 | 6.9e-12 | 9/10 | 53% |
| ownership | 0.10 | 0.423 | [-0.13, 0.32] | -0.03 | 0.809 | 2/10 | 2% |
| coupling | 0.70 | 3.6e-11 | [0.54, 0.81] | 0.65 | 1.7e-09 | 9/10 | 55% |
| size (LOC) | 0.71 | 1.9e-11 | [0.56, 0.81] | 0.75 | 2.8e-13 | 9/10 | 55% |

Takeaway: risk ρ = 0.65 (main 0.67); coupling ρ = 0.70 (main 0.71).

### C. Sensitivity: `profiling/` files removed

Those files are dropped from the evaluation set; scores are not recomputed (the 95th-percentile caps stay as in the main run).

**`pytest_bugs.csv`**: 68 files, 30 with a fix, 100 fixes

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.67 | 4.8e-10 | [0.51, 0.79] | 0.68 | 1.6e-10 | 9/10 | 53% |
| churn | 0.69 | 7.3e-11 | [0.53, 0.81] | 0.72 | 3.5e-12 | 9/10 | 53% |
| ownership | 0.11 | 0.387 | [-0.12, 0.33] | -0.03 | 0.794 | 2/10 | 2% |
| coupling | 0.71 | 1.1e-11 | [0.56, 0.82] | 0.66 | 8.1e-10 | 10/10 | 56% |
| size (LOC) | 0.72 | 3.4e-12 | [0.58, 0.82] | 0.76 | 8.5e-14 | 9/10 | 54% |

Takeaway: size Pearson r 0.76 → 0.76, size ρ 0.72 → 0.72; risk ρ 0.67 → 0.67.

### D. Difference tests (paired bootstrap, 95% interval)

Spearman(risk) − Spearman(other), resampling files together (10000 draws). An interval containing 0 means no detectable difference.

| Outcome | Comparison | Difference | 95% interval | Excludes 0? |
|---|---|---|---|---|
| `pytest_bugs.csv` | risk − churn | -0.022 | [-0.072, +0.025] | no |
| `pytest_bugs.csv` | risk − coupling | -0.043 | [-0.110, +0.008] | no |

Takeaway (`type: bug`): risk − churn -0.02 [-0.07, +0.02]; risk − coupling -0.04 [-0.11, +0.01].

### E. AUC and share of fixes in the top 5 / 10 / 15

AUC: probability that a file with ≥ 1 bug fix outranks one without (0.5 = chance). Random ranking puts 5/n, 10/n and 15/n of the fixes in those tops.

**`pytest_bugs.csv`**

| Predictor | AUC | Top 5 | Top 10 | Top 15 |
|---|---|---|---|---|
| risk | 0.85 | 30% | 53% | 59% |
| churn | 0.86 | 30% | 53% | 65% |
| ownership | 0.59 | 1% | 2% | 11% |
| coupling | 0.87 | 36% | 56% | 64% |
| size (LOC) | 0.89 | 36% | 54% | 64% |
| activity (future) | 0.90 | 41% | 61% | 71% |
| random | 0.50 | 7% | 15% | 22% |

Takeaway (`type: bug`): risk AUC 0.85; its top 5 / 10 / 15 hold 30% / 53% / 59% of fixes.

### F. Other cutoffs

Main table again, scored with history before each cutoff and fixes merged on/after it. Linking counts come from the cached issue set, filtered by close date.

**`pytest_bugs.csv`**

Cutoff 2024-07-01 (`dbf7dee8c8`): 68 files, 28 with a fix, 71 fixes; bug issues 126, linked 64 (50.8%)

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.66 | 1.1e-09 | [0.50, 0.78] | 0.64 | 3.5e-09 | 9/10 | 49% |
| churn | 0.68 | 1.2e-10 | [0.54, 0.79] | 0.67 | 2.9e-10 | 9/10 | 49% |
| ownership | 0.09 | 0.458 | [-0.14, 0.31] | -0.03 | 0.838 | 1/10 | 1% |
| coupling | 0.70 | 2.3e-11 | [0.55, 0.81] | 0.63 | 9.3e-09 | 10/10 (2 tied at cut) | 54% |
| size (LOC) | 0.71 | 8.2e-12 | [0.57, 0.82] | 0.76 | 4.1e-14 | 8/10 | 51% |

Bug paths not in this set: src/_pytest/raises.py, testing/example_scripts/issue_519.py, testing/python/approx.py, testing/python/collect.py, testing/python/fixtures.py, testing/python/metafunc.py, testing/python/raises.py

Cutoff 2025-01-01 (`9c02a3f6ed`): 69 files, 25 with a fix, 54 fixes; bug issues 116, linked 54 (46.6%)

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.63 | 8.5e-09 | [0.47, 0.75] | 0.59 | 9.9e-08 | 9/10 | 48% |
| churn | 0.66 | 5.8e-10 | [0.51, 0.77] | 0.62 | 1.2e-08 | 9/10 | 48% |
| ownership | 0.09 | 0.464 | [-0.13, 0.31] | -0.02 | 0.879 | 0/10 | 0% |
| coupling | 0.66 | 6.2e-10 | [0.51, 0.78] | 0.57 | 2.9e-07 | 9/10 | 52% |
| size (LOC) | 0.67 | 2.0e-10 | [0.52, 0.79] | 0.71 | 9.7e-12 | 8/10 | 50% |

Bug paths not in this set: src/_pytest/raises.py, testing/example_scripts/issue_519.py, testing/python/approx.py, testing/python/collect.py, testing/python/fixtures.py, testing/python/metafunc.py, testing/python/raises.py

Takeaway (`type: bug`): risk ρ = 0.67 at 2024-01-01; 2024-07-01 ρ = 0.66; 2025-01-01 ρ = 0.63.

### G. Size-controlled comparison (`profiling/` files removed)

Size is the one predictor the benchmark data files distort, so this redoes the size comparison without them. Evaluation set only; scores are not recomputed. Partial Spearman controls for lines of code at the cutoff (n − 3 df).

**`pytest_bugs.csv`**: 68 files, 30 with a fix

| Predictor | Spearman ρ (plain) | Partial ρ controlling for size | p |
|---|---|---|---|
| risk | 0.67 | 0.21 | 0.094 |
| churn | 0.69 | 0.28 | 0.023 |
| coupling | 0.71 | 0.35 | 0.004 |
| size (LOC) | 0.72 | n/a | |

Partial tests use df = 65. Paired bootstrap, Spearman(risk) − Spearman(size): **-0.05** (95% interval [-0.19, +0.07]; includes 0).

#### Mirror check: does size add anything once the signals are known?

Spearman of size with bug fixes, controlling for the named predictor(s) (`profiling/` files removed), and AUC for "file has ≥ 1 bug fix".

**`pytest_bugs.csv`**

| Size (LOC) vs bug fixes, controlling for | partial ρ | p | df |
|---|---|---|---|
| risk | 0.42 | 4.5e-04 | 65 |
| churn + coupling | 0.38 | 0.002 | 64 |

AUC without `profiling/`: risk 0.85, size 0.89.

Mirror takeaway (`type: bug`): size controlling for risk ρ = 0.42 (p = 4.5e-04); controlling for churn + coupling ρ = 0.38 (p = 0.002).

Takeaway (`type: bug`): with size held fixed, risk ρ = 0.21, churn 0.28, coupling 0.35; risk − size = -0.05 [-0.19, +0.07].

## Method notes

- Signals are the 0..1 values risk.py feeds into the score (capped at the 95th percentile), so several files can tie at 1.0; Spearman uses average ranks.
- Top-10 ties are broken by path; "tied at cut" counts files sharing the 10th value, where the hit count partly depends on that arbitrary order.
- Size is non-blank lines at the cutoff commit.
- Bootstrap: 10000 resamples of files, seed 0, percentile interval.
- Partial Spearman: Pearson partial correlation on ranks, t-test with n − 3 df.
- Bug CSVs come from `link_bugs.py` (issues closed from 2024-01-01); for later cutoffs, rows are filtered by the PR's merge date.
- Size outliers: the largest scored files are `src/_pytest/python.py` (1649 lines), `src/_pytest/config/__init__.py` (1631 lines), `src/_pytest/fixtures.py` (1525 lines).
