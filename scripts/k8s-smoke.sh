#!/usr/bin/env bash
# Smoke test of the Kubernetes deployment, through the gateway's NodePort:
# health -> register -> login -> two accounts -> deposit -> payment -> mail.
# A smoke test answers one question after a deployment: "is the system alive?". It is not a full test.
#
# From the host the gateway is http://localhost:8080. Jenkins sets K8S_GATEWAY_URL and
# K8S_MAILPIT_URL to the address of a cluster node, because it runs inside the Docker network.
set -uo pipefail

GATEWAY="${K8S_GATEWAY_URL:-http://localhost:8080}"
MAILPIT="${K8S_MAILPIT_URL:-http://localhost:8025}"

failures=0
pass() { echo "  OK    $1"; }
fail() { echo "  FAIL  $1"; failures=$((failures + 1)); }
json_field() { echo "$1" | grep -oE "\"$2\":\"[^\"]*\"" | head -1 | cut -d'"' -f4; }
new_uuid() {
  printf '%04x%04x-%04x-4%03x-a%03x-%04x%04x%04x' $RANDOM $RANDOM $RANDOM $((RANDOM % 4096)) $((RANDOM % 4096)) $RANDOM $RANDOM $RANDOM
}

echo "Smoke test against $GATEWAY"

health=""
for _ in $(seq 1 30); do
  health=$(curl -s "$GATEWAY/actuator/health" || true)
  if [[ "$health" == *'"status":"UP"'* ]]; then break; fi
  sleep 5
done
if [[ "$health" == *'"status":"UP"'* ]]; then pass "gateway /actuator/health is UP"; else fail "gateway health: $health"; fi

email="smoke-$(date +%s)-$RANDOM@example.com"
password="Smoke-$(new_uuid)-Aa1!"   # generated here, used once, never stored

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$GATEWAY/api/v1/auth/register" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$email\",\"password\":\"$password\",\"fullName\":\"Smoke Test\"}")
if [[ "$code" == "201" ]]; then pass "register -> HTTP 201"; else fail "register -> HTTP $code"; fi

login=$(curl -s -X POST "$GATEWAY/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$email\",\"password\":\"$password\"}")
token=$(json_field "$login" accessToken)
if [[ -n "$token" ]]; then pass "login returns a token"; else fail "login: $login"; fi

open_account() {
  curl -s -X POST "$GATEWAY/api/v1/accounts" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
    -d "{\"type\":\"CHECKING\",\"currency\":\"USD\",\"nickname\":\"$1\"}"
}
first=$(open_account smoke-1); second=$(open_account smoke-2)
source_id=$(json_field "$first" id)
destination_number=$(json_field "$second" accountNumber)
if [[ -n "$source_id" && -n "$destination_number" ]]; then pass "two accounts opened"; else fail "open account: $first"; fi

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$GATEWAY/api/v1/accounts/$source_id/deposits" \
  -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -H "Idempotency-Key: $(new_uuid)" \
  -d '{"amount":"100.00","currency":"USD"}')
if [[ "$code" == "201" ]]; then pass "deposit 100.00 -> HTTP 201"; else fail "deposit -> HTTP $code"; fi

# payment-service calls account-service and auth-service by their Kubernetes Service names
payment=$(curl -s -X POST "$GATEWAY/api/v1/payments" -H "Authorization: Bearer $token" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(new_uuid)" \
  -d "{\"sourceAccountId\":\"$source_id\",\"destinationAccountNumber\":\"$destination_number\",\"amount\":\"25.00\",\"currency\":\"USD\",\"description\":\"smoke\"}")
if [[ "$payment" == *'"status":"COMPLETED"'* ]]; then pass "payment of 25.00 -> COMPLETED"; else fail "payment: $payment"; fi

account=$(curl -s "$GATEWAY/api/v1/accounts/$source_id" -H "Authorization: Bearer $token")
if [[ "$account" == *'"amount":"75.00"'* ]]; then pass "balance is 75.00"; else fail "balance: $account"; fi

inbox=""
for _ in $(seq 1 24); do
  inbox=$(curl -s -G "$MAILPIT/api/v1/search" --data-urlencode "query=to:$email" || true)
  if [[ "$inbox" == *'Payment of 25.00 USD completed'* ]]; then break; fi
  sleep 5
done
if [[ "$inbox" == *'Payment of 25.00 USD completed'* ]]; then
  pass "payment mail arrived in Mailpit (outbox -> ActiveMQ -> notification-service)"
else
  fail "no payment mail in Mailpit"
fi

echo
if [[ $failures -eq 0 ]]; then
  echo "Smoke test passed."
else
  echo "$failures check(s) failed."
  exit 1
fi
