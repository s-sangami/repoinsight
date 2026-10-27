"""
RepoInsight - Week 2
Validation: does a risk score built from history BEFORE a cutoff predict where bugs get
fixed AFTER it?

  predictors (history before --cutoff, weights from config/weights.json, nothing tuned):
      risk, each signal alone (churn, ownership, coupling as risk.py scales them),
      file size (non-blank lines at the cutoff)
  outcome: distinct bug issues per file, from link_bugs.py CSVs (0 when a file has none)
  files:   scored by risk.py --until CUTOFF and present in the tree at the cutoff

For each predictor and outcome: Spearman and Pearson (with p-values), a bootstrap 95% CI
for Spearman, the top-10 hit rate and the share of all bug fixes in the top 10 (with what a
random ranking gives), plus a partial Spearman of risk vs bugs controlling for file size.

The linking rate is recomputed from link_bugs.py's cache (no network needed while the
cache is warm; --bugs-until must match the date link_bugs.py ran with).

Usage:
    python validate.py <commits.csv> <repo_path> <out.csv> <out.md>
                       [--cutoff 2024-01-01] [--repo-name psf/black]
                       [--bugs black_bugs.csv "T: bug"] [--bugs black_bugs_wide.csv "T: bug,..."]
"""
import argparse
import csv
import subprocess
import sys
from collections import defaultdict
from datetime import date

import numpy as np
from scipy import stats

from link_bugs import fetch_issues, link
from risk import W_CHURN, W_COUPLING, W_OWNERSHIP, renames_by_commit, score

sys.stdout.reconfigure(encoding="utf-8")

TOP_N = 10
BOOTSTRAP = 10000
SEED = 0
PREDICTORS = [("risk", "risk"), ("churn", "churn_score"), ("ownership", "ownership_score"),
              ("coupling", "coupling_score"), ("size (LOC)", "loc")]
DEFAULT_BUGS = [["black_bugs.csv", "T: bug"],
                ["black_bugs_wide.csv", "T: bug,C: crash,C: invalid code,C: unstable formatting"]]


def git(repo, *args):
    return subprocess.run(["git", "-C", repo, *args], capture_output=True, text=True,
                          check=True, encoding="utf-8", errors="replace").stdout


def files_at_cutoff(repo, cutoff):
    """{current path: path at the cutoff} for every file in the tree at the cutoff, carried
    forward through renames made after it; and the cutoff commit."""
    commit = git(repo, "rev-list", "-1", "--first-parent", f"--before={cutoff} 00:00:00 +0000",
                 "HEAD").strip()
    tree = [p for p in git(repo, "ls-tree", "-r", "--name-only", "-z", commit).split("\0") if p]
    after = set(git(repo, "rev-list", "--no-merges", f"{commit}..HEAD").split())
    order, ren = renames_by_commit(repo)
    cur = {p: p for p in tree}            # path at cutoff -> path now
    now = {p: p for p in tree}            # path now -> path at cutoff (inverse, kept in step)
    for c in order:
        if c not in after:
            continue
        for old, new in ren.get(c, ()):
            if old in now:
                orig = now.pop(old)
                now[new] = orig
                cur[orig] = new
    return now, commit


def loc(repo, commit, path):
    text = git(repo, "show", f"{commit}:{path}")
    return sum(1 for line in text.splitlines() if line.strip())


def bug_counts(bugs_csv, cutoff):
    issues, dropped = defaultdict(set), 0
    with open(bugs_csv, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if r["mergedAt"][:10] < cutoff:       # fix landed before the cutoff: not an outcome
                dropped += 1
                continue
            issues[r["file"]].add(r["issue"])
    return issues, dropped


def linking(repo_name, repo, labels, since, until):
    labels = [l.strip() for l in labels.split(",") if l.strip()]
    iss = fetch_issues(repo_name, labels, {"R: not a bug"}, since, until, ".gh_cache")
    links, _, _ = link(repo_name, repo, iss, ".gh_cache")
    return len(iss), len(links)


def top_n(paths, x, y):
    """Top-N by predictor (ties broken by path), its hit count and share of all fixes, and
    how many files tie with the N-th value (a sign the cut is partly arbitrary)."""
    order = sorted(range(len(paths)), key=lambda i: (-x[i], paths[i]))
    top = order[:TOP_N]
    hits = sum(1 for i in top if y[i] > 0)
    share = y[top].sum() / y.sum() if y.sum() else float("nan")
    cut = x[order[TOP_N - 1]]
    ties = int(np.sum(x == cut))
    return hits, share, ties


def boot_spearman(x, y, rng):
    n = len(x)
    out = []
    for _ in range(BOOTSTRAP):
        i = rng.integers(0, n, n)
        if np.ptp(x[i]) == 0 or np.ptp(y[i]) == 0:
            continue
        out.append(stats.spearmanr(x[i], y[i]).statistic)
    return np.percentile(out, [2.5, 97.5])


def partial_spearman(x, y, z):
    """Spearman of x and y controlling for z: partial Pearson on ranks, t-test with n-3 df."""
    rx, ry, rz = (stats.rankdata(v) for v in (x, y, z))
    rxy, rxz, ryz = (stats.pearsonr(a, b).statistic for a, b in ((rx, ry), (rx, rz), (ry, rz)))
    r = (rxy - rxz * ryz) / np.sqrt((1 - rxz ** 2) * (1 - ryz ** 2))
    df = len(x) - 3
    t = r * np.sqrt(df / (1 - r ** 2))
    return r, 2 * stats.t.sf(abs(t), df)


def fmt_p(p):
    return f"{p:.3f}" if p >= 0.001 else f"{p:.1e}"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("commits_csv")
    ap.add_argument("repo_path")
    ap.add_argument("out_csv")
    ap.add_argument("out_md")
    ap.add_argument("--cutoff", default="2024-01-01")
    ap.add_argument("--repo-name", default="psf/black")
    ap.add_argument("--bugs", nargs=2, action="append", metavar=("CSV", "LABELS"))
    ap.add_argument("--bugs-until", default=date.today().isoformat())
    a = ap.parse_args()
    outcomes = a.bugs or DEFAULT_BUGS

    scored, *_ = score(a.commits_csv, a.repo_path, a.cutoff)
    at_cutoff, cut_commit = files_at_cutoff(a.repo_path, a.cutoff)
    rows = [r for r in scored if r["file"] in at_cutoff]
    not_at_cutoff = sorted(r["file"] for r in scored if r["file"] not in at_cutoff)
    for r in rows:
        r["loc"] = loc(a.repo_path, cut_commit, at_cutoff[r["file"]])
    rows.sort(key=lambda r: (-r["risk"], r["file"]))
    paths = [r["file"] for r in rows]
    in_set = set(paths)

    results = []      # per outcome: dict of everything the report needs
    for bugs_csv, labels in outcomes:
        issues, dropped = bug_counts(bugs_csv, a.cutoff)
        found, linked = linking(a.repo_name, a.repo_path, labels, a.cutoff, a.bugs_until)
        unmatched = {f: len(s) for f, s in issues.items() if f not in in_set}
        y = np.array([len(issues.get(p, ())) for p in paths], dtype=float)
        k = int((y > 0).sum())
        rng = np.random.default_rng(SEED)
        preds = []
        for name, key in PREDICTORS:
            x = np.array([r[key] for r in rows], dtype=float)
            sp, pe = stats.spearmanr(x, y), stats.pearsonr(x, y)
            lo, hi = boot_spearman(x, y, rng)
            hits, share, ties = top_n(paths, x, y)
            preds.append({"name": name, "rho": sp.statistic, "rho_p": sp.pvalue, "lo": lo, "hi": hi,
                          "r": pe.statistic, "r_p": pe.pvalue, "hits": hits, "share": share,
                          "ties": ties})
        x_risk = np.array([r["risk"] for r in rows], dtype=float)
        x_loc = np.array([r["loc"] for r in rows], dtype=float)
        pr, pp = partial_spearman(x_risk, y, x_loc)
        results.append({"csv": bugs_csv, "labels": labels, "y": y, "k": k, "preds": preds,
                        "partial": (pr, pp), "found": found, "linked": linked,
                        "unmatched": unmatched, "dropped": dropped, "fixes": int(y.sum())})

    # ---- per-file CSV
    cols = ["path", "risk", "churn", "ownership", "coupling", "loc"] + \
           [f"bugs{res['csv'].removesuffix('.csv').split('bugs', 1)[-1]}" for res in results]
    with open(a.out_csv, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(cols)
        for i, r in enumerate(rows):
            w.writerow([r["file"], r["risk"], r["churn_score"], r["ownership_score"],
                        r["coupling_score"], r["loc"]] + [int(res["y"][i]) for res in results])

    # ---- report
    n = len(rows)
    md = [f"# Validation on {a.repo_name}: cutoff {a.cutoff}", "",
          f"Scores use only commits before {a.cutoff} (cutoff commit `{cut_commit[:10]}`), "
          f"weights from config/weights.json "
          f"(churn {W_CHURN}, ownership {W_OWNERSHIP}, coupling {W_COUPLING}), untuned. "
          f"Outcome: distinct bug issues closed {a.cutoff} .. {a.bugs_until} whose merged fix PR "
          f"touched the file.", "",
          f"**Files: {n}** (scored by `risk.py --until {a.cutoff}` and present at the cutoff).", ""]
    if not_at_cutoff:
        md += [f"Scored but not in the cutoff tree (left out): {', '.join(not_at_cutoff)}", ""]
    for res in results:
        rand_hits = TOP_N * res["k"] / n
        md += [f"## Outcome: `{res['csv']}` (labels: {res['labels']})", "",
               f"- Bug issues found: {res['found']}; linked to a merged PR: {res['linked']} "
               f"(**{100 * res['linked'] / res['found']:.1f}% linking rate**)",
               f"- Bug fixes counted on these {n} files: {res['fixes']} (file × issue); "
               f"files with ≥ 1 fix: {res['k']} of {n}",
               f"- Random ranking: expected top-{TOP_N} hit rate {rand_hits:.1f}/{TOP_N}, "
               f"expected share of fixes in top {TOP_N}: {100 * TOP_N / n:.0f}%", ""]
        md += ["| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | "
               f"Top-{TOP_N} hits | Share of fixes in top {TOP_N} |",
               "|---|---|---|---|---|---|---|---|"]
        for p in res["preds"]:
            tie = f" ({p['ties']} tied at cut)" if p["ties"] > 1 else ""
            md.append(f"| {p['name']} | {p['rho']:.2f} | {fmt_p(p['rho_p'])} | "
                      f"[{p['lo']:.2f}, {p['hi']:.2f}] | {p['r']:.2f} | {fmt_p(p['r_p'])} | "
                      f"{p['hits']}/{TOP_N}{tie} | {100 * p['share']:.0f}% |")
        pr, pp = res["partial"]
        md += ["", f"Partial Spearman, risk vs bug fixes controlling for size: "
                   f"**ρ = {pr:.2f}** (p = {fmt_p(pp)}, df = {n - 3})", ""]
        if res["unmatched"]:
            lst = ", ".join(f"`{f}` ({c})" for f, c in sorted(res["unmatched"].items()))
            md += [f"Bug-CSV paths not in the validation set (issues per file): {lst}", ""]
        else:
            md += ["All bug-CSV paths match a file in the validation set.", ""]
        if res["dropped"]:
            md += [f"Rows dropped because the fix merged before the cutoff: {res['dropped']}", ""]

    md += ["## Method notes", "",
           "- Signals are the 0..1 values risk.py feeds into the score (capped at the 95th "
           "percentile), so several files can tie at 1.0; Spearman uses average ranks.",
           f"- Top-{TOP_N} ties are broken by path; \"tied at cut\" counts files sharing the "
           f"{TOP_N}th value, where the hit count partly depends on that arbitrary order.",
           "- Size is non-blank lines at the cutoff commit.",
           f"- Bootstrap: {BOOTSTRAP} resamples of files, seed {SEED}, percentile interval.",
           "- Partial Spearman: Pearson partial correlation on ranks, t-test with n − 3 df.",
           "",
           "## Caveats", "",
           "- **~50% linking**: about half of the bug issues have no merged PR we could find, so "
           "the outcome is an undercount and may be biased toward fixes that follow GitHub's "
           "linking conventions.",
           f"- **Small sample**: {n} files. Confidence intervals are wide; p-values are rough and "
           "the files are not independent (fixes often touch several of them together).",
           "- **File splits are not tracked**: rename tracking follows moves, not splits, so "
           "history of code that moved into a new file stays with the old one, and files "
           "created after the cutoff are left out entirely.",
           "- **Size outliers**: the largest scored files are "
           + ", ".join(f"`{r['file']}` ({r['loc']} lines)"
                       for r in sorted(rows, key=lambda r: -r["loc"])[:3])
           + ". If these are data or benchmark files, they dominate Pearson for size; the "
           "rank-based measures are less affected. They are kept because risk.py scores them.",
           "- One repository, one cutoff; the weights are provisional and were not tuned here.",
           ""]
    with open(a.out_md, "w", encoding="utf-8") as f:
        f.write("\n".join(md))
    print("\n".join(md))
    print(f"saved {a.out_csv}\nsaved {a.out_md}")


if __name__ == "__main__":
    main()
