#!/usr/bin/env bash
# Measures how long a payment stays in PENDING_VERIFICATION after account-service comes back.
#
# How the situation is produced on the Docker Compose stack:
#   "docker pause" freezes account-service. A payment sent at the right moment has already passed
#   the owner check, but its transfer call gets no answer -> read timeout -> payment-service does
#   not know whether the money moved -> PENDING_VERIFICATION.
#   The right moment is a window of a few milliseconds, so the script simply tries several times
#   with slightly different delays: too early gives 503 (nothing stored), too late gives COMPLETED.
# Then: "docker unpause", and poll the payment until it is COMPLETED or FAILED.
set -uo pipefail
GATEWAY="${1:-http://localhost:8080}"
ATTEMPTS="${2:-40}"

json_field() { echo "$1" | grep -oE "\"$2\":\"[^\"]*\"" | head -1 | cut -d'"' -f4; }
new_uuid() {
  printf '%04x%04x-%04x-4%03x-a%03x-%04x%04x%04x' $RANDOM $RANDOM $RANDOM $((RANDOM % 4096)) $((RANDOM % 4096)) $RANDOM $RANDOM $RANDOM
}
now_ms() { date +%s%3N; }
trap 'docker unpause ledgerpay-account-service >/dev/null 2>&1' EXIT   # never leave the service frozen

email="recovery-$(date +%s)-$RANDOM@example.com"
password="Recovery-$(new_uuid)-Aa1!"   # generated, used for this run only
curl -s -o /dev/null -X POST "$GATEWAY/api/v1/auth/register" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$email\",\"password\":\"$password\",\"fullName\":\"Recovery Test\"}"
token=$(json_field "$(curl -s -X POST "$GATEWAY/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$email\",\"password\":\"$password\"}")" accessToken)
open_account() {
  curl -s -X POST "$GATEWAY/api/v1/accounts" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
    -d "{\"type\":\"CHECKING\",\"currency\":\"USD\",\"nickname\":\"$1\"}"
}
source_id=$(json_field "$(open_account recovery-1)" id)
destination_number=$(json_field "$(open_account recovery-2)" accountNumber)
curl -s -o /dev/null -X POST "$GATEWAY/api/v1/accounts/$source_id/deposits" -H "Authorization: Bearer $token" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $(new_uuid)" -d '{"amount":"500.00","currency":"USD"}'
[[ -n "$source_id" && -n "$destination_number" ]] || { echo "set-up failed"; exit 1; }

pay() {
  curl -s -m 30 -X POST "$GATEWAY/api/v1/payments" -H "Authorization: Bearer $token" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: $(new_uuid)" \
    -d "{\"sourceAccountId\":\"$source_id\",\"destinationAccountNumber\":\"$destination_number\",\"amount\":\"1.00\",\"currency\":\"USD\",\"description\":\"recovery\"}"
}

payment_id=""
for attempt in $(seq 1 "$ATTEMPTS"); do
  # start the freeze in the background, wait a little (0-180 ms, a different delay each attempt), then pay
  docker pause ledgerpay-account-service >/dev/null 2>&1 &
  sleep "0.$(printf '%03d' $(( (attempt * 37) % 180 )))"
  response=$(pay)
  wait
  status=$(json_field "$response" status)
  if [[ "$status" == "PENDING_VERIFICATION" ]]; then
    payment_id=$(json_field "$response" id)
    echo "attempt $attempt: payment $payment_id is PENDING_VERIFICATION (account-service is frozen)"
    break
  fi
  echo "attempt $attempt: ${status:-no payment (HTTP error)} - missed the window, trying again"
  docker unpause ledgerpay-account-service >/dev/null 2>&1
  sleep 12   # let the circuit breaker close again before the next attempt
done
[[ -n "$payment_id" ]] || { echo "Did not hit the window in $ATTEMPTS attempts."; exit 1; }

sleep 5   # the outage lasts a little
docker unpause ledgerpay-account-service >/dev/null
back=$(now_ms)
echo "account-service is back; waiting for the verification job"

for _ in $(seq 1 240); do
  status=$(json_field "$(curl -s "$GATEWAY/api/v1/payments/$payment_id" -H "Authorization: Bearer $token")" status)
  if [[ "$status" == "COMPLETED" || "$status" == "FAILED" ]]; then
    echo "Payment is $status $(( ($(now_ms) - back) / 1000 )).$(( ($(now_ms) - back) % 1000 / 100 )) s after account-service came back"
    account=$(curl -s "$GATEWAY/api/v1/accounts/$source_id" -H "Authorization: Bearer $token")
    echo "Source balance: $(echo "$account" | grep -oE '"amount":"[^"]*"' | head -1)"
    exit 0
  fi
  sleep 0.5
done
echo "Payment still $status after 120 s"
exit 1
