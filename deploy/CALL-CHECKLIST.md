# Thursday Call — Deployment Checklist

Every command below comes from `deploy/README.md` or the repo files.
Placeholders: `<ELASTIC_IP>`, `<account-id>`, `<rds-endpoint>`, `<DB_USERNAME>`, `<YOUR_DOMAIN>`.

---

## 1. AWS — RDS PostgreSQL 16

**Who:** Sangami (AWS Console)

Create the RDS instance in ap-south-1:

- Engine: PostgreSQL 16
- Instance class: db.t3.micro
- Storage: 20 GB gp3, encryption on
- Database name: `repoinsight`
- Publicly accessible: **No**
- Security group: allow inbound 5432 only from the EC2 security group

**Expected:** Instance status "Available" in the RDS console. Note the endpoint.

---

## 2. AWS — Elastic IP

**Who:** Sangami (AWS Console)

Allocate an Elastic IP in ap-south-1. Associate it with the EC2 instance (created next).

**Expected:** An IPv4 address, e.g. `13.x.x.x`.

---

## 3. AWS — EC2 instance

**Who:** Sangami (AWS Console)

- Region: ap-south-1
- AMI: Ubuntu 24.04 LTS
- Instance type: t3.medium
- Storage: 30 GB gp3
- Associate the Elastic IP from step 2

**Expected:** Instance running, SSH accessible.

---

## 4. AWS — Security groups

**Who:** Sangami (AWS Console)

### EC2 security group (`repoinsight-ec2-sg`)

| Type | Port | Source |
|---|---|---|
| SSH | 22 | Admin IP only (e.g. `203.0.113.1/32`) |
| HTTP | 80 | `0.0.0.0/0` |
| HTTPS | 443 | `0.0.0.0/0` |

### RDS security group (`repoinsight-rds-sg`)

| Type | Port | Source |
|---|---|---|
| PostgreSQL | 5432 | `repoinsight-ec2-sg` |

**Expected:** Both security groups created and attached to their respective resources.

---

## 5. AWS — IAM instance role

**Who:** Sangami (AWS Console)

Create a role with this policy (replace `<region>` and `<account-id>`):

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

Attach the role to the EC2 instance (Actions → Security → Modify IAM role).

**Verify on EC2:**

```bash
aws sts get-caller-identity          # must show the role ARN, not a user
```

**Expected:** Output shows the role ARN.

---

## 6. AWS — Secrets Manager

**Who:** Sangami types the secret

Create each secret individually under the `repoinsight/` prefix. Choose "Other type of secret", "Plaintext" tab.

| Secret name | Variable |
|---|---|
| `repoinsight/db-password` | `DB_PASSWORD` |
| `repoinsight/github-app-private-key` | `GITHUB_APP_PRIVATE_KEY` |
| `repoinsight/github-client-secret` | `GITHUB_CLIENT_SECRET` |
| `repoinsight/github-webhook-secret` | `GITHUB_WEBHOOK_SECRET` |
| `repoinsight/gemini-api-key` | `GEMINI_API_KEY` |

For the private key, paste the entire PEM text as plaintext (including `-----BEGIN` and `-----END` lines).

**Verify on EC2:**

```bash
aws secretsmanager get-secret-value \
  --secret-id repoinsight/db-password \
  --query SecretString --output text >/dev/null && echo OK
```

**Expected:** `OK`

---

## 7. EC2 — Install Docker, Compose, AWS CLI

**Who:** Sangami (SSH into EC2)

```bash
sudo apt-get update && sudo apt-get install -y docker.io docker-compose-v2 unzip
sudo systemctl enable --now docker
sudo usermod -aG docker ubuntu
```

Log out and back in for the group change, then:

```bash
curl "https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip" -o /tmp/awscliv2.zip
unzip -qo /tmp/awscliv2.zip -d /tmp
sudo /tmp/aws/install
rm -rf /tmp/awscliv2.zip /tmp/aws
```

**Expected:**

```bash
docker --version    # Docker version 2x.x.x
docker compose version  # Docker Compose version v2.x.x
aws --version       # aws-cli/2.x.x
```

---

## 8. EC2 — pgvector extension on RDS

**Who:** Sangami (SSH into EC2)

```bash
sudo apt-get install -y postgresql-client
```

```bash
psql "host=<rds-endpoint> port=5432 dbname=repoinsight user=<DB_USERNAME> sslmode=require"
```

**Sangami types the secret** (DB password at the interactive prompt).

Then run:

```sql
CREATE EXTENSION IF NOT EXISTS vector;
\dx   -- verify: should list "vector"
\q
```

**Expected:** `\dx` lists the `vector` extension.

---

## 9. EC2 — Install Caddy

**Who:** Sangami (SSH into EC2)

```bash
sudo apt-get install -y debian-keyring debian-archive-keyring apt-transport-https
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | sudo gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' | sudo tee /etc/apt/sources.list.d/caddy-stable.list
sudo apt-get update && sudo apt-get install -y caddy
sudo systemctl enable --now caddy
```

**Expected:** `sudo systemctl status caddy` shows `active (running)`.

---

## 10. EC2 — Caddyfile

**Who:** Sangami (SSH into EC2)

Save as `/etc/caddy/Caddyfile` (replace `<YOUR_DOMAIN>` with the domain or `<ELASTIC_IP>.sslip.io`):

```
<YOUR_DOMAIN> {
    handle /api/* {
        reverse_proxy 127.0.0.1:8080
    }
    handle /auth/* {
        reverse_proxy 127.0.0.1:8080
    }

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

```bash
sudo systemctl reload caddy
```

**Expected:** No errors; `sudo systemctl status caddy` still active.

---

## 11. EC2 — Clone the repo

**Who:** Sangami (SSH into EC2)

```bash
git clone https://github.com/s-sangami/repoinsight.git repoinsight-shared
cd repoinsight-shared
```

**Expected:** Clean clone with `deploy/start.sh` present.

---

## 12. EC2 — deploy.env

**Who:** Sangami (SSH into EC2)

```bash
sudo mkdir -p /var/www/repoinsight
sudo chown ubuntu:ubuntu /var/www/repoinsight
cp deploy/deploy.env.example /home/ubuntu/deploy.env
```

Edit `/home/ubuntu/deploy.env` and fill in the required values:

- `DB_URL=jdbc:postgresql://<rds-endpoint>:5432/repoinsight`
- `DB_USERNAME=<DB_USERNAME>`
- `GITHUB_APP_ID=<numeric id>`
- `GITHUB_CLIENT_ID=<oauth client id>`
- `GITHUB_OAUTH_CALLBACK_URL=https://<YOUR_DOMAIN>/auth/github/callback`
- `APP_FRONTEND_URL=https://<YOUR_DOMAIN>`

**Sangami types the secret** — no secrets go in this file; they come from Secrets Manager via `start.sh`.

**Expected:** File saved with all required values filled.

---

## 13. Local — Build the frontend

**Who:** Sangami (local machine)

```bash
cd frontend
npm ci
npm run build          # output: frontend/dist/
```

**Important:** `VITE_API_BASE_URL` must be unset or empty.

**Expected:** `frontend/dist/` directory with `index.html`.

---

## 14. Local → EC2 — rsync frontend

**Who:** Sangami (local machine)

```bash
rsync -avz --delete frontend/dist/ ubuntu@<ELASTIC_IP>:/var/www/repoinsight/
```

**Expected:** Files synced; `ls /var/www/repoinsight/index.html` on EC2 succeeds.

---

## 15. EC2 — Start the stack

**Who:** Sangami (SSH into EC2)

```bash
cd repoinsight-shared
bash deploy/start.sh
```

**Expected:** `docker ps` shows `repoinsight-backend` with status `Up`.

---

## 16. Smoke check — Health

**Who:** Sangami (SSH into EC2 or local)

```bash
curl -s -o /dev/null -w "%{http_code}" https://<ELASTIC_IP>.sslip.io/
```

**Expected:** `200`

---

## 17. Smoke check — Trigger analysis and onboarding

**Who:** Sangami

```bash
curl -s -X POST -H "Content-Type: application/json" \
  -d '{"repoUrl":"https://github.com/pallets/click"}' \
  https://<ELASTIC_IP>.sslip.io/api/analyze
```

**Expected:** JSON with a `jobId`. Poll until `status` is `done`, then:

```bash
curl -s https://<ELASTIC_IP>.sslip.io/api/repos/pallets/click/onboarding | head -c 200
```

**Expected:** HTTP 200 with JSON containing `"indexStatus":{"state":"ready",...}`.

---

## 18. Smoke check — OAuth callback

**Who:** Sangami (browser)

Navigate to `https://<YOUR_DOMAIN>/auth/github/login` in a browser.

**Expected:** Redirects to GitHub for authorization, then back to `<YOUR_DOMAIN>` with a valid session. If the GitHub App's callback URL does not match `GITHUB_OAUTH_CALLBACK_URL`, the callback will fail.

**Could not verify:** OAuth flow requires a live GitHub App with correct callback URL configured.

---

## 19. Smoke check — Webhook delivery

**Who:** Sangami (GitHub App settings)

Go to the GitHub App settings → Advanced → Recent Deliveries.

**Expected:** After installing the app on a repo, webhook deliveries show HTTP 200 responses to `https://<YOUR_DOMAIN>/api/github/webhook`.

**Could not verify:** Requires a live GitHub App with the webhook URL set to `https://<YOUR_DOMAIN>/api/github/webhook` and `GITHUB_WEBHOOK_SECRET` matching.

---

## 20. Reboot test

**Who:** Sangami (SSH into EC2)

```bash
sudo reboot
```

After the instance comes back (~1–2 minutes):

```bash
docker ps                # repoinsight-backend should be Up
curl -s -o /dev/null -w "%{http_code}" https://<ELASTIC_IP>.sslip.io/   # should be 200
```

**Expected:** Backend container is `Up`; curl returns `200`. Docker and Caddy both start on boot automatically.
