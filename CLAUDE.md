# RepoInsight

## Risk score

risk = 100 × (0.4 churn + 0.3 ownership + 0.3 coupling)

- Each signal is scaled to 0..1 by dividing by its 95th-percentile value, capped at 1, so one extreme file can't flatten the rest.
- Always pass `--repo` to `risk.py`. It uses git's rename records to join a file's history across moves and drops files that no longer exist at HEAD.

## Known limitations

- File splits aren't captured by rename tracking. For example, `models.py` shows 735 commits here vs Git's 832.
