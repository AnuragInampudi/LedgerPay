#!/usr/bin/env bash
# Follows container logs. No argument = everything.   Example: ./scripts/logs.sh oracle
set -euo pipefail
cd "$(dirname "$0")/../infra"
docker compose --profile infra --profile platform --profile apps logs -f --tail 200 "$@"
