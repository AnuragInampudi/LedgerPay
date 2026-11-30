#!/usr/bin/env bash
# Checks the business services running in Docker (Compose profile "apps").
# It grows with each phase; today it covers auth-service (Phase 3):
#   healthy, registered in Eureka, configured by the Config Server,
#   register -> login -> /me, JWKS, and a service token for payment-service.
set -uo pipefail
cd "$(dirname "$0")/../infra"

failures=0
pass() { echo "  OK    $1"; }
fail() { echo "  FAIL  $1"; failures=$((failures + 1)); }

# Reads one value from infra/.env without printing it.
env_value() { grep -E "^$1=" .env | cut -d= -f2-; }
# Pulls a string field out of a small JSON document: json_field '{"a":"b"}' a  ->  b
json_field() { echo "$1" | grep -oE "\"$2\":\"[^\"]*\"" | head -1 | cut -d'"' -f4; }

AUTH=http://localhost:8081

status=unknown
for _ in $(seq 1 36); do
  status=$(docker inspect -f '{{.State.Health.Status}}' ledgerpay-auth-service 2>/dev/null || echo missing)
  if [[ "$status" == "healthy" ]]; then break; fi
  sleep 5
done
if [[ "$status" == "healthy" ]]; then pass "auth-service is healthy"; else fail "auth-service status: $status"; fi

# Registration with Eureka happens up to 30 s after start, so retry.
registered=""
for _ in $(seq 1 12); do
  registered=$(curl -s -H 'Accept: application/json' http://localhost:8761/eureka/apps/AUTH-SERVICE || true)
  if [[ "$registered" == *'"status":"UP"'* ]]; then break; fi
  sleep 5
done
if [[ "$registered" == *'"status":"UP"'* ]]; then pass "auth-service is registered in Eureka as UP"; else fail "auth-service is not registered in Eureka"; fi

info=$(curl -s "$AUTH/actuator/info" || true)
if [[ "$info" == *"config-server"* ]]; then pass "auth-service got its configuration from config-server"; else fail "/actuator/info: $info"; fi

# A fresh e-mail each run, and a throw-away password for this throw-away user.
email="verify-$(date +%s)-$RANDOM@example.com"
password="Verify-$(date +%s)-Pw9"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$AUTH/api/v1/auth/register" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$email\",\"password\":\"$password\",\"fullName\":\"Verify Script\"}")
if [[ "$code" == "201" ]]; then pass "register -> HTTP 201"; else fail "register -> HTTP $code"; fi

login=$(curl -s -X POST "$AUTH/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$email\",\"password\":\"$password\"}")
token=$(json_field "$login" accessToken)
if [[ -n "$token" ]]; then pass "login returns an access token"; else fail "login returned no token: $login"; fi

me=$(curl -s "$AUTH/api/v1/auth/me" -H "Authorization: Bearer $token")
if [[ "$me" == *"$email"* && "$me" == *'CUSTOMER'* ]]; then pass "/me returns the profile of the token's user"; else fail "/me: $me"; fi

code=$(curl -s -o /dev/null -w '%{http_code}' "$AUTH/api/v1/auth/me")
if [[ "$code" == "401" ]]; then pass "/me without a token -> HTTP 401"; else fail "/me without a token -> HTTP $code"; fi

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$AUTH/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$email\",\"password\":\"Wrong-Password-123\"}")
if [[ "$code" == "401" ]]; then pass "login with a wrong password -> HTTP 401"; else fail "wrong password -> HTTP $code"; fi

jwks=$(curl -s "$AUTH/.well-known/jwks.json")
if [[ "$jwks" == *'"kty":"RSA"'* && "$jwks" != *'"d":'* ]]; then pass "JWKS publishes the RSA public key only"; else fail "JWKS looks wrong"; fi

admin=$(curl -s -X POST "$AUTH/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"admin@ledgerpay.dev\",\"password\":\"$(env_value AUTH_ADMIN_PASSWORD)\"}")
if [[ -n "$(json_field "$admin" accessToken)" ]]; then pass "the seeded administrator can log in"; else fail "admin login failed"; fi

service=$(curl -s -X POST "$AUTH/api/v1/auth/service-token" -u "payment-service:$(env_value PAYMENT_SERVICE_CLIENT_SECRET)")
if [[ -n "$(json_field "$service" accessToken)" && "$service" == *'"expiresIn":300'* ]]; then
  pass "payment-service gets a 5-minute service token"
else
  fail "service token request failed"
fi

# ---- through the gateway (Phase 4) -------------------------------------------------------
GATEWAY=http://localhost:8080

# The gateway needs a moment to download the registry from Eureka before lb:// routes work.
gw_login=""
for _ in $(seq 1 18); do
  gw_login=$(curl -s -X POST "$GATEWAY/api/v1/auth/login" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$email\",\"password\":\"$password\"}" || true)
  if [[ -n "$(json_field "$gw_login" accessToken)" ]]; then break; fi
  sleep 5
done
gw_token=$(json_field "$gw_login" accessToken)
if [[ -n "$gw_token" ]]; then pass "login THROUGH THE GATEWAY returns an access token"; else fail "gateway login failed: $gw_login"; fi

me=$(curl -s -D - "$GATEWAY/api/v1/auth/me" -H "Authorization: Bearer $gw_token" -H 'X-Correlation-Id: verify-apps-1')
if [[ "$me" == *"$email"* && "$me" == *"verify-apps-1"* ]]; then
  pass "gateway routes /me and echoes the correlation ID"
else
  fail "gateway /me: $me"
fi

code=$(curl -s -o /dev/null -w '%{http_code}' "$GATEWAY/api/v1/auth/me")
if [[ "$code" == "401" ]]; then pass "gateway rejects a request without a token (HTTP 401)"; else fail "gateway without token -> HTTP $code"; fi

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$GATEWAY/internal/v1/transfers" -H "Authorization: Bearer $gw_token")
if [[ "$code" == "404" ]]; then pass "gateway hides /internal/** (HTTP 404)"; else fail "/internal -> HTTP $code"; fi

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$GATEWAY/api/v1/auth/service-token" \
  -u "payment-service:$(env_value PAYMENT_SERVICE_CLIENT_SECRET)")
if [[ "$code" == "404" ]]; then pass "gateway hides the service-token endpoint (HTTP 404)"; else fail "service-token via gateway -> HTTP $code"; fi

code=$(curl -s -o /dev/null -w '%{http_code}' "$GATEWAY/docs/auth-service/v3/api-docs")
if [[ "$code" == "200" ]]; then pass "gateway serves the auth-service OpenAPI document"; else fail "docs via gateway -> HTTP $code"; fi

# ---- account-service, through the gateway (Phase 5) --------------------------------------
status=unknown
for _ in $(seq 1 36); do
  status=$(docker inspect -f '{{.State.Health.Status}}' ledgerpay-account-service 2>/dev/null || echo missing)
  if [[ "$status" == "healthy" ]]; then break; fi
  sleep 5
done
if [[ "$status" == "healthy" ]]; then pass "account-service is healthy"; else fail "account-service status: $status"; fi

open_account() { # nickname -> prints the JSON of the new account
  curl -s -X POST "$GATEWAY/api/v1/accounts" -H "Authorization: Bearer $gw_token" -H 'Content-Type: application/json' \
    -d "{\"type\":\"CHECKING\",\"currency\":\"USD\",\"nickname\":\"$1\"}"
}
# the gateway may not have account-service in its registry copy yet, so retry the first call
first=""
for _ in $(seq 1 18); do
  first=$(open_account "verify-1" || true)
  if [[ -n "$(json_field "$first" id)" ]]; then break; fi
  sleep 5
done
second=$(open_account "verify-2")
acc1=$(json_field "$first" id)
acc2_number=$(json_field "$second" accountNumber)
if [[ -n "$acc1" && -n "$acc2_number" ]]; then pass "two accounts opened through the gateway"; else fail "open account: $first"; fi

# A random UUID without external tools (Git Bash on Windows has neither uuidgen nor /proc).
new_uuid() {
  printf '%04x%04x-%04x-4%03x-a%03x-%04x%04x%04x' $RANDOM $RANDOM $RANDOM $((RANDOM % 4096)) $((RANDOM % 4096)) $RANDOM $RANDOM $RANDOM
}
key=$(new_uuid)
deposit() {
  curl -s -o /dev/null -D - -X POST "$GATEWAY/api/v1/accounts/$acc1/deposits" -H "Authorization: Bearer $gw_token" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: $key" -d '{"amount":"1000.00","currency":"USD"}'
}
d1=$(deposit); d2=$(deposit)
if [[ "$d1" == *" 201"* ]]; then pass "deposit 1000.00 -> HTTP 201"; else fail "deposit: $d1"; fi
if [[ "$d2" == *" 200"* && "${d2,,}" == *"idempotent-replayed: true"* ]]; then
  pass "same deposit again -> HTTP 200, Idempotent-Replayed: true"
else
  fail "deposit replay: $d2"
fi

account=$(curl -s "$GATEWAY/api/v1/accounts/$acc1" -H "Authorization: Bearer $gw_token")
if [[ "$account" == *'"amount":"1000.00"'* ]]; then pass "balance is 1000.00 (the money was added once)"; else fail "balance: $account"; fi

# A service token lets "payment-service" post a transfer directly at account-service.
service_token=$(json_field "$service" accessToken)
transfer=$(curl -s -o /dev/null -w '%{http_code}' -X POST http://localhost:8082/internal/v1/transfers \
  -H "Authorization: Bearer $service_token" -H 'Content-Type: application/json' \
  -d "{\"reference\":\"VERIFY-$key\",\"sourceAccountPublicId\":\"$acc1\",\"destinationAccountNumber\":\"$acc2_number\",\"amount\":\"250.00\",\"currency\":\"USD\",\"initiatedByUserId\":\"$(json_field "$me" userId)\",\"description\":\"verify\"}")
if [[ "$transfer" == "201" ]]; then pass "internal transfer of 250.00 with a service token -> HTTP 201"; else fail "internal transfer -> HTTP $transfer"; fi

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST http://localhost:8082/internal/v1/transfers \
  -H "Authorization: Bearer $gw_token" -H 'Content-Type: application/json' -d '{}')
if [[ "$code" == "403" ]]; then pass "a customer token is refused on /internal (HTTP 403)"; else fail "customer on /internal -> HTTP $code"; fi

lines=$(curl -s "$GATEWAY/api/v1/accounts/$acc1/transactions" -H "Authorization: Bearer $gw_token")
if [[ "$lines" == *'"totalElements":2'* && "$lines" == *'DEBIT'* && "$lines" == *'CREDIT'* ]]; then
  pass "transactions show the deposit (CREDIT) and the transfer (DEBIT)"
else
  fail "transactions: $lines"
fi

# ---- payment-service, through the gateway (Phase 6) --------------------------------------
status=unknown
for _ in $(seq 1 36); do
  status=$(docker inspect -f '{{.State.Health.Status}}' ledgerpay-payment-service 2>/dev/null || echo missing)
  if [[ "$status" == "healthy" ]]; then break; fi
  sleep 5
done
if [[ "$status" == "healthy" ]]; then pass "payment-service is healthy"; else fail "payment-service status: $status"; fi

pay_key=$(new_uuid)
pay() { # prints "<http status> <body>"
  curl -s -w '\n%{http_code}' -X POST "$GATEWAY/api/v1/payments" -H "Authorization: Bearer $gw_token" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: $pay_key" \
    -d "{\"sourceAccountId\":\"$acc1\",\"destinationAccountNumber\":\"$acc2_number\",\"amount\":\"100.00\",\"currency\":\"USD\",\"description\":\"verify\"}"
}
# payment-service finds account-service and auth-service through Eureka; give the registry copies time
p1=""
for _ in $(seq 1 18); do
  p1=$(pay || true)
  if [[ "$p1" == *'"status":"COMPLETED"'* ]]; then break; fi
  pay_key=$(new_uuid)   # a refused attempt may have burned nothing, but a fresh key keeps each try independent
  sleep 5
done
if [[ "$p1" == *'"status":"COMPLETED"'* && "$p1" == *$'\n201' ]]; then
  pass "payment of 100.00 through the gateway -> HTTP 201, COMPLETED"
else
  fail "payment: $p1"
fi

p2=$(pay)
if [[ "$p2" == *$'\n200' && "$(json_field "$p2" id)" == "$(json_field "$p1" id)" ]]; then
  pass "same payment again -> HTTP 200 with the same payment (replayed)"
else
  fail "payment replay: $p2"
fi

account=$(curl -s "$GATEWAY/api/v1/accounts/$acc1" -H "Authorization: Bearer $gw_token")
if [[ "$account" == *'"amount":"650.00"'* ]]; then
  pass "source balance is 650.00 (1000 - 250 - 100: the payment moved money once)"
else
  fail "balance after payment: $account"
fi

limits=$(curl -s "$GATEWAY/api/v1/payments/limits" -H "Authorization: Bearer $gw_token")
if [[ "$limits" == *'"dailyLimit"'* && "$limits" == *'"amount":"100.00"'* ]]; then
  pass "limits show 100.00 used today"
else
  fail "limits: $limits"
fi

admin_token=$(json_field "$admin" accessToken)
breakers=$(curl -s http://localhost:8083/actuator/circuitbreakers -H "Authorization: Bearer $admin_token")
if [[ "$breakers" == *'"account-service"'* && "$breakers" == *'"state":"CLOSED"'* ]]; then
  pass "circuit breaker for account-service is CLOSED"
else
  fail "circuit breakers: $breakers"
fi

echo
echo "notification-service"
status="unknown"
for _ in $(seq 1 36); do
  status=$(docker inspect -f '{{.State.Health.Status}}' ledgerpay-notification-service 2>/dev/null || true)
  if [[ "$status" == "healthy" ]]; then break; fi
  sleep 5
done
if [[ "$status" == "healthy" ]]; then pass "notification-service is healthy"; else fail "notification-service status: $status"; fi

# E-mails are sent asynchronously (outbox -> queue -> listener -> Mailpit), so poll Mailpit's API.
# -G with --data-urlencode puts the query in the URL, safely encoded.
inbox=""
for _ in $(seq 1 24); do
  inbox=$(curl -s -G http://localhost:8025/api/v1/search --data-urlencode "query=to:$email" || true)
  if [[ "$inbox" == *'Welcome to LedgerPay'* && "$inbox" == *'Payment of 100.00 USD completed'* ]]; then break; fi
  sleep 5
done
if [[ "$inbox" == *'Welcome to LedgerPay'* ]]; then
  pass "Mailpit holds the welcome mail for the registered user"
else
  fail "no welcome mail in Mailpit"
fi
if [[ "$inbox" == *'Payment of 100.00 USD completed'* ]]; then
  pass "Mailpit holds the payment confirmation mail"
else
  fail "no payment confirmation mail in Mailpit"
fi

# A freshly started service is healthy before the gateway's copy of the Eureka registry knows it
# (the gateway answers 503 until then), so this call is retried for a while.
history=""
for _ in $(seq 1 18); do
  history=$(curl -s "$GATEWAY/api/v1/notifications" -H "Authorization: Bearer $gw_token" || true)
  if [[ "$history" == *'"content"'* ]]; then break; fi
  sleep 5
done
if [[ "$history" == *'"template":"PAYMENT_COMPLETED"'* && "$history" == *'"status":"SENT"'* && "$history" != *"$email"* ]]; then
  pass "notification history through the gateway shows the mail as SENT, recipient masked"
else
  fail "notification history: $history"
fi

code=$(curl -s -o /dev/null -w '%{http_code}' "$GATEWAY/api/v1/admin/notifications/failed" -H "Authorization: Bearer $gw_token")
if [[ "$code" == "403" ]]; then pass "failed-notifications list refuses a customer -> HTTP 403"; else fail "admin list as customer -> HTTP $code"; fi

# ---- batch-service, through the gateway (Phase 8) ------------------------------------------
echo
echo "batch-service"
status="unknown"
for _ in $(seq 1 36); do
  status=$(docker inspect -f '{{.State.Health.Status}}' ledgerpay-batch-service 2>/dev/null || true)
  if [[ "$status" == "healthy" ]]; then break; fi
  sleep 5
done
if [[ "$status" == "healthy" ]]; then pass "batch-service is healthy"; else fail "batch-service status: $status"; fi

today=$(date -u +%F)        # 2026-11-30
this_month=$(date -u +%Y-%m)

# Starts a job as administrator and prints its execution ID (empty if the start was refused).
# runTag makes every start a new job instance, so the script can be run again and again.
start_job() { # $1 = job name, $2 = parameter name, $3 = parameter value
  local response=""
  for _ in $(seq 1 18); do
    response=$(curl -s -X POST "$GATEWAY/api/v1/admin/jobs/$1/runs" -H "Authorization: Bearer $admin_token" \
      -H 'Content-Type: application/json' -d "{\"params\":{\"$2\":\"$3\",\"runTag\":\"$(new_uuid)\"}}" || true)
    if [[ "$response" == *'"executionId"'* ]]; then break; fi
    sleep 5   # the gateway may not know the new service yet (503)
  done
  echo "$response" | sed -n 's/.*"executionId":\([0-9]*\).*/\1/p'
}

# Polls the status of a run until it is no longer running; prints the last answer.
wait_for_job() { # $1 = job name, $2 = execution ID
  local run=""
  for _ in $(seq 1 30); do
    run=$(curl -s "$GATEWAY/api/v1/admin/jobs/$1/runs/$2" -H "Authorization: Bearer $admin_token" || true)
    # the status right after the job name is the status of the JOB (the steps have their own)
    if [[ "$run" == *"\"jobName\":\"$1\",\"status\":\"COMPLETED\""* || "$run" == *"\"jobName\":\"$1\",\"status\":\"FAILED\""* ]]; then break; fi
    sleep 2
  done
  echo "$run"
}

recon_id=$(start_job dailyReconciliationJob businessDate "$today")
if [[ -n "$recon_id" ]]; then pass "reconciliation job started through the gateway -> HTTP 202"; else fail "reconciliation job did not start"; fi
recon_run=$(wait_for_job dailyReconciliationJob "$recon_id")
if [[ "$recon_run" == *'"jobName":"dailyReconciliationJob","status":"COMPLETED"'* ]]; then pass "reconciliation job COMPLETED"; else fail "reconciliation run: $recon_run"; fi

recon=$(curl -s "$GATEWAY/api/v1/admin/recon/runs?date=$today" -H "Authorization: Bearer $admin_token")
newest=${recon%%\"discrepancies\"*}   # the newest run is first; cut before its discrepancy list
if [[ "$newest" == *'"mismatches":0'* && "$newest" == *'"unbalancedJournals":0'* && "$newest" != *'"accountsChecked":0'* ]]; then
  pass "reconciliation of the real ledger: every balance matches, every journal is balanced"
else
  fail "reconciliation result: $recon"
fi

statement_id=$(start_job monthlyStatementJob period "$this_month")
statement_run=$(wait_for_job monthlyStatementJob "$statement_id")
if [[ "$statement_run" == *'"jobName":"monthlyStatementJob","status":"COMPLETED"'* && "$statement_run" == *'statementWorker:partition'* ]]; then
  pass "statement job COMPLETED in partitions"
else
  fail "statement run: $statement_run"
fi

inbox=""
for _ in $(seq 1 24); do
  inbox=$(curl -s -G http://localhost:8025/api/v1/search --data-urlencode "query=to:$email" || true)
  if [[ "$inbox" == *"Your LedgerPay statement for $this_month"* ]]; then break; fi
  sleep 5
done
if [[ "$inbox" == *"Your LedgerPay statement for $this_month"* ]]; then
  pass "Mailpit holds the statement mail (batch -> outbox -> queue -> notification-service)"
else
  fail "no statement mail in Mailpit"
fi

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$GATEWAY/api/v1/admin/jobs/dailyReconciliationJob/runs" \
  -H "Authorization: Bearer $gw_token" -H 'Content-Type: application/json' -d "{\"params\":{\"businessDate\":\"$today\"}}")
if [[ "$code" == "403" ]]; then pass "starting a job as a customer -> HTTP 403"; else fail "job start as customer -> HTTP $code"; fi

echo
if [[ $failures -eq 0 ]]; then
  echo "Apps verified."
else
  echo "$failures check(s) failed."
  exit 1
fi
