#!/usr/bin/env bash
# Runs one service from source with the "local" profile, with the variables of infra/.env in
# its environment (so the secrets never have to be typed or stored anywhere else).
#   ./scripts/run.sh config-server
set -euo pipefail
cd "$(dirname "$0")/.."

module="${1:?usage: scripts/run.sh <module>, e.g. config-server}"
if [[ ! -f infra/.env ]]; then
  echo "infra/.env is missing. Copy infra/.env.example to infra/.env and set the passwords." >&2
  exit 1
fi

set -a            # export every variable that gets defined from here on
source infra/.env
set +a

./mvnw -ntp -pl "$module" spring-boot:run -Dspring-boot.run.profiles=local
