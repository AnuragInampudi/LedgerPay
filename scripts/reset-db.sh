#!/usr/bin/env bash
# DESTRUCTIVE: deletes the Oracle data volume, so the next start re-creates all five schemas
# empty. Use it when you want a clean database or changed a password in infra/.env.
set -euo pipefail
cd "$(dirname "$0")/../infra"

if [[ "${1:-}" != "--yes" ]]; then
  read -r -p "Delete ALL LedgerPay database data? Type 'yes' to continue: " answer
  if [[ "$answer" != "yes" ]]; then
    echo "Cancelled."
    exit 1
  fi
fi

docker compose --profile infra rm --stop --force oracle
docker volume rm ledgerpay_oracle-data
docker compose --profile infra up -d oracle
echo "Oracle is starting with an empty volume. Run scripts/verify-infra.sh to wait for it."
