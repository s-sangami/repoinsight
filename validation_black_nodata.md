# Validation on psf/black: cutoff 2024-01-01

## Summary

Risk scores built only from commits before 2024-01-01 (cutoff commit `db9c592967`; weights churn 0.4, ownership 0.3, coupling 0.3, untuned) rank the 38 scored files that existed then. The outcome is the number of distinct bug issues per file whose merged fix PR touched it after the cutoff.

**Main result:** risk vs bug fixes has Spearman ρ = 0.84 (95% CI [0.68, 0.93]); 10 of its top 10 files had a bug fix (random: 6.3) and they hold 83% of all fixes (random: 26%). Controlling for size, ρ = 0.59. The wide label set gives ρ = 0.84.

**Caveats:**

- **~50% linking** (146/290 = 50.3% for `T: bug`): about 50% of bug issues have no merged PR we could find, so the outcome is an undercount and may favour fixes that follow GitHub's linking conventions.
- **Small sample**: 38 files. Intervals are wide and the files are not independent (one fix often touches several).
- **File splits are not tracked**: rename tracking follows moves, not splits, so code moved into a new file keeps its history in the old one, and files created after the cutoff are left out.
- One repository; weights are provisional and were not tuned. The secondary analyses below are supplementary and do not change the main result.

Scope: this run scored only files outside the top-level folders profiling, scripts (`--exclude-dirs`, per run; config/weights.json is unchanged).

## Main result

### `black_bugs.csv` (labels: T: bug)

- Bug issues found: 290; linked to a merged PR: 146 (**50.3% linking rate**)
- Fixes counted on these 38 files: 204 (file × issue); files with ≥ 1 fix: 24 of 38
- Random ranking: expected top-10 hit rate 6.3/10, expected share of fixes in top 10: 26%

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.84 | 3.2e-11 | [0.68, 0.93] | 0.79 | 4.0e-09 | 10/10 | 83% |
| churn | 0.83 | 8.8e-11 | [0.67, 0.93] | 0.83 | 1.3e-10 | 10/10 | 74% |
| ownership | 0.66 | 5.7e-06 | [0.45, 0.81] | 0.37 | 0.022 | 10/10 | 44% |
| coupling | 0.81 | 8.4e-10 | [0.63, 0.91] | 0.73 | 2.2e-07 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.83 | 1.4e-10 | [0.68, 0.90] | 0.69 | 1.6e-06 | 10/10 | 61% |

Partial Spearman, risk vs bug fixes controlling for size: **ρ = 0.59** (p = 1.2e-04, df = 35)

Bug-CSV paths not in the validation set (issues per file): `scripts/release.py` (1)

### `black_bugs_wide.csv` (labels: T: bug,C: crash,C: invalid code,C: unstable formatting)

- Bug issues found: 293; linked to a merged PR: 149 (**50.9% linking rate**)
- Fixes counted on these 38 files: 207 (file × issue); files with ≥ 1 fix: 24 of 38
- Random ranking: expected top-10 hit rate 6.3/10, expected share of fixes in top 10: 26%

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.84 | 3.2e-11 | [0.68, 0.93] | 0.78 | 8.1e-09 | 10/10 | 84% |
| churn | 0.83 | 8.8e-11 | [0.67, 0.93] | 0.82 | 4.1e-10 | 10/10 | 73% |
| ownership | 0.66 | 5.7e-06 | [0.45, 0.81] | 0.37 | 0.024 | 10/10 | 44% |
| coupling | 0.81 | 8.4e-10 | [0.63, 0.91] | 0.72 | 3.2e-07 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.83 | 1.4e-10 | [0.68, 0.90] | 0.68 | 2.5e-06 | 10/10 | 60% |

Partial Spearman, risk vs bug fixes controlling for size: **ρ = 0.59** (p = 1.2e-04, df = 35)

Bug-CSV paths not in the validation set (issues per file): `scripts/release.py` (1)

## Secondary analyses

Everything below is supplementary; the main result above is unchanged by it.

### A. Activity baseline (a ceiling, not a fair predictor)

Commits per file **after** the cutoff, added as a predictor. It uses future data, so it shows how far an activity-only ranking could go with hindsight; it is not available at the cutoff.

**`black_bugs.csv`**

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.84 | 3.2e-11 | [0.68, 0.93] | 0.79 | 4.0e-09 | 10/10 | 83% |
| churn | 0.83 | 8.8e-11 | [0.67, 0.93] | 0.83 | 1.3e-10 | 10/10 | 74% |
| ownership | 0.66 | 5.7e-06 | [0.45, 0.81] | 0.37 | 0.022 | 10/10 | 44% |
| coupling | 0.81 | 8.4e-10 | [0.63, 0.91] | 0.73 | 2.2e-07 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.83 | 1.4e-10 | [0.68, 0.90] | 0.69 | 1.6e-06 | 10/10 | 61% |
| activity (future) | 0.91 | 3.1e-15 | [0.80, 0.96] | 0.97 | 9.9e-23 | 10/10 | 83% |

Takeaway: future activity reaches ρ = 0.91 against risk's 0.84 (10/10 hits, 83% of fixes in its top 10).

**`black_bugs_wide.csv`**

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.84 | 3.2e-11 | [0.68, 0.93] | 0.78 | 8.1e-09 | 10/10 | 84% |
| churn | 0.83 | 8.8e-11 | [0.67, 0.93] | 0.82 | 4.1e-10 | 10/10 | 73% |
| ownership | 0.66 | 5.7e-06 | [0.45, 0.81] | 0.37 | 0.024 | 10/10 | 44% |
| coupling | 0.81 | 8.4e-10 | [0.63, 0.91] | 0.72 | 3.2e-07 | 10/10 (3 tied at cut) | 73% |
| size (LOC) | 0.83 | 1.4e-10 | [0.68, 0.90] | 0.68 | 2.5e-06 | 10/10 | 60% |
| activity (future) | 0.91 | 3.1e-15 | [0.80, 0.96] | 0.96 | 6.5e-22 | 10/10 | 83% |

Takeaway: future activity reaches ρ = 0.91 against risk's 0.84 (10/10 hits, 83% of fixes in its top 10).

### B. Circularity check (fix PRs touching ≤ 5 scored files)

A bug counts against a file only through PRs that changed at most 5 scored files, so broad multi-file PRs (which favour files that change together) cannot drive the result.

**`black_bugs.csv`**: 188 fixes remain of 204; files with ≥ 1 fix: 22 of 38

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.80 | 2.3e-09 | [0.60, 0.90] | 0.78 | 1.1e-08 | 10/10 | 85% |
| churn | 0.79 | 3.6e-09 | [0.60, 0.90] | 0.82 | 3.3e-10 | 10/10 | 76% |
| ownership | 0.61 | 4.3e-05 | [0.39, 0.78] | 0.36 | 0.028 | 9/10 | 45% |
| coupling | 0.75 | 5.2e-08 | [0.53, 0.89] | 0.71 | 4.9e-07 | 9/10 (3 tied at cut) | 74% |
| size (LOC) | 0.82 | 3.9e-10 | [0.67, 0.89] | 0.68 | 2.2e-06 | 10/10 | 61% |

Takeaway: risk ρ = 0.80 (main 0.84); coupling ρ = 0.75 (main 0.81).

**`black_bugs_wide.csv`**: 191 fixes remain of 207; files with ≥ 1 fix: 22 of 38

| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | Top-10 hits | Share of fixes in top 10 |
|---|---|---|---|---|---|---|---|
| risk | 0.80 | 2.3e-09 | [0.60, 0.90] | 0.77 | 2.1e-08 | 10/10 | 85% |
| churn | 0.79 | 3.6e-09 | [0.60, 0.90] | 0.81 | 1.0e-09 | 10/10 | 75% |
| ownership | 0.61 | 4.3e-05 | [0.39, 0.78] | 0.35 | 0.030 | 9/10 | 45% |
| coupling | 0.75 | 5.2e-08 | [0.53, 0.89] | 0.71 | 6.9e-07 | 9/10 (3 tied at cut) | 74% |
| size (LOC) | 0.82 | 3.9e-10 | [0.67, 0.89] | 0.67 | 3.5e-06 | 10/10 | 60% |

Takeaway: risk ρ = 0.80 (main 0.84); coupling ρ = 0.75 (main 0.81).

### D. Difference tests (paired bootstrap, 95% interval)

Spearman(risk) − Spearman(other), resampling files together (10000 draws). An interval containing 0 means no detectable difference.

| Outcome | Comparison | Difference | 95% interval | Excludes 0? |
|---|---|---|---|---|
| `black_bugs.csv` | risk − churn | +0.010 | [-0.031, +0.059] | no |
| `black_bugs.csv` | risk − coupling | +0.034 | [-0.054, +0.128] | no |
| `black_bugs_wide.csv` | risk − churn | +0.010 | [-0.031, +0.059] | no |
| `black_bugs_wide.csv` | risk − coupling | +0.034 | [-0.054, +0.128] | no |

Takeaway (`T: bug`): risk − churn +0.01 [-0.03, +0.06]; risk − coupling +0.03 [-0.05, +0.13].

### E. AUC and share of fixes in the top 5 / 10 / 15

AUC: probability that a file with ≥ 1 bug fix outranks one without (0.5 = chance). Random ranking puts 5/n, 10/n and 15/n of the fixes in those tops.

**`black_bugs.csv`**

| Predictor | AUC | Top 5 | Top 10 | Top 15 |
|---|---|---|---|---|
| risk | 0.93 | 54% | 83% | 91% |
| churn | 0.92 | 57% | 74% | 91% |
| ownership | 0.89 | 25% | 44% | 57% |
| coupling | 0.91 | 52% | 73% | 88% |
| size (LOC) | 0.98 | 47% | 61% | 78% |
| activity (future) | 0.96 | 61% | 83% | 92% |
| random | 0.50 | 13% | 26% | 39% |

**`black_bugs_wide.csv`**

| Predictor | AUC | Top 5 | Top 10 | Top 15 |
|---|---|---|---|---|
| risk | 0.93 | 54% | 84% | 91% |
| churn | 0.92 | 57% | 73% | 91% |
| ownership | 0.89 | 25% | 44% | 57% |
| coupling | 0.91 | 52% | 73% | 88% |
| size (LOC) | 0.98 | 46% | 60% | 78% |
| activity (future) | 0.96 | 61% | 83% | 92% |
| random | 0.50 | 13% | 26% | 39% |

Takeaway (`T: bug`): risk AUC 0.93; its top 5 / 10 / 15 hold 54% / 83% / 91% of fixes.

### G. Size-controlled comparison

Size is compared with the risk score and its signals on the full evaluation set. Partial Spearman controls for lines of code at the cutoff (n − 3 df).

**`black_bugs.csv`**: 38 files, 24 with a fix

| Predictor | Spearman ρ (plain) | Partial ρ controlling for size | p |
|---|---|---|---|
| risk | 0.84 | 0.59 | 1.2e-04 |
| churn | 0.83 | 0.60 | 8.2e-05 |
| coupling | 0.81 | 0.50 | 0.002 |
| size (LOC) | 0.83 | n/a | |

Partial tests use df = 35. Paired bootstrap, Spearman(risk) − Spearman(size): **+0.01** (95% interval [-0.15, +0.17]; includes 0).

**`black_bugs_wide.csv`**: 38 files, 24 with a fix

| Predictor | Spearman ρ (plain) | Partial ρ controlling for size | p |
|---|---|---|---|
| risk | 0.84 | 0.59 | 1.2e-04 |
| churn | 0.83 | 0.60 | 8.2e-05 |
| coupling | 0.81 | 0.50 | 0.002 |
| size (LOC) | 0.83 | n/a | |

Partial tests use df = 35. Paired bootstrap, Spearman(risk) − Spearman(size): **+0.01** (95% interval [-0.15, +0.17]; includes 0).

#### Mirror check: does size add anything once the signals are known?

Spearman of size with bug fixes, controlling for the named predictor(s), and AUC for "file has ≥ 1 bug fix".

**`black_bugs.csv`**

| Size (LOC) vs bug fixes, controlling for | partial ρ | p | df |
|---|---|---|---|
| risk | 0.54 | 5.3e-04 | 35 |
| churn + coupling | 0.55 | 5.5e-04 | 34 |

AUC: risk 0.93, size 0.98.

**`black_bugs_wide.csv`**

| Size (LOC) vs bug fixes, controlling for | partial ρ | p | df |
|---|---|---|---|
| risk | 0.54 | 5.3e-04 | 35 |
| churn + coupling | 0.55 | 5.5e-04 | 34 |

AUC: risk 0.93, size 0.98.

Mirror takeaway (`T: bug`): size controlling for risk ρ = 0.54 (p = 5.3e-04); controlling for churn + coupling ρ = 0.55 (p = 5.5e-04).

Takeaway (`T: bug`): with size held fixed, risk ρ = 0.59, churn 0.60, coupling 0.50; risk − size = +0.01 [-0.15, +0.17].

## Method notes

- Signals are the 0..1 values risk.py feeds into the score (capped at the 95th percentile), so several files can tie at 1.0; Spearman uses average ranks.
- Top-10 ties are broken by path; "tied at cut" counts files sharing the 10th value, where the hit count partly depends on that arbitrary order.
- Size is non-blank lines at the cutoff commit.
- Bootstrap: 10000 resamples of files, seed 0, percentile interval.
- Partial Spearman: Pearson partial correlation on ranks, t-test with n − 3 df.
- Bug CSVs come from `link_bugs.py` (issues closed from 2024-01-01); for later cutoffs, rows are filtered by the PR's merge date.
- Size outliers: the largest scored files are `src/black/trans.py` (2046 lines), `src/black/linegen.py` (1516 lines), `src/black/__init__.py` (1369 lines).
