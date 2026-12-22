# RepoInsight AWS Deployment (ap-south-1)

## 1. RDS PostgreSQL 16

Create an RDS instance in ap-south-1:

- Engine: PostgreSQL 16
- Instance class: db.t3.micro (or db.t3.small for production load)
- Storage: 20 GB gp3, encryption on
- Database name: `repoinsight`
- Publicly accessible: **No**
- Security group: allow inbound 5432 only from the EC2 security group (see section 4)

After the instance is available, connect and enable pgvector:

```sql
CREATE EXTENSION IF NOT EXISTS vector;
```

Save the endpoint, username and password in AWS Secrets Manager (see section 3).

## 2. EC2 instance

- Region: ap-south-1
- AMI: Amazon Linux 2023 or Ubuntu 24.04
- Instance type: t3.medium (2 vCPU, 4 GB — analysis clones repos and the JVM needs ~1.5 GB)
- Elastic IP: allocate one and associate it with the instance
- Storage: 30 GB gp3 (repos are cloned to disk during analysis)

Install Docker and Docker Compose:

```bash
# Amazon Linux 2023
sudo dnf install -y docker
sudo systemctl enable --now docker
sudo usermod -aG docker ec2-user
# Install Docker Compose plugin
sudo mkdir -p /usr/local/lib/docker/cli-plugins
sudo curl -SL https://github.com/docker/compose/releases/latest/download/docker-compose-linux-x86_64 \
  -o /usr/local/lib/docker/cli-plugins/docker-compose
sudo chmod +x /usr/local/lib/docker/cli-plugins/docker-compose
```

## 3. AWS Secrets Manager

Store each secret individually or as one JSON secret. The following values must be in Secrets Manager:

- `DB_PASSWORD`
- `GITHUB_APP_PRIVATE_KEY`
- `GITHUB_CLIENT_SECRET`
- `GITHUB_WEBHOOK_SECRET`
- `GEMINI_API_KEY`

**The GitHub App private key (PEM) goes straight into Secrets Manager. It is never pasted into chat, committed to git, written to a file on disk, or included in any document.**

To inject secrets into the `.env` file at deploy time, retrieve them from Secrets Manager:

```bash
# Example: retrieve a single secret value
aws secretsmanager get-secret-value --secret-id repoinsight/db-password \
  --query SecretString --output text
```

Copy `deploy/.env.example` to `.env` on the EC2 instance and fill in every value. The `.env` file must never be committed to git.

### Other settings (not secrets)

These also go in `.env`; none needs Secrets Manager.

| Variable | Default | Notes |
|---|---|---|
| `APP_FRONTEND_URL` | none, required | The public `https` URL of the dashboard. Compose refuses to start when it is unset or empty. Sign-in redirects the browser here |
| `APP_CORS_ALLOWED_ORIGINS` | `APP_FRONTEND_URL` (via compose) | Comma-separated exact origins, no wildcards. Must be scheme + host only, no trailing slash, no path (e.g. `https://repoinsight.example.com`). Defaults to `APP_FRONTEND_URL` in compose, which is correct when Caddy serves both the frontend and proxies the API on the same origin. Override only when the frontend is on a different origin |
| `GEMINI_MAX_OUTPUT_TOKENS` | `4096` | Output limit for the onboarding overview; may include reasoning tokens |
| `APP_CHAT_ENABLED` | `true` | Defaults to `true` in compose. When enabled, `GEMINI_API_KEY` must be set — the backend refuses to start without it (`ChatStartupCheck`). Set to `false` to disable chat |
| `APP_INDEX_EXTENSIONS` | `.py,.java,.js,.jsx,.ts,.tsx,.go` | Comma-separated file extensions the indexer processes. A repo with none of these extensions and only a README gets a README-only index. Adding other languages may need a code change (`NonPythonFileFilter` / `RepoChunker`) or at minimum testing |
| `ANALYSIS_REQUESTS_PER_MINUTE` | `5` | `POST /api/analyze`, per client IP |
| `APP_CHAT_REQUESTS_PER_MINUTE` | `10` | Chat, per client IP |
| `APP_SETTINGS_READS_PER_MINUTE` | `60` | Settings reads, per repo |
| `APP_SETTINGS_WRITES_PER_MINUTE` | `10` | Settings writes, per repo |
| `APP_INSTALLATIONS_READS_PER_MINUTE` | `60` | `GET /api/installations` |

Every rate limit must be at least 1; 0 or less stops the backend at startup.

## 4. Security groups

### EC2 security group (`repoinsight-ec2-sg`)

| Type | Port | Source |
|---|---|---|
| SSH | 22 | Your admin IP only (e.g. `203.0.113.1/32`) |
| HTTP | 80 | `0.0.0.0/0` |
| HTTPS | 443 | `0.0.0.0/0` |

### RDS security group (`repoinsight-rds-sg`)

| Type | Port | Source |
|---|---|---|
| PostgreSQL | 5432 | `repoinsight-ec2-sg` (the EC2 security group) |

RDS port 5432 must **never** be open to the public internet.

## 5. Build the frontend

Build on your local machine or in CI — not on the EC2 instance. The t3.medium has 4 GB of RAM, and `npm ci` + `npm run build` with Vite needs Node.js and can use over 1 GB; building locally avoids installing Node on the server and keeps memory free for the JVM.

```bash
cd frontend
npm ci
npm run build          # output: frontend/dist/
```

**Important:** `VITE_API_BASE_URL` must be unset or empty for the production build. The frontend's `API_BASE_URL` defaults to `''` (empty string) when the env var is absent (`frontend/src/api/client.js:15`), which makes all API calls relative to the same origin — exactly what a Caddy reverse-proxy setup needs. Setting it to a value would break same-origin requests.

Copy `dist/` to the server:

```bash
# From your local machine (or CI runner):
scp -r frontend/dist/ ec2-user@<ELASTIC_IP>:/home/ec2-user/repoinsight-dist/

# Or with rsync (faster for repeat deploys):
rsync -avz --delete frontend/dist/ ec2-user@<ELASTIC_IP>:/home/ec2-user/repoinsight-dist/
```

## 6. Caddy reverse proxy (HTTPS)

Caddy provides automatic HTTPS and serves the frontend's static files. It forwards API and auth requests to the backend on `127.0.0.1:8080`.

### Path prefixes

The backend exposes these public path prefixes (found by grepping `@RequestMapping` / `@*Mapping` in the controllers):

| Prefix | Controller | Forwarded? |
|---|---|---|
| `/api/*` | AnalysisController, OnboardingController, ChatController, SettingsController, InstallationController, GitHubWebhookController (`/api/github/webhook`) | Yes — `reverse_proxy` |
| `/auth/*` | GitHubOAuthController (`/auth/github/login`, `/auth/github/callback`) | Yes — `reverse_proxy` |
| `/ingest`, `/commits`, `/files` | IngestController, FileController | No — internal / sync controllers, `APP_SYNC_ENABLED=false` in prod compose |
| `/issues`, `/issues/sync`, `/prs`, `/prs/sync` | IssueController, PrController | No — gated by `@ConditionalOnProperty(app.sync.enabled)`, disabled in prod |

Only `/api/*` and `/auth/*` need forwarding. The sync controllers (`/ingest`, `/commits`, `/files`, `/issues`, `/prs`) are disabled by `APP_SYNC_ENABLED: "false"` in compose and do not need Caddy rules.

### Caddyfile

Save as `/etc/caddy/Caddyfile`. Replace `<YOUR_DOMAIN>` with the actual domain or `<ELASTIC_IP>.sslip.io`:

```
<YOUR_DOMAIN> {
    # API and OAuth — forward to the Spring Boot backend
    handle /api/* {
        reverse_proxy 127.0.0.1:8080
    }
    handle /auth/* {
        reverse_proxy 127.0.0.1:8080
    }

    # Frontend — serve static files with SPA fallback
    handle {
        root * /home/ec2-user/repoinsight-dist
        try_files {path} /index.html
        file_server
    }

    header {
        X-Content-Type-Options nosniff
        X-Frame-Options DENY
        Referrer-Policy strict-origin-when-cross-origin
    }
}
```

sslip.io resolves `1.2.3.4.sslip.io` to `1.2.3.4`, and Caddy auto-provisions a Let's Encrypt certificate.

Install and start Caddy:

```bash
# Amazon Linux 2023 / RHEL
sudo dnf install -y 'dnf-command(copr)'
sudo dnf copr enable -y @caddy/caddy
sudo dnf install -y caddy
sudo systemctl enable --now caddy
```

After editing the Caddyfile, reload:

```bash
sudo systemctl reload caddy
```

## 7. Build and start

On the EC2 instance, clone the repo and run:

```bash
cd repoinsight-shared

# Build the Docker image and start both containers
docker compose -f docker-compose.prod.yml --env-file .env up -d --build
```

The backend starts on port 8080 (internal). Caddy proxies it on 443.

### Check logs

```bash
# Backend logs
docker compose -f docker-compose.prod.yml logs -f backend

# Database logs
docker compose -f docker-compose.prod.yml logs -f db
```

### Health check

Once a repo has been analysed (e.g. `pallets/click`), verify the onboarding endpoint:

```bash
curl -s https://<ELASTIC_IP>.sslip.io/api/repos/pallets/click/onboarding | head -c 200
```

Expected: HTTP 200 with JSON containing `"indexStatus":{"state":"ready",...}`.

If the repo has not been analysed yet, trigger an analysis first:

```bash
curl -s -X POST -H "Content-Type: application/json" \
  -d '{"repoUrl":"https://github.com/pallets/click"}' \
  https://<ELASTIC_IP>.sslip.io/api/analyze
```

Poll the returned `jobId` until `status` is `done`, then retry the onboarding endpoint.

## 8. Open items

- ~~Frontend serving strategy~~: resolved — Caddy serves `dist/` on the same origin and proxies `/api/*` and `/auth/*` to the backend (see section 6).
- ~~Demo domain~~: sslip.io. If Let's Encrypt rate-limits the certificate, switch to a DuckDNS subdomain on the day — update the domain in the Caddyfile, `APP_FRONTEND_URL` in `.env`, and the GitHub App's callback URL and webhook URL.
- ~~RDS backup~~: automated backup retention 1 day, smallest working instance class (db.t3.micro), single-AZ. The instance is deleted after the demo.

### After the demo

Delete these resources so nothing keeps billing:

1. RDS instance (delete, skip final snapshot)
2. EC2 instance and its Elastic IP
3. Secrets Manager secrets (`repoinsight/*`)
4. The GitHub App (or disable the webhook and revoke the private key)
