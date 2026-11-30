#!/usr/bin/env bash
# Phase 0 Definition of Done check for the "infra" profile:
#   1. Oracle container is healthy          2. the 5 service schemas exist in FREEPDB1
#   3. ActiveMQ web console answers         4. Mailpit web UI answers
set -uo pipefail
cd "$(dirname "$0")"

# Git Bash on Windows rewrites arguments that look like Unix paths ("/" becomes "C:/Program Files/Git/").
# That breaks "sqlplus / as sysdba" and "container:/tmp/file". This switches the rewriting off;
# on Linux and macOS the variable is simply ignored.
export MSYS_NO_PATHCONV=1

failures=0
pass() { echo "  OK    $1"; }
fail() { echo "  FAIL  $1"; failures=$((failures + 1)); }

echo "Waiting for Oracle to become healthy (first start can take 2 minutes)..."
status=unknown
for _ in $(seq 1 60); do
  status=$(docker inspect -f '{{.State.Health.Status}}' ledgerpay-oracle 2>/dev/null || echo missing)
  if [[ "$status" == "healthy" ]]; then break; fi
  sleep 5
done
if [[ "$status" == "healthy" ]]; then pass "Oracle container is healthy"; else fail "Oracle container status: $status"; fi

# The init script may still be running just after "healthy", so retry the schema check.
expected="ACCOUNT AUTH BATCH NOTIFY PAYMENT"
found=""
for _ in $(seq 1 12); do
  # copy the query into the container, run it there; xargs collapses the output onto one line
  docker cp verify-infra.sql ledgerpay-oracle:/tmp/verify-infra.sql >/dev/null 2>&1
  found=$(docker exec ledgerpay-oracle sqlplus -s / as sysdba @/tmp/verify-infra.sql 2>/dev/null | xargs)
  if [[ "$found" == "$expected" ]]; then break; fi
  sleep 5
done
if [[ "$found" == "$expected" ]]; then pass "5 schemas exist: $found"; else fail "schemas found: '${found}' (expected: $expected)"; fi

# The console asks for a login, so 401 also proves it is reachable.
code=$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8161/ || true)
if [[ "$code" =~ ^(200|302|401)$ ]]; then pass "ActiveMQ console reachable (HTTP $code)"; else fail "ActiveMQ console http://localhost:8161 -> HTTP $code"; fi

code=$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8025/ || true)
if [[ "$code" == "200" ]]; then pass "Mailpit UI reachable (HTTP $code)"; else fail "Mailpit UI http://localhost:8025 -> HTTP $code"; fi

echo
if [[ $failures -eq 0 ]]; then
  echo "Infra verified."
else
  echo "$failures check(s) failed."
  exit 1
fi
