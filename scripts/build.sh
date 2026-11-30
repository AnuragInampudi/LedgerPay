#!/usr/bin/env bash
# Full build: compile, unit tests, coverage gate. Add -Pit to also run integration tests.
set -euo pipefail
cd "$(dirname "$0")/.."
./mvnw -B -ntp verify "$@"
