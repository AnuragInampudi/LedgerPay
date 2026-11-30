#!/usr/bin/env bash
# Builds the jars, then the Docker image of every LedgerPay service.
set -euo pipefail
cd "$(dirname "$0")/.."

# Tests are skipped here on purpose: this script only packages. Run scripts/build.sh to verify.
./mvnw -B -ntp -DskipTests package


# All profiles are named so that Compose sees every service; only services with a "build:" section are built.
docker compose -f infra/docker-compose.yml --profile infra --profile platform --profile apps build
