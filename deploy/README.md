# RepoInsight AWS Deployment (ap-south-1)

## 1. RDS PostgreSQL 16

Create an RDS instance in ap-south-1:

- Engine: PostgreSQL 16
- Instance class: db.t3.micro (or db.t3.small for production load)
- Storage: 20 GB gp3, encryption on
- Database name: `repoinsight`
- Publicly accessible: **No**
- Security group: allow inbound 5432 only from the EC2 security group (see section 4)

After the instance is available, enable pgvector. The application also runs `CREATE EXTENSION IF NOT EXISTS vector` on startup (`IndexSchemaInitializer.java:64` via `index-chunks.sql:2`), so this step is idempotent, but running it manually first confirms the RDS connection works.

Install the PostgreSQL client on the EC2 instance:

```bash
sudo apt-get install -y postgresql-client
```

Connect to the RDS instance (the RDS security group must allow port 5432 from the EC2 security group — see section 4). Use an interactive password prompt; never put the password on the command line:

```bash
psql "host=<rds-endpoint> port=5432 dbname=repoinsight user=<DB_USERNAME> sslmode=require"
```

Then run:

```sql
CREATE EXTENSION IF NOT EXISTS vector;
\dx   -- verify: should list "vector"
\q
```

Save the endpoint, username and password in AWS Secrets Manager (see section 3).

## 2. EC2 instance

- Region: ap-south-1
- AMI: Ubuntu 24.04 LTS
- Instance type: t3.medium (2 vCPU, 4 GB — analysis clones repos and the JVM needs ~1.5 GB)
- Elastic IP: allocate one and associate it with the instance
- Storage: 30 GB gp3 (repos are cloned to disk during analysis)
- IAM instance role: attach a role with the policy in section 3

Install Docker, Docker Compose and the AWS CLI:

```bash
# Ubuntu 24.04
sudo apt-get update && sudo apt-get install -y docker.io docker-compose-v2 unzip
sudo systemctl enable --now docker
sudo usermod -aG docker ubuntu

# AWS CLI v2 (Ubuntu 24.04 has no apt package for it)
curl "https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip" -o /tmp/awscliv2.zip
unzip -qo /tmp/awscliv2.zip -d /tmp
sudo /tmp/aws/install
rm -rf /tmp/awscliv2.zip /tmp/aws
```

Attach the IAM instance role (the role with the `repoinsight/*` policy from section 3) to the EC2 instance in the AWS console (Actions → Security → Modify IAM role). Verify:

```bash
aws sts get-caller-identity          # must show the role ARN, not a user
aws secretsmanager get-secret-value \
  --secret-id repoinsight/db-password \
  --query SecretString --output text >/dev/null && echo OK
```

## 3. AWS Secrets Manager and IAM

Create each secret individually in Secrets Manager under the `repoinsight/` prefix. For every secret, choose **"Other type of secret"** and use the **"Plaintext"** tab (not key/value JSON). For the private key, paste the entire PEM text as plaintext (including the `-----BEGIN` and `-----END` lines).

| Secret name | Variable |
|---|---|
| `repoinsight/db-password` | `DB_PASSWORD` |
| `repoinsight/github-app-private-key` | `GITHUB_APP_PRIVATE_KEY` |
| `repoinsight/github-client-secret` | `GITHUB_CLIENT_SECRET` |
| `repoinsight/github-webhook-secret` | `GITHUB_WEBHOOK_SECRET` |
| `repoinsight/gemini-api-key` | `GEMINI_API_KEY` |

**The GitHub App private key (PEM) is stored with real newlines in Secrets Manager.** The backend accepts both real newlines and literal `\n` sequences (`GitHubAppCredentials.java:115`). It is never committed to git or written to a file on the server.

`deploy/start.sh` reads all secrets from Secrets Manager via the EC2 instance role and exports them into the process environment only — no `.env` file with secrets is ever written to disk. The secret values are still visible to root on the host and in `docker inspect` of the running container.

### IAM instance role

Attach a role to the EC2 instance with this policy (replace `<region>` and `<account-id>`):

```json
{
    "Version": "2012-10-17",
    "Statement": [{
        "Effect": "Allow",
        "Action": "secretsmanager:GetSecretValue",
        "Resource": "arn:aws:secretsmanager:<region>:<account-id>:secret:repoinsight/*"
    }]
}
```

### Non-secret settings

Non-secret settings go in `/home/ubuntu/deploy.env` (see `deploy/deploy.env.example`). The file is sourced by `deploy/start.sh` before the stack starts. It is git-ignored and must not contain secrets.

| Variable | Default | Notes |
|---|---|---|
| `APP_FRONTEND_URL` | none, required | The public `https` URL of the dashboard — scheme and host only, no trailing slash, no path (e.g. `https://repoinsight.example.com`). Compose refuses to start when it is unset or empty. Sign-in redirects the browser here |
| `DB_URL` | none, required | JDBC connection string, e.g. `jdbc:postgresql://<rds-endpoint>:5432/repoinsight`. Plain config — from the RDS console |
| `DB_USERNAME` | none, required | Postgres admin user. Plain config — from the RDS setup |
| `GITHUB_APP_ID` | none, required | Numeric App ID from the GitHub App settings page. Plain config |
| `GITHUB_CLIENT_ID` | none, required | OAuth Client ID from the GitHub App settings page. Plain config |
| `GITHUB_OAUTH_CALLBACK_URL` | none, required | `https://<host>/auth/github/callback` — must match the GitHub App's callback setting exactly. Plain config |
| `APP_CHAT_MODELS` | `gemini-3.8-flash,gemini-3.5-flash-lite` | Comma-separated model IDs offered in the chat model selector. Plain config |
| `APP_CORS_ALLOWED_ORIGINS` | `APP_FRONTEND_URL` (via compose) | Comma-separated exact origins, no wildcards. Scheme and host only, no trailing slash, no path. Defaults to `APP_FRONTEND_URL` in compose, which is correct when Caddy serves both the frontend and proxies the API on the same origin. Override only when the frontend is on a different origin |
| `GEMINI_MAX_OUTPUT_TOKENS` | `4096` | Output limit for the onboarding overview; may include reasoning tokens |
| `APP_CHAT_ENABLED` | `true` | Defaults to `true` in compose. When enabled, `GEMINI_API_KEY` must be set — the backend refuses to start without it (`ChatStartupCheck`). Set to `false` to disable chat |
| `APP_INDEX_EXTENSIONS` | `.py,.java,.js,.jsx,.ts,.tsx,.go` | Comma-separated file extensions the indexer processes. A repo with none of these extensions and only a README gets a README-only index. Adding other languages may need a code change (`NonPythonFileFilter` / `RepoChunker`) or at minimum testing |
| `ANALYSIS_REQUESTS_PER_MINUTE` | `5` | `POST /api/analyze`, per client IP |
| `APP_CHAT_REQUESTS_PER_MINUTE` | `10` | Chat, per client IP |
| `APP_SETTINGS_READS_PER_MINUTE` | `60` | Settings reads, per repo |
| `APP_SETTINGS_WRITES_PER_MINUTE` | `10` | Settings writes, per repo |
| `APP_INSTALLATIONS_READS_PER_MINUTE` | `60` | `GET /api/installations` |

Every rate limit must be at least 1; 0 or less stops the backend at startup.

All variables marked "none, required" (plus the five secrets) use `${VAR:?message}` in `docker-compose.prod.yml`. Compose refuses to start and names the missing variable if any is unset or empty.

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

Copy `dist/` to the server and set ownership:

```bash
# On the EC2 instance (first time only):
sudo mkdir -p /var/www/repoinsight
sudo chown ubuntu:ubuntu /var/www/repoinsight

# From your local machine (or CI runner):
rsync -avz --delete frontend/dist/ ubuntu@<ELASTIC_IP>:/var/www/repoinsight/
```

## 6. Caddy reverse proxy (HTTPS)

Caddy provides automatic HTTPS and serves the frontend's static files. It forwards API and auth requests to the backend on `127.0.0.1:8080`.

### Path prefixes

The backend exposes these public path prefixes (found by grepping `@RequestMapping` / `@*Mapping` in the controllers):

| Prefix | Controller | Forwarded? |
|---|---|---|
| `/api/*` | AnalyzeController, OnboardingController, ChatController, SettingsController, InstallationsController, GithubWebhookController (`/api/github/webhook`) | Yes — `reverse_proxy` |
| `/auth/*` | OAuthController (`/auth/github/login`, `/auth/github/callback`) | Yes — `reverse_proxy` |
| `/ingest`, `/commits`, `/files` | IngestController, FileController | No — always registered (no `@ConditionalOnProperty`), but Caddy does not forward these paths and the backend port is bound to `127.0.0.1` only |
| `/issues`, `/issues/sync`, `/prs`, `/prs/sync` | IssueController, PrController | No — gated by `@ConditionalOnProperty(name = "app.sync.enabled")`, disabled when `APP_SYNC_ENABLED=false` |

Only `/api/*` and `/auth/*` need forwarding. The `/issues` and `/prs` controllers are disabled by `APP_SYNC_ENABLED: "false"` in compose. The `/ingest`, `/commits` and `/files` endpoints are **not** disabled by that flag (they have no `@ConditionalOnProperty`), but they are unreachable from the internet because Caddy forwards only `/api/*` and `/auth/*`, and the backend port (`127.0.0.1:8080`) is not published to external interfaces.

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
        root * /var/www/repoinsight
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
# Ubuntu 24.04
sudo apt-get install -y debian-keyring debian-archive-keyring apt-transport-https
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | sudo gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' | sudo tee /etc/apt/sources.list.d/caddy-stable.list
sudo apt-get update && sudo apt-get install -y caddy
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

# start.sh reads secrets from Secrets Manager, sources deploy.env, and starts the stack
bash deploy/start.sh
```

The backend starts on port 8080 (bound to `127.0.0.1` only). Caddy proxies it on 443.

> **Note:** The production stack connects to RDS directly — there is no local database container. For local development, use the dev compose file at the repo root:
>
> ```bash
> docker compose up -d
> ```

### Operating the stack

Because `docker-compose.prod.yml` uses `${VAR:?message}` for required variables, plain `docker compose` commands fail in a fresh shell where the variables are not set. Use `deploy/start.sh` — it loads the secrets and settings, then passes its arguments to compose:

```bash
./deploy/start.sh                # default: up -d
./deploy/start.sh logs -f backend
./deploy/start.sh ps
./deploy/start.sh down
./deploy/start.sh up -d --build  # rebuild after a code change
```

Alternatively, use plain Docker commands that need no variables:

```bash
docker ps                                    # list running containers
docker logs -f repoinsight-backend           # backend logs
docker restart repoinsight-backend           # restart the backend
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

### Survive a reboot

The backend service has `restart: unless-stopped` in `docker-compose.prod.yml`. Docker restarts the container after a reboot using the environment already stored in the container, so `deploy/start.sh` is needed only for the first start, after changing any secret or setting, and whenever the container is recreated (`docker compose … up --force-recreate`).

Prerequisites for automatic restart:

- Docker must be enabled at boot: `sudo systemctl enable docker` (included in the install steps above).
- Caddy is a systemd service enabled by the package — it starts automatically on boot.

Reboot test:

```bash
sudo reboot
# After the instance comes back:
docker ps                # repoinsight-backend should be Up
curl -s -o /dev/null -w "%{http_code}" https://<ELASTIC_IP>.sslip.io/   # should be 200
```

## 8. Open items

- ~~Frontend serving strategy~~: resolved — Caddy serves `dist/` on the same origin and proxies `/api/*` and `/auth/*` to the backend (see section 6).
- ~~Demo domain~~: sslip.io. If Let's Encrypt rate-limits the certificate, switch to a DuckDNS subdomain on the day — update the domain in the Caddyfile, `APP_FRONTEND_URL` in `deploy.env`, and the GitHub App's callback URL and webhook URL.
- ~~RDS backup~~: automated backup retention 1 day, smallest working instance class (db.t3.micro), single-AZ. The instance is deleted after the demo.

### After the demo

Delete these resources so nothing keeps billing:

1. RDS instance (delete, skip final snapshot)
2. EC2 instance and its Elastic IP
3. Secrets Manager secrets (`repoinsight/*`)
4. The GitHub App (or disable the webhook and revoke the private key)
