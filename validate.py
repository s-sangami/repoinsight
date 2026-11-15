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

Secondary analyses (clearly separate from the main result): activity baseline (future
commits, a ceiling), circularity check (fix PRs touching <= 5 scored files), sensitivity
(profiling/ removed), paired-bootstrap difference tests, AUC and top-5/10/15 shares, and the
main table at later cutoffs.

The linking rate is recomputed from link_bugs.py's cache (no network needed while the
cache is warm; --bugs-until must match the date link_bugs.py ran with).

Usage:
    python validate.py <commits.csv> <repo_path> <out.csv> <out.md>
                       [--cutoff 2024-01-01] [--extra-cutoffs 2024-07-01 2025-01-01]
                       [--max-pr-files 5] [--repo-name psf/black]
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
from risk import W_CHURN, W_COUPLING, W_OWNERSHIP, parse_dirs, renames_by_commit, score

sys.stdout.reconfigure(encoding="utf-8")

TOP_N = 10
BOOTSTRAP = 10000
SEED = 0
ACTIVITY = ("activity (future)", "activity")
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


def bug_counts(bugs_csv, cutoff, max_pr_files=None):
    """{file: set(issues)} for fixes merged on/after the cutoff. With max_pr_files, a bug
    counts only through PRs that changed at most that many scored files."""
    with open(bugs_csv, newline="", encoding="utf-8") as f:
        data = list(csv.DictReader(f))
    pr_size = defaultdict(set)
    for r in data:
        pr_size[r["pr"]].add(r["file"])
    issues, dropped = defaultdict(set), 0
    for r in data:
        if r["mergedAt"][:10] < cutoff:       # fix landed before the cutoff: not an outcome
            dropped += 1
            continue
        if max_pr_files and len(pr_size[r["pr"]]) > max_pr_files:
            continue
        issues[r["file"]].add(r["issue"])
    return issues, dropped


def linking(repo_name, repo, labels, since, until, exclude):
    """Cached issues and their links; counts can be taken for any later cutoff."""
    labels = [l.strip() for l in labels.split(",") if l.strip()]
    iss = fetch_issues(repo_name, labels, exclude, since, until, ".gh_cache")
    links, _, _ = link(repo_name, repo, iss, ".gh_cache")
    return iss, links


def link_counts(iss, links, cutoff):
    nums = [n for n, i in iss.items() if i["closedAt"][:10] >= cutoff]
    return len(nums), sum(1 for n in nums if n in links)


def top_n(paths, x, y, k=TOP_N):
    """Top-k by predictor (ties broken by path), its hit count and share of all fixes, and
    how many files tie with the k-th value (a sign the cut is partly arbitrary)."""
    order = sorted(range(len(paths)), key=lambda i: (-x[i], paths[i]))
    top = order[:k]
    hits = sum(1 for i in top if y[i] > 0)
    share = y[top].sum() / y.sum() if y.sum() else float("nan")
    ties = int(np.sum(x == x[order[k - 1]]))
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


def paired_diff(a, b, y, rng):
    """Paired bootstrap of Spearman(a, y) - Spearman(b, y): both use the same resamples."""
    n, d = len(y), []
    for _ in range(BOOTSTRAP):
        i = rng.integers(0, n, n)
        if np.ptp(a[i]) == 0 or np.ptp(b[i]) == 0 or np.ptp(y[i]) == 0:
            continue
        d.append(stats.spearmanr(a[i], y[i]).statistic - stats.spearmanr(b[i], y[i]).statistic)
    lo, hi = np.percentile(d, [2.5, 97.5])
    point = stats.spearmanr(a, y).statistic - stats.spearmanr(b, y).statistic
    return point, lo, hi


def auc(x, y):
    """P(a file with a bug fix outranks one without); ties count half."""
    pos = y > 0
    n1, n0 = int(pos.sum()), int((~pos).sum())
    if not n1 or not n0:
        return float("nan")
    r = stats.rankdata(x)
    return (r[pos].sum() - n1 * (n1 + 1) / 2) / (n1 * n0)


def partial_spearman(x, y, z):
    """Spearman of x and y controlling for z: partial Pearson on ranks, t-test with n-3 df."""
    rx, ry, rz = (stats.rankdata(v) for v in (x, y, z))
    rxy, rxz, ryz = (stats.pearsonr(a, b).statistic for a, b in ((rx, ry), (rx, rz), (ry, rz)))
    r = (rxy - rxz * ryz) / np.sqrt((1 - rxz ** 2) * (1 - ryz ** 2))
    df = len(x) - 3
    t = r * np.sqrt(df / (1 - r ** 2))
    return r, 2 * stats.t.sf(abs(t), df)


def partial_spearman_multi(x, y, controls):
    """Spearman of x and y controlling for several variables: correlate the rank residuals
    after regressing both on the controls' ranks; t-test with n - 2 - k df."""
    Z = np.column_stack([np.ones(len(x))] + [stats.rankdata(c) for c in controls])
    res = []
    for v in (x, y):
        rv = stats.rankdata(v)
        res.append(rv - Z @ np.linalg.lstsq(Z, rv, rcond=None)[0])
    r = stats.pearsonr(*res).statistic
    df = len(x) - 2 - len(controls)
    t = r * np.sqrt(df / (1 - r ** 2))
    return r, 2 * stats.t.sf(abs(t), df), df


def fmt_p(p):
    return f"{p:.3f}" if p >= 0.001 else f"{p:.1e}"


def prepare(commits_csv, repo, cutoff, exclude_dirs=frozenset()):
    """Validation rows for one cutoff: scored before it, in the tree at it, with size."""
    scored, *_ = score(commits_csv, repo, cutoff, exclude_dirs)
    at_cutoff, cut_commit = files_at_cutoff(repo, cutoff)
    rows = [r for r in scored if r["file"] in at_cutoff]
    left_out = sorted(r["file"] for r in scored if r["file"] not in at_cutoff)
    for r in rows:
        r["loc"] = loc(repo, cut_commit, at_cutoff[r["file"]])
    rows.sort(key=lambda r: (-r["risk"], r["file"]))
    return rows, cut_commit, left_out


def y_for(rows, issues):
    return np.array([len(issues.get(r["file"], ())) for r in rows], dtype=float)


def evaluate(rows, y, predictors):
    """Per-predictor statistics against outcome y (one RNG stream, in predictor order)."""
    paths = [r["file"] for r in rows]
    rng = np.random.default_rng(SEED)
    out = []
    for name, key in predictors:
        x = np.array([r[key] for r in rows], dtype=float)
        sp, pe = stats.spearmanr(x, y), stats.pearsonr(x, y)
        lo, hi = boot_spearman(x, y, rng)
        hits, share, ties = top_n(paths, x, y)
        out.append({"name": name, "rho": sp.statistic, "rho_p": sp.pvalue, "lo": lo, "hi": hi,
                    "r": pe.statistic, "r_p": pe.pvalue, "hits": hits, "share": share,
                    "ties": ties})
    return out


def metrics(rows, y, predictors):
    paths = [r["file"] for r in rows]
    out = []
    for name, key in predictors:
        x = np.array([r[key] for r in rows], dtype=float)
        out.append({"name": name, "auc": auc(x, y),
                    **{k: top_n(paths, x, y, k)[1] for k in (5, 10, 15)}})
    return out


def table(preds):
    md = ["| Predictor | Spearman ρ | p | 95% CI (bootstrap) | Pearson r | p | "
          f"Top-{TOP_N} hits | Share of fixes in top {TOP_N} |",
          "|---|---|---|---|---|---|---|---|"]
    for p in preds:
        tie = f" ({p['ties']} tied at cut)" if p["ties"] > 1 else ""
        md.append(f"| {p['name']} | {p['rho']:.2f} | {fmt_p(p['rho_p'])} | "
                  f"[{p['lo']:.2f}, {p['hi']:.2f}] | {p['r']:.2f} | {fmt_p(p['r_p'])} | "
                  f"{p['hits']}/{TOP_N}{tie} | {100 * p['share']:.0f}% |")
    return md


def by_name(preds, name):
    return next(p for p in preds if p["name"] == name)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("commits_csv")
    ap.add_argument("repo_path")
    ap.add_argument("out_csv")
    ap.add_argument("out_md")
    ap.add_argument("--cutoff", default="2024-01-01")
    ap.add_argument("--extra-cutoffs", nargs="*", default=["2024-07-01", "2025-01-01"])
    ap.add_argument("--max-pr-files", type=int, default=5)
    ap.add_argument("--exclude-prefix", default="profiling/",
                    help="path prefix dropped from the sensitivity sections (C, G); '' for none")
    ap.add_argument("--exclude-dirs", default="",
                    help="top-level folders risk.py leaves out for this run (e.g. testing,bench)")
    ap.add_argument("--repo-name", default="psf/black")
    ap.add_argument("--bugs", nargs=2, action="append", metavar=("CSV", "LABELS"))
    ap.add_argument("--bugs-until", default=date.today().isoformat())
    ap.add_argument("--exclude-labels", default="R: not a bug",
                    help="comma-separated labels that drop an issue (as given to link_bugs.py)")
    a = ap.parse_args()
    outcomes = a.bugs or DEFAULT_BUGS
    allp = PREDICTORS + [ACTIVITY]
    excl = {l.strip() for l in a.exclude_labels.split(",") if l.strip()}

    skip = parse_dirs(a.exclude_dirs)
    rows, cut_commit, left_out = prepare(a.commits_csv, a.repo_path, a.cutoff, skip)
    n = len(rows)
    full, *_ = score(a.commits_csv, a.repo_path, None, skip)      # all history, for the activity baseline
    total = {r["file"]: r["churn"] for r in full}
    for r in rows:
        r["activity"] = total.get(r["file"], 0) - r["churn"]
    in_set = {r["file"] for r in rows}
    kept = [r for r in rows if not (a.exclude_prefix and r["file"].startswith(a.exclude_prefix))]
    removed = f" (`{a.exclude_prefix}` files removed)" if a.exclude_prefix else ""
    x_risk = np.array([r["risk"] for r in rows], dtype=float)
    x_churn = np.array([r["churn_score"] for r in rows], dtype=float)
    x_coup = np.array([r["coupling_score"] for r in rows], dtype=float)
    x_loc = np.array([r["loc"] for r in rows], dtype=float)

    extra = {c: prepare(a.commits_csv, a.repo_path, c, skip) for c in a.extra_cutoffs}

    R = []
    for bugs_csv, labels in outcomes:
        issues, dropped = bug_counts(bugs_csv, a.cutoff)
        iss, links = linking(a.repo_name, a.repo_path, labels, a.cutoff, a.bugs_until, excl)
        found, linked = link_counts(iss, links, a.cutoff)
        y = y_for(rows, issues)
        res = {"csv": bugs_csv, "labels": labels, "y": y, "found": found, "linked": linked,
               "dropped": dropped, "fixes": int(y.sum()), "k": int((y > 0).sum()),
               "unmatched": {f: len(v) for f, v in issues.items() if f not in in_set}}
        res["preds"] = evaluate(rows, y, PREDICTORS)                     # MAIN
        res["partial"] = partial_spearman(x_risk, y, x_loc)
        res["activity"] = evaluate(rows, y, allp)                        # secondary
        iss_s, _ = bug_counts(bugs_csv, a.cutoff, a.max_pr_files)
        ys = y_for(rows, iss_s)
        res["y_small"] = ys
        res["small"] = {"fixes": int(ys.sum()), "k": int((ys > 0).sum()),
                        "preds": evaluate(rows, ys, PREDICTORS)}
        yk = y_for(kept, issues)
        res["sens"] = {"n": len(kept), "k": int((yk > 0).sum()), "fixes": int(yk.sum()),
                       "preds": evaluate(kept, yk, PREDICTORS)}
        rng = np.random.default_rng(SEED + 1)
        res["diff"] = {"churn": paired_diff(x_risk, x_churn, y, rng),
                       "coupling": paired_diff(x_risk, x_coup, y, rng)}
        res["metrics"] = metrics(rows, y, allp)
        loc_k = np.array([r["loc"] for r in kept], dtype=float)
        k_of = {name: np.array([r[key] for r in kept], dtype=float) for name, key in PREDICTORS}
        res["size_cmp"] = {
            "n": len(kept), "k": int((yk > 0).sum()),
            "plain": {nm: stats.spearmanr(k_of[nm], yk) for nm in ("risk", "churn", "coupling", "size (LOC)")},
            "partial": {nm: partial_spearman(k_of[nm], yk, loc_k) for nm in ("risk", "churn", "coupling")},
            "diff": paired_diff(k_of["risk"], k_of["size (LOC)"], yk, np.random.default_rng(SEED + 2)),
            "mirror": {
                "risk": partial_spearman_multi(loc_k, yk, [k_of["risk"]]),
                "churn + coupling": partial_spearman_multi(loc_k, yk, [k_of["churn"], k_of["coupling"]]),
            },
            "auc": {nm: auc(k_of[nm], yk) for nm in ("risk", "size (LOC)")},
        }
        res["cutoffs"] = {}
        for c, (crow, ccommit, _) in extra.items():
            ci, _ = bug_counts(bugs_csv, c)
            cy = y_for(crow, ci)
            cf, cl = link_counts(iss, links, c)
            cset = {r["file"] for r in crow}
            res["cutoffs"][c] = {"n": len(crow), "commit": ccommit, "found": cf, "linked": cl,
                                 "fixes": int(cy.sum()), "k": int((cy > 0).sum()),
                                 "preds": evaluate(crow, cy, PREDICTORS),
                                 "unmatched": sorted(f for f in ci if f not in cset)}
        R.append(res)

    # ---- per-file CSV (original columns first)
    def tag(res):
        return res["csv"].removesuffix(".csv").split("bugs", 1)[-1]
    cols = ["path", "risk", "churn", "ownership", "coupling", "loc"] + \
           [f"bugs{tag(r)}" for r in R] + ["activity_after"] + \
           [f"bugs{tag(r)}_pr{a.max_pr_files}" for r in R]
    with open(a.out_csv, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(cols)
        for i, r in enumerate(rows):
            w.writerow([r["file"], r["risk"], r["churn_score"], r["ownership_score"],
                        r["coupling_score"], r["loc"]] + [int(res["y"][i]) for res in R]
                       + [r["activity"]] + [int(res["y_small"][i]) for res in R])

    # ---- report
    m, wide = R[0], R[-1]
    risk0 = by_name(m["preds"], "risk")
    md = [f"# Validation on {a.repo_name}: cutoff {a.cutoff}", "",
          "## Summary", "",
          f"Risk scores built only from commits before {a.cutoff} (cutoff commit "
          f"`{cut_commit[:10]}`; weights churn {W_CHURN}, ownership {W_OWNERSHIP}, "
          f"coupling {W_COUPLING}, untuned) rank the {n} scored files that existed then. The "
          f"outcome is the number of distinct bug issues per file whose merged fix PR touched "
          f"it after the cutoff.", "",
          f"**Main result:** risk vs bug fixes has Spearman ρ = {risk0['rho']:.2f} "
          f"(95% CI [{risk0['lo']:.2f}, {risk0['hi']:.2f}]); {risk0['hits']} of its top "
          f"{TOP_N} files had a bug fix (random: {TOP_N * m['k'] / n:.1f}) and they hold "
          f"{100 * risk0['share']:.0f}% of all fixes (random: {100 * TOP_N / n:.0f}%). "
          f"Controlling for size, ρ = {m['partial'][0]:.2f}. The wide label set gives ρ = "
          f"{by_name(wide['preds'], 'risk')['rho']:.2f}.", "",
          "**Caveats:**", "",
          (f"- **~{100 * m['linked'] / m['found']:.0f}% linking** ({m['linked']}/{m['found']} = "
           f"{100 * m['linked'] / m['found']:.1f}% for `{m['labels']}`): about "
           f"{100 - 100 * m['linked'] / m['found']:.0f}% of bug issues have no merged PR we could find, so the "
           "outcome is an undercount and may favour fixes that follow GitHub's linking conventions."
           if m["found"] else
           f"- **Linking rate unknown**: no bug issues were found for `{m['labels']}` on "
           f"`{a.repo_name}` after {a.cutoff}; check `--repo-name` (owner/repo) and the labels."),
          f"- **Small sample**: {n} files. Intervals are wide and the files are not independent "
          "(one fix often touches several).",
          "- **File splits are not tracked**: rename tracking follows moves, not splits, so code "
          "moved into a new file keeps its history in the old one, and files created after the "
          "cutoff are left out.",
          "- One repository; weights are provisional and were not tuned. The secondary analyses "
          "below are supplementary and do not change the main result.", ""]
    if skip:
        md += [f"Scope: this run scored only files outside the top-level folders "
               f"{', '.join(sorted(skip))} (`--exclude-dirs`, per run; config/weights.json is "
               f"unchanged).", ""]
    if left_out:
        md += [f"Scored but not in the cutoff tree (left out): {', '.join(left_out)}", ""]

    md += ["## Main result", ""]
    for res in R:
        md += [f"### `{res['csv']}` (labels: {res['labels']})", "",
               f"- Bug issues found: {res['found']}; linked to a merged PR: {res['linked']} "
               + (f"(**{100 * res['linked'] / res['found']:.1f}% linking rate**)" if res["found"]
                  else "(**linking rate n/a: no issues found**)"),
               f"- Fixes counted on these {n} files: {res['fixes']} (file × issue); "
               f"files with ≥ 1 fix: {res['k']} of {n}",
               f"- Random ranking: expected top-{TOP_N} hit rate {TOP_N * res['k'] / n:.1f}/{TOP_N}, "
               f"expected share of fixes in top {TOP_N}: {100 * TOP_N / n:.0f}%", ""]
        md += table(res["preds"])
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

    md += ["## Secondary analyses", "",
           "Everything below is supplementary; the main result above is unchanged by it.", ""]

    md += ["### A. Activity baseline (a ceiling, not a fair predictor)", "",
           "Commits per file **after** the cutoff, added as a predictor. It uses future data, "
           "so it shows how far an activity-only ranking could go with hindsight; it is not "
           "available at the cutoff.", ""]
    for res in R:
        act, rk = by_name(res["activity"], "activity (future)"), by_name(res["activity"], "risk")
        md += [f"**`{res['csv']}`**", ""] + table(res["activity"]) + [
            "", f"Takeaway: future activity reaches ρ = {act['rho']:.2f} against risk's "
            f"{rk['rho']:.2f} ({act['hits']}/{TOP_N} hits, {100 * act['share']:.0f}% of fixes in "
            f"its top {TOP_N}).", ""]

    md += [f"### B. Circularity check (fix PRs touching ≤ {a.max_pr_files} scored files)", "",
           f"A bug counts against a file only through PRs that changed at most {a.max_pr_files} "
           "scored files, so broad multi-file PRs (which favour files that change together) "
           "cannot drive the result.", ""]
    for res in R:
        sm = res["small"]
        md += [f"**`{res['csv']}`**: {sm['fixes']} fixes remain of {res['fixes']}; "
               f"files with ≥ 1 fix: {sm['k']} of {n}", ""] + table(sm["preds"])
        r2, c2 = by_name(sm["preds"], "risk"), by_name(sm["preds"], "coupling")
        md += ["", f"Takeaway: risk ρ = {r2['rho']:.2f} (main {by_name(res['preds'], 'risk')['rho']:.2f}); "
               f"coupling ρ = {c2['rho']:.2f} (main {by_name(res['preds'], 'coupling')['rho']:.2f}).", ""]

    if a.exclude_prefix:
        md += [f"### C. Sensitivity: `{a.exclude_prefix}` files removed", "",
               "Those files are dropped from the evaluation set; scores are not recomputed "
               "(the 95th-percentile caps stay as in the main run).", ""]
        for res in R:
            se = res["sens"]
            md += [f"**`{res['csv']}`**: {se['n']} files, {se['k']} with a fix, {se['fixes']} fixes", ""] \
                  + table(se["preds"])
            sz0, sz1 = by_name(res["preds"], "size (LOC)"), by_name(se["preds"], "size (LOC)")
            md += ["", f"Takeaway: size Pearson r {sz0['r']:.2f} → {sz1['r']:.2f}, size ρ "
                   f"{sz0['rho']:.2f} → {sz1['rho']:.2f}; risk ρ "
                   f"{by_name(res['preds'], 'risk')['rho']:.2f} → {by_name(se['preds'], 'risk')['rho']:.2f}.", ""]

    md += ["### D. Difference tests (paired bootstrap, 95% interval)", "",
           f"Spearman(risk) − Spearman(other), resampling files together ({BOOTSTRAP} draws). "
           "An interval containing 0 means no detectable difference.", "",
           "| Outcome | Comparison | Difference | 95% interval | Excludes 0? |",
           "|---|---|---|---|---|"]
    for res in R:
        for name, (d, lo, hi) in res["diff"].items():
            md.append(f"| `{res['csv']}` | risk − {name} | {d:+.3f} | [{lo:+.3f}, {hi:+.3f}] | "
                      f"{'yes' if lo > 0 or hi < 0 else 'no'} |")
    d0 = m["diff"]
    md += ["", f"Takeaway (`{m['labels']}`): risk − churn {d0['churn'][0]:+.2f} "
           f"[{d0['churn'][1]:+.2f}, {d0['churn'][2]:+.2f}]; risk − coupling "
           f"{d0['coupling'][0]:+.2f} [{d0['coupling'][1]:+.2f}, {d0['coupling'][2]:+.2f}].", ""]

    md += ["### E. AUC and share of fixes in the top 5 / 10 / 15", "",
           "AUC: probability that a file with ≥ 1 bug fix outranks one without (0.5 = chance). "
           "Random ranking puts 5/n, 10/n and 15/n of the fixes in those tops.", ""]
    for res in R:
        md += [f"**`{res['csv']}`**", "", "| Predictor | AUC | Top 5 | Top 10 | Top 15 |",
               "|---|---|---|---|---|"]
        for p in res["metrics"]:
            md.append(f"| {p['name']} | {p['auc']:.2f} | {100 * p[5]:.0f}% | "
                      f"{100 * p[10]:.0f}% | {100 * p[15]:.0f}% |")
        md += [f"| random | 0.50 | {100 * 5 / n:.0f}% | {100 * 10 / n:.0f}% | "
               f"{100 * 15 / n:.0f}% |", ""]
    mr = by_name(m["metrics"], "risk")
    md += [f"Takeaway (`{m['labels']}`): risk AUC {mr['auc']:.2f}; its top 5 / 10 / 15 hold "
           f"{100 * mr[5]:.0f}% / {100 * mr[10]:.0f}% / {100 * mr[15]:.0f}% of fixes.", ""]

    if a.extra_cutoffs:
        md += ["### F. Other cutoffs", "",
               "Main table again, scored with history before each cutoff and fixes merged on/after "
               "it. Linking counts come from the cached issue set, filtered by close date.", ""]
        for res in R:
            md += [f"**`{res['csv']}`**", ""]
            for c, cr in res["cutoffs"].items():
                md += [f"Cutoff {c} (`{cr['commit'][:10]}`): {cr['n']} files, {cr['k']} with a fix, "
                       f"{cr['fixes']} fixes; bug issues {cr['found']}, linked {cr['linked']} "
                       f"({100 * cr['linked'] / max(cr['found'], 1):.1f}%)", ""] + table(cr["preds"]) + [""]
                if cr["unmatched"]:
                    md += [f"Bug paths not in this set: {', '.join(cr['unmatched'])}", ""]
        rhos = "; ".join(f"{c} ρ = {by_name(cr['preds'], 'risk')['rho']:.2f}"
                         for c, cr in m["cutoffs"].items())
        md += [f"Takeaway (`{m['labels']}`): risk ρ = {risk0['rho']:.2f} at {a.cutoff}; {rhos}.", ""]

    md += [f"### G. Size-controlled comparison{removed}", "",
           ("Size is the one predictor the benchmark data files distort, so this redoes the "
            "size comparison without them. Evaluation set only; scores are not recomputed. "
            if a.exclude_prefix else
            "Size is compared with the risk score and its signals on the full evaluation set. ")
           + "Partial Spearman controls for lines of code at the cutoff (n − 3 df).", ""]
    for res in R:
        sc = res["size_cmp"]
        df = sc["n"] - 3
        md += [f"**`{res['csv']}`**: {sc['n']} files, {sc['k']} with a fix", "",
               "| Predictor | Spearman ρ (plain) | Partial ρ controlling for size | p |",
               "|---|---|---|---|"]
        for nm, (pr, pp) in sc["partial"].items():
            md.append(f"| {nm} | {sc['plain'][nm].statistic:.2f} | {pr:.2f} | {fmt_p(pp)} |")
        md.append(f"| size (LOC) | {sc['plain']['size (LOC)'].statistic:.2f} | n/a | |")
        d, lo, hi = sc["diff"]
        md += ["", f"Partial tests use df = {df}. Paired bootstrap, Spearman(risk) − Spearman(size): "
               f"**{d:+.2f}** (95% interval [{lo:+.2f}, {hi:+.2f}]; "
               f"{'excludes' if lo > 0 or hi < 0 else 'includes'} 0).", ""]
    md += ["#### Mirror check: does size add anything once the signals are known?", "",
           "Spearman of size with bug fixes, controlling for the named predictor(s)"
           f"{removed}, and AUC for \"file has ≥ 1 bug fix\".", ""]
    for res in R:
        sc = res["size_cmp"]
        md += [f"**`{res['csv']}`**", "", "| Size (LOC) vs bug fixes, controlling for | partial ρ | p | df |",
               "|---|---|---|---|"]
        for nm, (pr, pp, df) in sc["mirror"].items():
            md.append(f"| {nm} | {pr:.2f} | {fmt_p(pp)} | {df} |")
        md += ["", f"AUC{' without `' + a.exclude_prefix + '`' if a.exclude_prefix else ''}: risk {sc['auc']['risk']:.2f}, "
               f"size {sc['auc']['size (LOC)']:.2f}.", ""]
    sc = m["size_cmp"]
    mir = sc["mirror"]
    md += [f"Mirror takeaway (`{m['labels']}`): size controlling for risk ρ = {mir['risk'][0]:.2f} "
           f"(p = {fmt_p(mir['risk'][1])}); controlling for churn + coupling ρ = "
           f"{mir['churn + coupling'][0]:.2f} (p = {fmt_p(mir['churn + coupling'][1])}).", ""]
    md += [f"Takeaway (`{m['labels']}`): with size held fixed, risk ρ = {sc['partial']['risk'][0]:.2f}, "
           f"churn {sc['partial']['churn'][0]:.2f}, coupling {sc['partial']['coupling'][0]:.2f}; "
           f"risk − size = {sc['diff'][0]:+.2f} [{sc['diff'][1]:+.2f}, {sc['diff'][2]:+.2f}].", ""]

    md += ["## Method notes", "",
           "- Signals are the 0..1 values risk.py feeds into the score (capped at the 95th "
           "percentile), so several files can tie at 1.0; Spearman uses average ranks.",
           f"- Top-{TOP_N} ties are broken by path; \"tied at cut\" counts files sharing the "
           f"{TOP_N}th value, where the hit count partly depends on that arbitrary order.",
           "- Size is non-blank lines at the cutoff commit.",
           f"- Bootstrap: {BOOTSTRAP} resamples of files, seed {SEED}, percentile interval.",
           "- Partial Spearman: Pearson partial correlation on ranks, t-test with n − 3 df.",
           "- Bug CSVs come from `link_bugs.py` (issues closed from 2024-01-01); for later "
           "cutoffs, rows are filtered by the PR's merge date.",
           "- Size outliers: the largest scored files are "
           + ", ".join(f"`{r['file']}` ({r['loc']} lines)"
                       for r in sorted(rows, key=lambda r: -r["loc"])[:3]) + ".", ""]
    with open(a.out_md, "w", encoding="utf-8") as f:
        f.write("\n".join(md))
    print("\n".join(md))
    print(f"saved {a.out_csv}\nsaved {a.out_md}")


if __name__ == "__main__":
    main()
