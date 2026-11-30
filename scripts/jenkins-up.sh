#!/usr/bin/env bash
# Builds and starts the local Jenkins and the image registry (ci/jenkins).
#   Jenkins:  http://localhost:8090   user "admin", password in ci/jenkins/.env
#   Registry: localhost:5001
# Optional argument: the branch the pipeline job builds (default: main).
set -euo pipefail
cd "$(dirname "$0")/../ci/jenkins"

if [[ ! -f .env ]]; then
  # A random password, generated here and stored only in the gitignored .env file.
  password=$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)
  {
    echo "JENKINS_ADMIN_PASSWORD=$password"
    echo "LEDGERPAY_REPO_URL=https://github.com/anurag-gr/ledgerpay.git"
    echo "LEDGERPAY_BRANCH=main"
  } > .env
  echo "Created ci/jenkins/.env with a generated admin password."
fi

if [[ $# -gt 0 ]]; then export LEDGERPAY_BRANCH="$1"; fi

docker compose -f docker-compose.jenkins.yml up -d --build

echo "Waiting for Jenkins"
for _ in $(seq 1 60); do
  code=$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8090/login || true)
  if [[ "$code" == "200" ]]; then
    echo "Jenkins is up: http://localhost:8090  (user admin, password: JENKINS_ADMIN_PASSWORD in ci/jenkins/.env)"
    exit 0
  fi
  sleep 5
done
echo "Jenkins did not answer in time. Look at: docker logs ledgerpay-jenkins" >&2
exit 1
