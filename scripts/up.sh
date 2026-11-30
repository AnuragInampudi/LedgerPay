#!/usr/bin/env bash
# Starts Compose profiles. Default: infra.   Example: ./scripts/up.sh infra platform apps
set -euo pipefail
cd "$(dirname "$0")/../infra"

if [[ ! -f .env ]]; then
  echo "infra/.env is missing. Copy infra/.env.example to infra/.env and set the passwords." >&2
  exit 1
fi

if [[ $# -eq 0 ]]; then set -- infra; fi

profiles=()
for p in "$@"; do profiles+=(--profile "$p"); done
docker compose "${profiles[@]}" up -d
