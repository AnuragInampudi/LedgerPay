#!/usr/bin/env bash
# Phase 2 Definition of Done check for the "platform" profile:
#   1. config-server is healthy and refuses anonymous requests
#   2. config-server serves payment-service configuration to an authenticated client
#   3. discovery-server (Eureka) is healthy
#   4. discovery-server fetched its own configuration from config-server (the "sample client")
set -uo pipefail
cd "$(dirname "$0")/../infra"

failures=0
pass() { echo "  OK    $1"; }
fail() { echo "  FAIL  $1"; failures=$((failures + 1)); }

# Read the Config Server login from infra/.env without printing it.
user=$(grep -E '^CONFIG_SERVER_USER=' .env | cut -d= -f2-)
password=$(grep -E '^CONFIG_SERVER_PASSWORD=' .env | cut -d= -f2-)

wait_healthy() { # container name
  local status=unknown
  for _ in $(seq 1 36); do
    status=$(docker inspect -f '{{.State.Health.Status}}' "$1" 2>/dev/null || echo missing)
    if [[ "$status" == "healthy" ]]; then break; fi
    sleep 5
  done
  if [[ "$status" == "healthy" ]]; then pass "$1 is healthy"; else fail "$1 status: $status"; fi
}

echo "Waiting for the platform containers..."
wait_healthy ledgerpay-config-server
wait_healthy ledgerpay-discovery-server

code=$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8888/payment-service/default || true)
if [[ "$code" == "401" ]]; then pass "config-server rejects a request without login (HTTP 401)"; else fail "anonymous config request -> HTTP $code (expected 401)"; fi

body=$(curl -s -u "$user:$password" http://localhost:8888/payment-service/docker || true)
if [[ "$body" == *"ledgerpay.limits.daily-amount"* && "$body" == *"application-docker.yml"* ]]; then
  pass "config-server serves payment-service.yml and application-docker.yml"
else
  fail "payment-service configuration is missing expected content"
fi

info=$(curl -s http://localhost:8761/actuator/info || true)
if [[ "$info" == *"config-server"* && "$info" == *"discovery-server.yml"* ]]; then
  pass "discovery-server received its configuration from config-server"
else
  fail "discovery-server /actuator/info does not show config-server values: $info"
fi

code=$(curl -s -o /dev/null -w '%{http_code}' -H 'Accept: application/json' http://localhost:8761/eureka/apps || true)
if [[ "$code" == "200" ]]; then pass "Eureka registry API answers (HTTP 200)"; else fail "Eureka registry API -> HTTP $code"; fi

echo
if [[ $failures -eq 0 ]]; then
  echo "Platform verified."
else
  echo "$failures check(s) failed."
  exit 1
fi
