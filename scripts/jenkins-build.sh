#!/usr/bin/env bash
# Starts the "ledgerpay" pipeline in the local Jenkins, waits for it and prints the result of
# every stage.  Usage:  scripts/jenkins-build.sh [deploy]
#   deploy   also run the "Deploy to kind" and "Smoke Test" stages (needs scripts/k8s-up.sh first)
set -uo pipefail
cd "$(dirname "$0")/.."

JENKINS=http://localhost:8090
deploy=false
if [[ "${1:-}" == "deploy" ]]; then deploy=true; fi

# The admin password is read from the gitignored ci/jenkins/.env and never printed.
password=$(grep -E '^JENKINS_ADMIN_PASSWORD=' ci/jenkins/.env | cut -d= -f2-)
cookies=$(mktemp)
api() { curl -s -u "admin:$password" -b "$cookies" -c "$cookies" "$@"; }

# Jenkins protects POST requests with a one-time token (a "crumb") that belongs to the session.
crumb=$(api "$JENKINS/crumbIssuer/api/json" | sed -E 's/.*"crumb":"([^"]+)".*/\1/')
before=$(api "$JENKINS/job/ledgerpay/api/json?tree=nextBuildNumber" | sed -E 's/.*"nextBuildNumber":([0-9]+).*/\1/')

# A job that has never run does not know its parameters yet, so the first start has none.
code=$(api -o /dev/null -w '%{http_code}' -H "Jenkins-Crumb: $crumb" -X POST "$JENKINS/job/ledgerpay/buildWithParameters?DEPLOY=$deploy")
if [[ "$code" != "201" ]]; then
  code=$(api -o /dev/null -w '%{http_code}' -H "Jenkins-Crumb: $crumb" -X POST "$JENKINS/job/ledgerpay/build")
fi
if [[ "$code" != "201" ]]; then echo "Jenkins refused to start the build (HTTP $code)"; rm -f "$cookies"; exit 1; fi
echo "Started build #$before (DEPLOY=$deploy): $JENKINS/job/ledgerpay/$before/"

result=""
for _ in $(seq 1 720); do   # up to 60 minutes
  state=$(api "$JENKINS/job/ledgerpay/$before/api/json?tree=building,result" || true)
  if [[ "$state" == *'"building":false'* ]]; then
    result=$(echo "$state" | sed -E 's/.*"result":"([A-Z_]+)".*/\1/')
    break
  fi
  sleep 5
done

echo
echo "Stages:"
api "$JENKINS/job/ledgerpay/$before/wfapi/describe" | grep -oE '"name":"[^"]+","execNode":"[^"]*","status":"[A-Z_]+"[^}]*"durationMillis":[0-9]+' \
  | sed -E 's/"name":"([^"]+)".*"status":"([A-Z_]+)".*"durationMillis":([0-9]+)/\1|\2|\3/' \
  | while IFS='|' read -r name status millis; do printf '  %-22s %-12s %4d s\n' "$name" "$status" $((millis / 1000)); done
tests=$(api "$JENKINS/job/ledgerpay/$before/testReport/api/json?tree=passCount,failCount,skipCount" || true)
echo
echo "Tests:  $(echo "$tests" | grep -oE '"(pass|fail|skip)Count":[0-9]+' | tr '\n' ' ')"
echo "Result: ${result:-UNKNOWN (still running?)}"
rm -f "$cookies"
[[ "$result" == "SUCCESS" ]]
