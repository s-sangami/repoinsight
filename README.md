# RepoInsight

RepoInsight shows which files in a GitHub repository are most likely to cause trouble. It reads a repo's git history and gives every source file a 0–100 risk score from three signals:

- **churn**: how many commits touched the file
- **ownership**: how much of the file's history belongs to a single person
- **coupling**: how many other files it regularly changes together with

`risk = 100 × (0.4 × churn + 0.3 × ownership + 0.3 × coupling)`, each signal scaled to 0..1 by its 95th-percentile value. A dashboard shows the riskiest files with plain-language reasons, ownership, recent churn and co-changing files. The score has been checked against real bug fixes (see `validation_black.md` and `validation_pytest.md`).

It also has:

- **Onboarding guide**: an AI-written overview, plus the files that need extra care and who to ask, computed from git history
- **Chat**: questions about the code, answered with cited source files
- **GitHub App**: GitHub sign-in and per-repository settings (high-risk threshold, muted files)

## Screenshots

RepoInsight analysing its own repository.

![Dashboard with risk scores, risk distribution and the files to review first](docs/images/dashboard.png)

![Onboarding guide with an overview and the files that need extra care](docs/images/onboarding.png)

![Chat answering a question about the code, with cited source files](docs/images/chat.png)

## Tech stack

Spring Boot (Java 21), Python, React with Vite, PostgreSQL with pgvector, all-MiniLM-L6-v2 embeddings, Gemini, Docker, Caddy, AWS (EC2 and RDS).

## Current limits

- Only public repositories can be analysed.
- A risk score points to files worth checking. It does not prove that a file has a bug.
- In the deployed setup, a push does not trigger a new analysis.

## Team

Final-year project by Sangami (Python and NLP, evaluation, GitHub App), Vasuki (backend and AWS) and Yuva (frontend).

Scoring details: [docs/scoring-method.md](docs/scoring-method.md). API and JSON shapes: [docs/api-contract.md](docs/api-contract.md).

## Repo layout

| Path | What it is |
|---|---|
| `extract_commits.py`, `risk.py`, `ownership.py` | The scoring pipeline: git history → commits CSV → risk scores |
| `churn.py`, `cochange.py` | Standalone reports for single signals |
| `link_bugs.py`, `validate.py` | Week 2 validation: link bug issues to the PRs and files that fixed them, then compare predictors |
| `backend/` | Spring Boot API (Java 21). Runs the Python pipeline per analysis job; scoring packages are in `backend/requirements-scoring.txt` |
| `frontend/` | React + Vite dashboard |
| `config/weights.json` | Shared config: weights, 95th-percentile cap, risk levels, exclusion rules. Used by `risk.py` and the API |
| `docs/` | `api-contract.md` (the contract) and `scoring-method.md` (how scoring works) |
| `*_files.json`, `*_frontend.json` | Sample outputs for Flask, Requests, Black and Express |
| `validation_*.md`, `validation_*.csv` | Validation results |
| `repos/`, `*.csv` | Local clones and generated data (mostly git-ignored) |

## Run the pipeline on one repo

You need Python 3.11 and `git`. The Python scoring scripts do not need the backend or the frontend.

```bash
python -m venv .venv
source .venv/bin/activate            # Windows: .venv\Scripts\activate
pip install -r backend/requirements-scoring.txt
export PYTHONIOENCODING=utf-8        # Windows PowerShell: $env:PYTHONIOENCODING = "utf-8"

# 1. a full clone with a branch checked out
git clone https://github.com/pallets/flask repos/flask

# 2. history -> commits CSV
python extract_commits.py repos/flask flask_commits.csv

# 3. score (always pass --repo so renames are followed)
python risk.py flask_commits.csv flask_risk.csv --repo repos/flask \
    --json flask_files.json --frontend-json flask_frontend.json
```

This prints the 15 riskiest files and writes the CSV, the API-shaped JSON (`--json`) and the dashboard JSON (`--frontend-json`). For Flask it should score 24 files, with `src/flask/sansio/app.py` first at 79.1.

Useful options: `--until 2024-01-01` scores using only earlier history; `--exclude-dirs testing,bench` leaves out those top-level folders for one run without touching `config/weights.json`.

## Backend and frontend

- Backend: from `backend/`, run `./mvnw spring-boot:run`. Settings, including the database and the paths to the Python scripts, are in `backend/src/main/resources/application.properties`.
- Frontend: from `frontend/`, run `npm install` and `npm run dev`.

### Java and the RAG index

The backend needs **JDK 21** (JDK 17 cannot compile it). The RAG index embeds code with all-MiniLM-L6-v2 through onnxruntime, a native library, and the database must be the `pgvector/pgvector:pg16` image from `docker-compose.yml`.

**Windows:** onnxruntime fails to load ("DLL initialization routine failed") when the JDK's own `bin\msvcp140.dll` is older than 14.40, because that copy shadows the system's. Tested: **Temurin 21.0.13** (`winget install EclipseAdoptium.Temurin.21.JDK`) bundles 14.40.33810 and works, with all backend tests passing and none skipped. IntelliJ's bundled JBR 21.0.9 (14.29) and JDK 24 (14.36) do not work. Check a JDK with `Get-Item "$env:JAVA_HOME\bin\msvcp140.dll" | % { $_.VersionInfo.ProductVersion }`. If the library cannot load, `MiniLmEmbedderTest` is skipped with that reason and the indexer marks the commit `failed` ("Indexing failed unexpectedly."), so the rest of the app still works. Not yet checked: Linux/Docker base images (glibc ones should work; Alpine/musl probably will not).
