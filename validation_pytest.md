# Validation on pytest-dev/pytest: cutoff 2024-01-01

## Summary

Risk scores built only from commits before 2024-01-01 (cutoff commit `6bec880283`; weights churn 0.4, ownership 0.3, coupling 0.3, untuned) rank the 68 scored files that existed then. The outcome is the number of distinct bug issues per file whose merged fix PR touched it after the cutoff.

**Main result:** risk vs bug fixes has Spearman ρ = 0.67 (95% CI [0.51, 0.79]); 9 of its top 10 files had a bug fix (random: 4.4) and they hold 53% of all fixes (random: 15%). Controlling for size, ρ = 0.21. The wide label set gives ρ = 0.64.

**Caveats:**

- **~50% linking** (85/170 = 50.0% for `type: bug`): about 50% of bug issues have no merged PR we could find, so the outcome is an undercount and may favour fixes that follow GitHub's linking conventions.
- **Small sample**: 68 files. Intervals are wide and the files are not independent (one fix often touches several).
- **File splits are not tracked**: rename tracking follows moves, not splits, so code moved into a new file keeps its history in the old one, and files created after the cutoff are left out.
- One repository; weights are provisional and were not tuned. The secondary analyses below are supplementary and do not change the main result.

Scope: this run scored only files outside the top-level folders bench, extra, scripts, testing (`--exclude-dirs`, per run; config/weights.json is unchanged).

## Main result

### `pytest_bugs.csv` (labels: type: bug)

- Bug issues found: 170; linked to a merged PR: 85 (**50.0% linking rate**)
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

Bug-CSV paths not in the validation set (issues per file): `src/_pytest/raises.py` (1)

Rows dropped because the fix merged before the cutoff: 4

### `pytest_bugs_regression.csv` (labels: type: bug,type: regression)

- Bug issues found: 197; linked to a merged PR: 100 (**50.8% linking rate**)
- Fixes counted on these 68 files: 117 (file × issue); files with ≥ 1 fix: 31 of 68
- Random ranking: expected top-10 hit rate 4.6/10, expected share of fixes in top 10: 15%

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.64 | 3.9e-09 | [0.47, 0.77] | 0.67 | 4.3e-10 | 9/10 | 52% |
| churn | 0.66 | 1.0e-09 | [0.49, 0.78] | 0.71 | 9.8e-12 | 9/10 | 52% |
| ownership | 0.10 | 0.407 | [-0.12, 0.33] | -0.02 | 0.897 | 2/10 | 2% |
| coupling | 0.68 | 1.3e-10 | [0.52, 0.80] | 0.64 | 3.8e-09 | 10/10 | 56% |
| size (LOC) | 0.70 | 3.8e-11 | [0.55, 0.81] | 0.73 | 2.5e-12 | 9/10 | 54% |

Partial Spearman, risk vs bug fixes controlling for size: **ρ = 0.18** (p = 0.138, df = 65)

Bug-CSV paths not in the validation set (issues per file): `src/_pytest/raises.py` (1)

Rows dropped because the fix merged before the cutoff: 4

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
| activity (future) | 0.76 | 5.8e-14 | [0.63, 0.86] | 0.91 | 1.5e-26 | 10/10 | 61% |

Takeaway: future activity reaches ρ = 0.76 against risk's 0.67 (10/10 hits, 61% of fixes in its top 10).

**`pytest_bugs_regression.csv`**

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.64 | 3.9e-09 | [0.47, 0.77] | 0.67 | 4.3e-10 | 9/10 | 52% |
| churn | 0.66 | 1.0e-09 | [0.49, 0.78] | 0.71 | 9.8e-12 | 9/10 | 52% |
| ownership | 0.10 | 0.407 | [-0.12, 0.33] | -0.02 | 0.897 | 2/10 | 2% |
| coupling | 0.68 | 1.3e-10 | [0.52, 0.80] | 0.64 | 3.8e-09 | 10/10 | 56% |
| size (LOC) | 0.70 | 3.8e-11 | [0.55, 0.81] | 0.73 | 2.5e-12 | 9/10 | 54% |
| activity (future) | 0.75 | 1.7e-13 | [0.61, 0.85] | 0.89 | 1.1e-23 | 10/10 | 60% |

Takeaway: future activity reaches ρ = 0.75 against risk's 0.64 (10/10 hits, 60% of fixes in its top 10).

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

**`pytest_bugs_regression.csv`**: 109 fixes remain of 117; files with ≥ 1 fix: 29 of 68

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.62 | 1.3e-08 | [0.45, 0.76] | 0.66 | 9.9e-10 | 9/10 | 52% |
| churn | 0.64 | 4.3e-09 | [0.46, 0.77] | 0.70 | 2.5e-11 | 9/10 | 52% |
| ownership | 0.09 | 0.450 | [-0.13, 0.32] | -0.01 | 0.916 | 2/10 | 2% |
| coupling | 0.67 | 4.6e-10 | [0.50, 0.79] | 0.63 | 9.3e-09 | 9/10 | 55% |
| size (LOC) | 0.68 | 2.0e-10 | [0.52, 0.80] | 0.71 | 9.9e-12 | 9/10 | 55% |

Takeaway: risk ρ = 0.62 (main 0.64); coupling ρ = 0.67 (main 0.68).

### D. Difference tests (paired bootstrap, 95% interval)

Spearman(risk) − Spearman(other), resampling files together (10000 draws). An interval containing 0 means no detectable difference.

| Outcome | Comparison | Difference | 95% interval | Excludes 0? |
|---|---|---|---|---|
| `pytest_bugs.csv` | risk − churn | -0.022 | [-0.072, +0.025] | no |
| `pytest_bugs.csv` | risk − coupling | -0.043 | [-0.110, +0.008] | no |
| `pytest_bugs_regression.csv` | risk − churn | -0.017 | [-0.068, +0.030] | no |
| `pytest_bugs_regression.csv` | risk − coupling | -0.042 | [-0.110, +0.010] | no |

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

**`pytest_bugs_regression.csv`**

| Predictor | AUC | Top 5 | Top 10 | Top 15 |
|---|---|---|---|---|
| risk | 0.82 | 31% | 52% | 58% |
| churn | 0.83 | 31% | 52% | 62% |
| ownership | 0.56 | 1% | 2% | 14% |
| coupling | 0.84 | 35% | 56% | 62% |
| size (LOC) | 0.87 | 35% | 54% | 62% |
| activity (future) | 0.89 | 41% | 60% | 72% |
| random | 0.50 | 7% | 15% | 22% |

Takeaway (`type: bug`): risk AUC 0.85; its top 5 / 10 / 15 hold 30% / 53% / 59% of fixes.

### G. Size-controlled comparison

Size is compared with the risk score and its signals on the full evaluation set. Partial Spearman controls for lines of code at the cutoff (n − 3 df).

**`pytest_bugs.csv`**: 68 files, 30 with a fix

| Predictor | Spearman ρ (plain) | Partial ρ controlling for size | p |
|---|---|---|---|
| risk | 0.67 | 0.21 | 0.094 |
| churn | 0.69 | 0.28 | 0.023 |
| coupling | 0.71 | 0.35 | 0.004 |
| size (LOC) | 0.72 | n/a | |

Partial tests use df = 65. Paired bootstrap, Spearman(risk) − Spearman(size): **-0.05** (95% interval [-0.19, +0.07]; includes 0).

**`pytest_bugs_regression.csv`**: 68 files, 31 with a fix

| Predictor | Spearman ρ (plain) | Partial ρ controlling for size | p |
|---|---|---|---|
| risk | 0.64 | 0.18 | 0.138 |
| churn | 0.66 | 0.24 | 0.050 |
| coupling | 0.68 | 0.32 | 0.008 |
| size (LOC) | 0.70 | n/a | |

Partial tests use df = 65. Paired bootstrap, Spearman(risk) − Spearman(size): **-0.06** (95% interval [-0.19, +0.08]; includes 0).

#### Mirror check: does size add anything once the signals are known?

Spearman of size with bug fixes, controlling for the named predictor(s), and AUC for "file has ≥ 1 bug fix".

**`pytest_bugs.csv`**

| Size (LOC) vs bug fixes, controlling for | partial ρ | p | df |
|---|---|---|---|
| risk | 0.42 | 4.5e-04 | 65 |
| churn + coupling | 0.38 | 0.002 | 64 |

AUC: risk 0.85, size 0.89.

**`pytest_bugs_regression.csv`**

| Size (LOC) vs bug fixes, controlling for | partial ρ | p | df |
|---|---|---|---|
| risk | 0.40 | 8.7e-04 | 65 |
| churn + coupling | 0.37 | 0.002 | 64 |

AUC: risk 0.82, size 0.87.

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
