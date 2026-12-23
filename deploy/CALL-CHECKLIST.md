# Thursday Call — Deployment Checklist

Every command below comes from `deploy/README.md` or the repo files.
Placeholders: `<rds-endpoint>`, `<DB_USERNAME>`, `<region>`, `<account-id>`.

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

**Who:** Vasuki (AWS Console, ap-south-1 — check the region selector top right)

### EC2 security group (`repoinsight-sg`) — already created

Verify inbound rules are exactly:

| Type | Port | Source |
|---|---|---|
| SSH | 22 | Sangami's public IP/32 (currently Vasuki's IP until Sangami sends hers; edit the rule when she does) |
| HTTP | 80 | `0.0.0.0/0` |
| HTTPS | 443 | `0.0.0.0/0` |

No other inbound rules should be present.

### RDS security group (`repoinsight-rds-sg`) — already created or create now

| Type | Port | Source |
|---|---|---|
| PostgreSQL | 5432 | `repoinsight-sg` |

**Expected:** Both security groups exist in ap-south-1 with only the rules above.

---

## 3. AWS — IAM instance role

**Who:** Vasuki (AWS Console)

Role `repoinsight-ec2-role` already exists with the read-only policy `repoinsight-read-secrets`.

Verify: **IAM → Roles → repoinsight-ec2-role → Permissions tab** shows only the policy `repoinsight-read-secrets` and no other policies are attached.

**Expected:** Permissions tab shows exactly one policy: `repoinsight-read-secrets`.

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

Elastic IP `15.206.51.10` is already allocated (not attached). After launch, attach it to the instance: **EC2 → Elastic IPs → select 15.206.51.10 → Actions → Associate Elastic IP address**.

**Expected:** Instance running. `ssh -i $env:USERPROFILE\.ssh\repoinsight-ec2 ubuntu@15.206.51.10` works from Sangami's laptop.

---

## 5. AWS — RDS PostgreSQL 16

**Who:** Sangami (AWS Console — temporary AmazonRDSFullAccess)

Create the RDS instance in ap-south-1:

- Engine: PostgreSQL 16
- Instance class: db.t3.micro
- Storage: 20 GB gp3, encryption on
- Initial database name: `repoinsight`
- Master username: Sangami chooses one value (e.g. `repoinsight_admin`) — this exact value becomes `<DB_USERNAME>` in the psql command (step 8) and in `deploy.env` (step 12); use the same value everywhere
- Credentials management: **Self managed** (not Secrets Manager managed)
- Sangami sets the master password herself
- Backup retention: **1 day**
- Multi-AZ: **Off**
- Publicly accessible: **No**
- Security group: `repoinsight-rds-sg` (from step 2)

**Expected:** Instance status "Available" in the RDS console. Note the endpoint.

---

## 6. AWS — Secrets Manager

**Who:** Sangami (AWS Console — she types every secret)

Region: ap-south-1 (check the top right).

Create each secret individually under the `repoinsight/` prefix. Choose "Other type of secret", "Plaintext" tab.

| Secret name | Variable |
|---|---|
| `repoinsight/db-password` | `DB_PASSWORD` |
| `repoinsight/github-app-private-key` | `GITHUB_APP_PRIVATE_KEY` |
| `repoinsight/github-client-secret` | `GITHUB_CLIENT_SECRET` |
| `repoinsight/github-webhook-secret` | `GITHUB_WEBHOOK_SECRET` |
| `repoinsight/gemini-api-key` | `GEMINI_API_KEY` |

For the private key, paste the entire PEM text as plaintext (including `-----BEGIN` and `-----END` lines).

**Verify on EC2 (Sangami, after step 7 — AWS CLI must be installed first):**

```bash
aws secretsmanager get-secret-value \
  --region ap-south-1 \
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
before proceeding. To view the fingerprint of the key you just added:

```bash
ssh-keygen -lf ~/.ssh/known_hosts
```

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

`AWS_DEFAULT_REGION=ap-south-1` is already set in `deploy.env.example` and does not need to be changed.

**Sangami types the secret** — no secrets go in this file; they come from Secrets Manager via `start.sh`.

**Expected:** File saved with all required values filled.

---

## 13. GitHub App — Webhook and OAuth URLs

**Who:** Sangami (GitHub App settings in browser)

In the GitHub App settings page:

1. Set **Webhook URL** to `https://15.206.51.10.sslip.io/api/github/webhook`
2. Set **Webhook secret** to the same value stored in `repoinsight/github-webhook-secret` in Secrets Manager
3. **Leave Active unticked for now** — it will be enabled in step 18 after the backend is verified
4. Set **Callback URL** (under "Identifying and authorizing users") to `https://15.206.51.10.sslip.io/auth/github/callback`
5. **Setup URL:** If the app has a "Post installation" section with a Setup URL field, set it to `https://15.206.51.10.sslip.io`. To tell whether the app uses one: check the GitHub App settings page — if the "Post installation" section exists and "Redirect on update" is shown, the app uses a Setup URL. If the section is absent, skip this.

**Could not verify:** Whether this GitHub App has a Setup URL configured; check the settings page during the call.

**Expected:** Webhook URL and secret set but inactive; Callback URL matches `GITHUB_OAUTH_CALLBACK_URL` in `deploy.env`.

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

**Note:** The first start may need to build the Docker image on the server, which can take several minutes. Watch the logs:

```bash
bash deploy/start.sh logs backend
```

**Expected:** `docker ps` shows `repoinsight-backend` with status `Up`. Logs show Spring Boot startup without errors.

---

## 17. Smoke check — Health and backend proxy

**Who:** Sangami (SSH into EC2 or browser)

**Frontend (Caddy serves the SPA):**

```bash
curl -s -o /dev/null -w "%{http_code}" https://15.206.51.10.sslip.io/
```

**Expected:** `200`

**Backend (Caddy proxies to Spring Boot):**

```bash
curl -s -w "\n%{http_code}" https://15.206.51.10.sslip.io/api/repos/test-owner/test-repo/onboarding
```

**Expected:** `404` with a JSON body containing `"code":"REPO_NOT_FOUND"` — this proves Caddy is proxying `/api/*` to the backend.

If you get `502`, the backend container is not running or not listening on port 8080 — check `docker ps` and `bash deploy/start.sh logs backend`. If you get an HTML page (the SPA's `index.html`), Caddy's `/api/*` handler is not matching — check the Caddyfile.

---

## 18. Tick Active on the GitHub App webhook

**Who:** Sangami (GitHub App settings in browser)

Now that the backend is running and Caddy is proxying (confirmed in step 17), go back to the GitHub App settings and tick **Active** on the webhook.

**Expected:** The webhook is now active. Check **Advanced → Recent Deliveries** — if the app is already installed on a repo, a `ping` delivery should appear with an HTTP 200 response.

---

## 19. Smoke check — Trigger analysis and onboarding

**Who:** Sangami

```bash
curl -s -X POST -H "Content-Type: application/json" \
  -d '{"repoUrl":"https://github.com/pallets/click"}' \
  https://15.206.51.10.sslip.io/api/analyze
```

**Expected:** `202` with JSON containing a `jobId`. Poll until `status` is `done`:

```bash
curl -s https://15.206.51.10.sslip.io/api/analyze/<jobId>
```

Then check onboarding:

```bash
curl -s https://15.206.51.10.sslip.io/api/repos/pallets/click/onboarding | head -c 200
```

**Expected:** HTTP 200 with JSON containing `"indexStatus":{"state":"ready",...}`.

**Note:** Indexing continues in the background after the analysis job shows `"done"`. The chat banner may stay on "pending" for a while. If `indexStatus` still shows `"pending"`, check again after a few minutes.

---

## 20. Smoke check — OAuth callback

**Who:** Sangami (browser)

Navigate to `https://15.206.51.10.sslip.io/auth/github/login` in a browser.

**Expected:** Redirects to GitHub for authorization, then back to `https://15.206.51.10.sslip.io` with a valid session. If the GitHub App's callback URL does not match `GITHUB_OAUTH_CALLBACK_URL`, the callback will fail.

**Could not verify:** OAuth flow requires a live GitHub App with correct callback URL configured.

---

## 21. Smoke check — Webhook delivery

**Who:** Sangami (GitHub App settings)

Go to the GitHub App settings → Advanced → Recent Deliveries.

**Expected:** After installing the app on a repo, webhook deliveries show HTTP 200 responses to `https://15.206.51.10.sslip.io/api/github/webhook`.

**Could not verify:** Requires a live GitHub App with the webhook URL set and `GITHUB_WEBHOOK_SECRET` matching.

---

## 22. Reboot test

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

---

## 23. Browser smoke test with Yuva

**Who:** Sangami and Yuva (browser)

Walk through the frontend together:

1. **Sign in with GitHub** — the OAuth flow from step 20 should land on the dashboard
2. **Analyse a repo** — trigger an analysis from the UI; confirm the job starts and completes
3. **Onboarding page** — open the analysed repo's onboarding; confirm risky files, ownership, and the guide render
4. **Chat** — ask a question in the chat panel; confirm an answer comes back (if Gemini quota blocks it, note that — do not wait)
5. **Settings** — open Settings for the analysed repo; confirm Muted Files and the threshold slider load (if an analysed repo with settings already exists, check that saved muted files appear)
6. **Failed-index page** — open a repo that has no `.py` files and no README (e.g. `yuvashri-p/repoinsight-ruby-failed-test`); confirm the page shows the index-failed message and does not crash
7. **Muted Files** — if an analysed repo exists, mute a file in Settings and confirm the onboarding page no longer lists it

**Expected:** All pages render without console errors. Any Gemini quota issue is noted, not a blocker.

---

## 24. After the demo

**Who:** Vasuki and Sangami (AWS Console and GitHub)

Clean up all AWS resources and credentials created for the demo:

1. **Vasuki:** Terminate the EC2 instance
2. **Vasuki:** Delete the RDS instance — select **"Skip creating a final snapshot"**, no final snapshot needed
3. **Vasuki:** Release the Elastic IP `15.206.51.10` (EC2 → Elastic IPs → select → Actions → Release)
4. **Vasuki:** Detach the `AmazonRDSFullAccess` policy from Sangami's IAM user
5. **Sangami:** Delete the five `repoinsight/*` secrets in Secrets Manager. The console only allows a minimum recovery window of 7 days. For immediate deletion, use the CLI from the EC2 instance (before it is terminated) or any machine with the AWS CLI and credentials:
   ```bash
   for s in db-password github-app-private-key github-client-secret github-webhook-secret gemini-api-key; do
     aws secretsmanager delete-secret --force-delete-without-recovery --region ap-south-1 --secret-id "repoinsight/$s"
   done
   ```
6. **Sangami:** Remove the deploy key from the repo: **Settings → Deploy keys → Delete**

**Expected:** No running instances, no attached Elastic IP charges, Sangami's IAM user no longer has RDS access, no lingering secrets or deploy keys.
