# End-to-end test of the whole system:
#   1. starts every Compose profile (images must exist: scripts\build-images.ps1)
#   2. waits until all eight services are healthy
#   3. runs the REST Assured scenario of the e2e-tests module through the API gateway
#   4. follows the correlation ID of the test's payment through the logs of the services

$failures = 0
function Pass($message) { Write-Host "  OK    $message" }
function Fail($message) { Write-Host "  FAIL  $message"; $script:failures++ }

Push-Location (Join-Path $PSScriptRoot '..')
try {
    if (-not (Test-Path 'infra\.env')) {
        Write-Host 'infra\.env is missing. Copy infra\.env.example to infra\.env and set the passwords.'
        exit 1
    }

    Write-Host 'Starting the stack'
    docker compose -f infra/docker-compose.yml --profile infra --profile platform --profile apps up -d

    Write-Host ''
    Write-Host 'Waiting for the services'
    $services = 'config-server', 'discovery-server', 'api-gateway', 'auth-service', 'account-service',
                'payment-service', 'notification-service', 'batch-service'
    foreach ($service in $services) {
        $status = 'unknown'
        foreach ($i in 1..60) {
            $status = docker inspect -f '{{.State.Health.Status}}' "ledgerpay-$service" 2>$null
            if ($status -eq 'healthy') { break }
            Start-Sleep -Seconds 5
        }
        if ($status -eq 'healthy') { Pass "$service is healthy" } else { Fail "$service status: $status" }
    }
    if ($failures -gt 0) { Write-Host 'The stack is not healthy; not running the tests.'; exit 1 }

    # A service is healthy a little before the gateway has it in its copy of the Eureka registry.
    # Until then the gateway answers 503. So ask the gateway for something that it must fetch FROM each
    # service and that needs no login: the service's OpenAPI document. (A protected path would not do:
    # without a token the gateway itself answers 401 and never contacts the service.)
    Write-Host ''
    Write-Host 'Waiting for the gateway routes'
    foreach ($service in 'auth-service', 'account-service', 'payment-service', 'notification-service', 'batch-service') {
        $code = 0
        foreach ($i in 1..36) {
            try {
                $code = [int](Invoke-WebRequest -Uri "http://localhost:8080/docs/$service/v3/api-docs" -UseBasicParsing -TimeoutSec 15).StatusCode
            } catch {
                $code = 0
                if ($_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
            }
            if ($code -eq 200) { break }
            Start-Sleep -Seconds 5
        }
        if ($code -eq 200) { Pass "gateway reaches $service" } else { Fail "gateway -> ${service}: HTTP $code" }
    }
    if ($failures -gt 0) { Write-Host 'The gateway cannot reach every service; not running the tests.'; exit 1 }

    Write-Host ''
    Write-Host 'Running the end-to-end scenario'
    # The administrator password goes to the test as an environment variable; it is never printed.
    $adminLine = Get-Content 'infra\.env' | Where-Object { $_ -match '^AUTH_ADMIN_PASSWORD=(.*)$' } | Select-Object -First 1
    $env:E2E_ADMIN_PASSWORD = $adminLine -replace '^AUTH_ADMIN_PASSWORD=', ''
    & .\mvnw.cmd -B -ntp -Pe2e -pl e2e-tests verify
    if ($LASTEXITCODE -eq 0) { Pass 'end-to-end scenario (9 steps)' } else { Fail 'end-to-end scenario - see e2e-tests\target\failsafe-reports' }
    Remove-Item Env:\E2E_ADMIN_PASSWORD

    Write-Host ''
    Write-Host 'Following the correlation ID through the logs'
    $idFile = 'e2e-tests\target\e2e-correlation-id.txt'
    if (-not (Test-Path $idFile)) {
        Fail 'the test did not write its correlation ID'
    } else {
        $correlationId = (Get-Content $idFile -Raw).Trim()
        Write-Host "  correlation ID: $correlationId"
        # gateway -> payment-service -> account-service (HTTP), then -> notification-service (JMS)
        foreach ($service in 'api-gateway', 'payment-service', 'account-service', 'notification-service') {
            # cmd merges the container's two output streams; PowerShell 5.1 would turn stderr lines into errors
            $lines = @(cmd /c "docker logs ledgerpay-$service 2>&1" | Where-Object { $_.Contains($correlationId) }).Count
            if ($lines -gt 0) { Pass "$service logged it ($lines lines)" } else { Fail "$service has no log line with the correlation ID" }
        }
    }

    Write-Host ''
    if ($failures -eq 0) { Write-Host 'End-to-end test passed.' } else { Write-Host "$failures check(s) failed."; exit 1 }
} finally {
    Pop-Location
}
