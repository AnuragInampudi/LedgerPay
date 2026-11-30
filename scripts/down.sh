#!/usr/bin/env bash
# Stops and removes all LedgerPay containers. Data volumes are kept (see reset-db.sh).
set -euo pipefail
cd "$(dirname "$0")/../infra"
docker compose --profile infra --profile platform --profile apps down
