#!/usr/bin/env bash
# End-to-end test of the whole system:
#   1. starts every Compose profile (images must exist: scripts/build-images.sh)
#   2. waits until all eight services are healthy
#   3. runs the REST Assured scenario of the e2e-tests module through the API gateway
#   4. follows the correlation ID of the test's payment through the logs of the services
set -uo pipefail
cd "$(dirname "$0")/.."

failures=0
pass() { echo "  OK    $1"; }
fail() { echo "  FAIL  $1"; failures=$((failures + 1)); }

if [[ ! -f infra/.env ]]; then
  echo "infra/.env is missing. Copy infra/.env.example to infra/.env and set the passwords." >&2
  exit 1
fi

echo "Starting the stack"
docker compose -f infra/docker-compose.yml --profile infra --profile platform --profile apps up -d

echo
echo "Waiting for the services"
services="config-server discovery-server api-gateway auth-service account-service payment-service notification-service batch-service"
for service in $services; do
  status=unknown
  for _ in $(seq 1 60); do
    status=$(docker inspect -f '{{.State.Health.Status}}' "ledgerpay-$service" 2>/dev/null || true)
    if [[ "$status" == "healthy" ]]; then break; fi
    sleep 5
  done
  if [[ "$status" == "healthy" ]]; then pass "$service is healthy"; else fail "$service status: $status"; fi
done
if [[ $failures -gt 0 ]]; then echo "The stack is not healthy; not running the tests."; exit 1; fi

# A service is healthy a little before the gateway has it in its copy of the Eureka registry.
# Until then the gateway answers 503. So ask the gateway for something that it must fetch FROM each
# service and that needs no login: the service's OpenAPI document. (A protected path would not do:
# without a token the gateway itself answers 401 and never contacts the service.)
echo
echo "Waiting for the gateway routes"
for service in auth-service account-service payment-service notification-service batch-service; do
  code=000
  for _ in $(seq 1 36); do
    code=$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:8080/docs/$service/v3/api-docs" || true)
    if [[ "$code" == "200" ]]; then break; fi
    sleep 5
  done
  if [[ "$code" == "200" ]]; then pass "gateway reaches $service"; else fail "gateway -> $service: HTTP $code"; fi
done
if [[ $failures -gt 0 ]]; then echo "The gateway cannot reach every service; not running the tests."; exit 1; fi

echo
echo "Running the end-to-end scenario"
# The administrator password goes to the test as an environment variable; it is never printed.
E2E_ADMIN_PASSWORD="$(grep -E '^AUTH_ADMIN_PASSWORD=' infra/.env | cut -d= -f2-)"
export E2E_ADMIN_PASSWORD
if ./mvnw -B -ntp -Pe2e -pl e2e-tests verify; then
  pass "end-to-end scenario (9 steps)"
else
  fail "end-to-end scenario - see e2e-tests/target/failsafe-reports"
fi

echo
echo "Following the correlation ID through the logs"
correlation_id=$(cat e2e-tests/target/e2e-correlation-id.txt 2>/dev/null || true)
if [[ -z "$correlation_id" ]]; then
  fail "the test did not write its correlation ID"
else
  echo "  correlation ID: $correlation_id"
  # gateway -> payment-service -> account-service (HTTP), then -> notification-service (JMS)
  for service in api-gateway payment-service account-service notification-service; do
    lines=$(docker logs "ledgerpay-$service" 2>&1 | grep -c -F "$correlation_id" || true)
    if [[ "$lines" -gt 0 ]]; then pass "$service logged it ($lines lines)"; else fail "$service has no log line with the correlation ID"; fi
  done
fi

echo
if [[ $failures -eq 0 ]]; then
  echo "End-to-end test passed."
else
  echo "$failures check(s) failed."
  exit 1
fi
