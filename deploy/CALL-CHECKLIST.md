# Thursday Call — Deployment Checklist

Every command below comes from `deploy/README.md` or the repo files.
Placeholders: `<rds-endpoint>`, `<DB_USERNAME>`.

**People:**

- **Vasuki** — AdministratorAccess. Does EC2, networking, and IAM role steps.
- **Sangami** — Limited IAM (Secrets Manager on `repoinsight/*`, temporary AmazonRDSFullAccess removed after the call). Does RDS, secrets, server setup, and deploy.

---

## 1. SSH key pair

**Who:** Sangami (her Windows laptop), then Vasuki (AWS Console)

Sangami generates the key pair on her own laptop (PowerShell):

```powershell
ssh-keygen -t ed25519 -f $env:USERPROFILE\.ssh\repoinsight-ec2
```

No passphrase is required but recommended. She shares **only** `repoinsight-ec2.pub` with Vasuki in chat. The private key never leaves her laptop and is never put in chat or files.

Vasuki imports it in the AWS Console: **EC2 → Key pairs → Import key pair**, name `repoinsight-sangami`, paste the `.pub` contents.

**Expected:** Key pair `repoinsight-sangami` appears in the EC2 console.

---

## 2. AWS — Security groups

**Who:** Vasuki (AWS Console)

### EC2 security group (`repoinsight-sg`)

| Type | Port | Source |
|---|---|---|
| SSH | 22 | Admin IP only (e.g. `203.0.113.1/32`) |
| HTTP | 80 | `0.0.0.0/0` |
| HTTPS | 443 | `0.0.0.0/0` |

### RDS security group (`repoinsight-rds-sg`)

| Type | Port | Source |
|---|---|---|
| PostgreSQL | 5432 | `repoinsight-sg` |

**Expected:** Both security groups created in ap-south-1.

---

## 3. AWS — IAM instance role

**Who:** Vasuki (AWS Console)

Create a role `repoinsight-ec2-role` with this policy (replace `<region>` and `<account-id>`):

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

Trusted entity: EC2 (`ec2.amazonaws.com`).

**Expected:** Role `repoinsight-ec2-role` appears in IAM.

---

## 4. AWS — EC2 instance

**Who:** Vasuki (AWS Console)

- Region: ap-south-1
- AMI: Ubuntu 24.04 LTS
- Instance type: t3.medium
- Storage: 30 GB gp3
- Key pair: `repoinsight-sangami` (imported in step 1)
- Security group: `repoinsight-sg`
- IAM role: `repoinsight-ec2-role`

After launch, attach Elastic IP `15.206.51.10` to the instance.

**Expected:** Instance running. `ssh -i $env:USERPROFILE\.ssh\repoinsight-ec2 ubuntu@15.206.51.10` works from Sangami's laptop.

---

## 5. AWS — RDS PostgreSQL 16

**Who:** Sangami (AWS Console — temporary AmazonRDSFullAccess)

Create the RDS instance in ap-south-1:

- Engine: PostgreSQL 16
- Instance class: db.t3.micro
- Storage: 20 GB gp3, encryption on
- Database name: `repoinsight`
- Publicly accessible: **No**
- Security group: `repoinsight-rds-sg` (created by Vasuki in step 2)
- Sangami sets the master password herself

**Expected:** Instance status "Available" in the RDS console. Note the endpoint.

---

## 6. AWS — Secrets Manager

**Who:** Sangami (AWS Console — she types every secret)

Create each secret individually under the `repoinsight/` prefix. Choose "Other type of secret", "Plaintext" tab.

| Secret name | Variable |
|---|---|
| `repoinsight/db-password` | `DB_PASSWORD` |
| `repoinsight/github-app-private-key` | `GITHUB_APP_PRIVATE_KEY` |
| `repoinsight/github-client-secret` | `GITHUB_CLIENT_SECRET` |
| `repoinsight/github-webhook-secret` | `GITHUB_WEBHOOK_SECRET` |
| `repoinsight/gemini-api-key` | `GEMINI_API_KEY` |

For the private key, paste the entire PEM text as plaintext (including `-----BEGIN` and `-----END` lines).

**Verify on EC2 (Sangami, after SSH in step 8):**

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

**Verify the instance role:**

```bash
aws sts get-caller-identity          # must show the role ARN, not a user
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

Save as `/etc/caddy/Caddyfile`:

```
https://15.206.51.10.sslip.io {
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

## 11. EC2 — Deploy key and clone the repo

**Who:** Sangami (SSH into EC2)

The repo is private, so a read-only deploy key is needed.

**Generate the deploy key on the server:**

```bash
ssh-keygen -t ed25519 -f ~/.ssh/repoinsight-deploy -N ""
cat ~/.ssh/repoinsight-deploy.pub
```

**Add github.com to known_hosts:**

```bash
ssh-keyscan -t ed25519 github.com >> ~/.ssh/known_hosts
```

Compare the fingerprint against GitHub's published SSH key fingerprints at
https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/githubs-ssh-key-fingerprints
before proceeding.

**Add the deploy key to the repo:** Copy the public key, go to the repo's **Settings → Deploy keys → Add deploy key**, paste it, and **do NOT tick "Allow write access"**.

**Clone over SSH:**

```bash
GIT_SSH_COMMAND="ssh -i ~/.ssh/repoinsight-deploy -o IdentitiesOnly=yes" \
  git clone git@github.com:s-sangami/repoinsight.git repoinsight-shared
cd repoinsight-shared
```

To make future git operations use the same key, add to `~/.ssh/config`:

```
Host github.com-repoinsight
    HostName github.com
    IdentityFile ~/.ssh/repoinsight-deploy
    IdentitiesOnly yes
```

Then set the remote URL:

```bash
git remote set-url origin git@github.com-repoinsight:s-sangami/repoinsight.git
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
- `GITHUB_OAUTH_CALLBACK_URL=https://15.206.51.10.sslip.io/auth/github/callback`
- `APP_FRONTEND_URL=https://15.206.51.10.sslip.io`

**Sangami types the secret** — no secrets go in this file; they come from Secrets Manager via `start.sh`.

**Expected:** File saved with all required values filled.

---

## 13. GitHub App — Webhook

**Who:** Sangami (GitHub App settings in browser)

In the GitHub App settings page:

1. Set **Webhook URL** to `https://15.206.51.10.sslip.io/api/github/webhook`
2. Set **Webhook secret** to the same value stored in `repoinsight/github-webhook-secret` in Secrets Manager
3. Tick **Active**

**Expected:** Webhook shows as active in the GitHub App settings.

---

## 14. Local — Build the frontend

**Who:** Sangami (her Windows laptop)

```powershell
cd frontend
npm ci
npm run build          # output: frontend\dist\
```

**Important:** `VITE_API_BASE_URL` must be unset or empty.

**Expected:** `frontend\dist\` directory with `index.html`.

---

## 15. Local → EC2 — Copy the frontend

**Who:** Sangami (PowerShell on her Windows laptop)

Windows PowerShell does not expand wildcards for `scp`, so copy the whole folder:

```powershell
scp -i $env:USERPROFILE\.ssh\repoinsight-ec2 -r frontend\dist ubuntu@15.206.51.10:/tmp/
```

Then on the server (SSH):

```bash
sudo rm -rf /var/www/repoinsight/*
sudo cp -r /tmp/dist/. /var/www/repoinsight/
rm -rf /tmp/dist
```

**Expected:** `ls /var/www/repoinsight/index.html` on EC2 succeeds.

---

## 16. EC2 — Start the stack

**Who:** Sangami (SSH into EC2)

```bash
cd repoinsight-shared
bash deploy/start.sh
```

**Expected:** `docker ps` shows `repoinsight-backend` with status `Up`.

---

## 17. Smoke check — Health

**Who:** Sangami (SSH into EC2 or browser)

```bash
curl -s -o /dev/null -w "%{http_code}" https://15.206.51.10.sslip.io/
```

**Expected:** `200`

---

## 18. Smoke check — Trigger analysis and onboarding

**Who:** Sangami

```bash
curl -s -X POST -H "Content-Type: application/json" \
  -d '{"repoUrl":"https://github.com/pallets/click"}' \
  https://15.206.51.10.sslip.io/api/analyze
```

**Expected:** JSON with a `jobId`. Poll until `status` is `done`, then:

```bash
curl -s https://15.206.51.10.sslip.io/api/repos/pallets/click/onboarding | head -c 200
```

**Expected:** HTTP 200 with JSON containing `"indexStatus":{"state":"ready",...}`.

**Note:** Indexing continues in the background after the analysis job shows `"done"`. The chat banner may stay on "pending" for a while. If `indexStatus` still shows `"pending"`, check again after a few minutes.

---

## 19. Smoke check — OAuth callback

**Who:** Sangami (browser)

Navigate to `https://15.206.51.10.sslip.io/auth/github/login` in a browser.

**Expected:** Redirects to GitHub for authorization, then back to `https://15.206.51.10.sslip.io` with a valid session. If the GitHub App's callback URL does not match `GITHUB_OAUTH_CALLBACK_URL`, the callback will fail.

**Could not verify:** OAuth flow requires a live GitHub App with correct callback URL configured.

---

## 20. Smoke check — Webhook delivery

**Who:** Sangami (GitHub App settings)

Go to the GitHub App settings → Advanced → Recent Deliveries.

**Expected:** After installing the app on a repo, webhook deliveries show HTTP 200 responses to `https://15.206.51.10.sslip.io/api/github/webhook`.

**Could not verify:** Requires a live GitHub App with the webhook URL set and `GITHUB_WEBHOOK_SECRET` matching.

---

## 21. Reboot test

**Who:** Sangami (SSH into EC2)

```bash
sudo reboot
```

After the instance comes back (~1–2 minutes):

```bash
docker ps                # repoinsight-backend should be Up
curl -s -o /dev/null -w "%{http_code}" https://15.206.51.10.sslip.io/   # should be 200
```

**Expected:** Backend container is `Up`; curl returns `200`. Docker and Caddy both start on boot automatically.
