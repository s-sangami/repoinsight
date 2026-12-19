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
| `APP_CORS_ALLOWED_ORIGINS` | empty | Comma-separated exact origins, no wildcards. Empty means no cross-origin access, and a same-origin dashboard needs none for CORS. **Exception:** saving repo settings (`POST /api/settings/{owner}/{repo}`) returns 403 unless the request's `Origin` is listed, even same-origin |
| `GEMINI_MAX_OUTPUT_TOKENS` | `4096` | Output limit for the onboarding overview; may include reasoning tokens |
| `APP_CHAT_ENABLED` | `true` (fixed in compose) | `docker-compose.prod.yml` hardcodes it, so `.env` cannot change it |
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

## 5. Caddy reverse proxy (HTTPS)

Caddy provides automatic HTTPS. For a quick deployment without a custom domain, use sslip.io with the Elastic IP.

Sample Caddyfile (save as `/etc/caddy/Caddyfile`):

```
<ELASTIC_IP>.sslip.io {
    reverse_proxy localhost:8080

    header {
        X-Content-Type-Options nosniff
        X-Frame-Options DENY
        Referrer-Policy strict-origin-when-cross-origin
    }
}
```

Replace `<ELASTIC_IP>` with the actual Elastic IP (dots, not dashes). sslip.io resolves `1.2.3.4.sslip.io` to `1.2.3.4`, and Caddy auto-provisions a Let's Encrypt certificate.

Install and start Caddy:

```bash
# Amazon Linux 2023 / RHEL
sudo dnf install -y 'dnf-command(copr)'
sudo dnf copr enable -y @caddy/caddy
sudo dnf install -y caddy
sudo systemctl enable --now caddy
```

## 6. Build and start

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

## 7. Open items

- TODO for Sangami: confirm the frontend serving strategy (same Caddy instance serving `dist/`, or a separate origin). If separate, `APP_CORS_ALLOWED_ORIGINS` must list that origin, and the Caddyfile needs a second block for the frontend.
- TODO for Sangami: decide on a custom domain or confirm sslip.io is acceptable for the demo.
- TODO for Sangami: confirm backup strategy for the RDS instance (automated snapshots are on by default, but retention period should be agreed).
