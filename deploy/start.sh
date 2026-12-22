#!/usr/bin/env bash
set -euo pipefail

# Source non-secret settings (APP_FRONTEND_URL, DB_URL, etc.)
DEPLOY_ENV="${DEPLOY_ENV:-/home/ubuntu/deploy.env}"
if [[ ! -f "$DEPLOY_ENV" ]]; then
    echo "ERROR: non-secret config file not found: $DEPLOY_ENV" >&2
    echo "Copy deploy/deploy.env.example there and fill in the values." >&2
    exit 1
fi
# shellcheck source=/dev/null
set -a
source "$DEPLOY_ENV"
set +a

# Read secrets from AWS Secrets Manager via the EC2 instance role.
# Values are exported into the process environment only, never written to disk.
read_secret() {
    local name="$1" var="$2"
    local value
    if ! value=$(aws secretsmanager get-secret-value \
            --secret-id "$name" --query SecretString --output text 2>/dev/null); then
        echo "ERROR: could not read secret '$name' from Secrets Manager." >&2
        echo "Check that the EC2 instance role has secretsmanager:GetSecretValue" >&2
        echo "permission on arn:aws:secretsmanager:*:*:secret:repoinsight/*" >&2
        exit 1
    fi
    export "$var=$value"
}

read_secret repoinsight/db-password              DB_PASSWORD
read_secret repoinsight/github-app-private-key   GITHUB_APP_PRIVATE_KEY
read_secret repoinsight/github-client-secret      GITHUB_CLIENT_SECRET
read_secret repoinsight/github-webhook-secret     GITHUB_WEBHOOK_SECRET
read_secret repoinsight/gemini-api-key            GEMINI_API_KEY

# Run compose from the repo root (one directory up from deploy/).
# Default to "up -d" when no arguments are given.
cd "$(dirname "$0")/.."
if [[ $# -eq 0 ]]; then
    exec docker compose -f docker-compose.prod.yml up -d
else
    exec docker compose -f docker-compose.prod.yml "$@"
fi
