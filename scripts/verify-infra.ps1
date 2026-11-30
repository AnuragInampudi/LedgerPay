# Phase 0 Definition of Done check for the "infra" profile:
#   1. Oracle container is healthy          2. the 5 service schemas exist in FREEPDB1
#   3. ActiveMQ web console answers         4. Mailpit web UI answers

$failures = 0
function Pass($message) { Write-Host "  OK    $message" }
function Fail($message) { Write-Host "  FAIL  $message"; $script:failures++ }

# Returns the HTTP status code of a URL, or 0 when nothing answers.
function Get-HttpStatus($url) {
    try {
        return [int](Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 5).StatusCode
    } catch {
        if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode }
        return 0
    }
}

Write-Host 'Waiting for Oracle to become healthy (first start can take 2 minutes)...'
$status = 'unknown'
foreach ($i in 1..60) {
    $status = docker inspect -f '{{.State.Health.Status}}' ledgerpay-oracle 2>$null
    if ($status -eq 'healthy') { break }
    Start-Sleep -Seconds 5
}
if ($status -eq 'healthy') { Pass 'Oracle container is healthy' } else { Fail "Oracle container status: $status" }

# The init script may still be running just after "healthy", so retry the schema check.
# The query is copied into the container and run there. Piping it from PowerShell instead can
# prepend an invisible byte-order mark, which SQL*Plus rejects as an unknown command.
$sqlFile = Join-Path $PSScriptRoot 'verify-infra.sql'
$expected = 'ACCOUNT AUTH BATCH NOTIFY PAYMENT'
$found = ''
foreach ($i in 1..12) {
    docker cp $sqlFile ledgerpay-oracle:/tmp/verify-infra.sql 2>$null | Out-Null
    $output = docker exec ledgerpay-oracle sqlplus -s / as sysdba '@/tmp/verify-infra.sql' 2>$null
    $found = (($output | ForEach-Object { "$_".Trim() } | Where-Object { $_ }) -join ' ')
    if ($found -eq $expected) { break }
    Start-Sleep -Seconds 5
}
if ($found -eq $expected) { Pass "5 schemas exist: $found" } else { Fail "schemas found: '$found' (expected: $expected)" }

# The console asks for a login, so 401 also proves it is reachable.
$code = Get-HttpStatus 'http://localhost:8161/'
if ($code -in 200, 302, 401) { Pass "ActiveMQ console reachable (HTTP $code)" } else { Fail "ActiveMQ console http://localhost:8161 -> HTTP $code" }

$code = Get-HttpStatus 'http://localhost:8025/'
if ($code -eq 200) { Pass "Mailpit UI reachable (HTTP $code)" } else { Fail "Mailpit UI http://localhost:8025 -> HTTP $code" }

Write-Host ''
if ($failures -eq 0) { Write-Host 'Infra verified.' } else { Write-Host "$failures check(s) failed."; exit 1 }
