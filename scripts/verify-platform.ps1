# Phase 2 Definition of Done check for the "platform" profile:
#   1. config-server is healthy and refuses anonymous requests
#   2. config-server serves payment-service configuration to an authenticated client
#   3. discovery-server (Eureka) is healthy
#   4. discovery-server fetched its own configuration from config-server (the "sample client")

$failures = 0
function Pass($message) { Write-Host "  OK    $message" }
function Fail($message) { Write-Host "  FAIL  $message"; $script:failures++ }

# Calls a URL and returns status code and body; never throws. $headers is optional.
function Invoke-Http($url, $headers = @{}) {
    try {
        $response = Invoke-WebRequest -Uri $url -Headers $headers -UseBasicParsing -TimeoutSec 10
        $body = $response.Content
        # For content types PowerShell does not recognise as text (the actuator's own JSON type),
        # Content is a byte array and has to be decoded.
        if ($body -is [byte[]]) { $body = [Text.Encoding]::UTF8.GetString($body) }
        return @{ Code = [int]$response.StatusCode; Body = $body }
    } catch {
        $code = 0
        if ($_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
        return @{ Code = $code; Body = '' }
    }
}

function Wait-Healthy($container) {
    $status = 'unknown'
    foreach ($i in 1..36) {
        $status = docker inspect -f '{{.State.Health.Status}}' $container 2>$null
        if ($status -eq 'healthy') { break }
        Start-Sleep -Seconds 5
    }
    if ($status -eq 'healthy') { Pass "$container is healthy" } else { Fail "$container status: $status" }
}

# Read the Config Server login from infra\.env without printing it.
$envFile = Join-Path $PSScriptRoot '..\infra\.env'
$settings = @{}
Get-Content $envFile | Where-Object { $_ -match '^(\w+)=(.*)$' } | ForEach-Object { $settings[$Matches[1]] = $Matches[2] }
$pair = "$($settings['CONFIG_SERVER_USER']):$($settings['CONFIG_SERVER_PASSWORD'])"
$basicAuth = @{ Authorization = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($pair)) }

Write-Host 'Waiting for the platform containers...'
Wait-Healthy 'ledgerpay-config-server'
Wait-Healthy 'ledgerpay-discovery-server'

$anonymous = Invoke-Http 'http://localhost:8888/payment-service/default'
if ($anonymous.Code -eq 401) { Pass 'config-server rejects a request without login (HTTP 401)' } else { Fail "anonymous config request -> HTTP $($anonymous.Code) (expected 401)" }

$config = Invoke-Http 'http://localhost:8888/payment-service/docker' $basicAuth
if ($config.Body -like '*ledgerpay.limits.daily-amount*' -and $config.Body -like '*application-docker.yml*') {
    Pass 'config-server serves payment-service.yml and application-docker.yml'
} else {
    Fail 'payment-service configuration is missing expected content'
}

$info = Invoke-Http 'http://localhost:8761/actuator/info'
if ($info.Body -like '*config-server*' -and $info.Body -like '*discovery-server.yml*') {
    Pass 'discovery-server received its configuration from config-server'
} else {
    Fail "discovery-server /actuator/info does not show config-server values: $($info.Body)"
}

$registry = Invoke-Http 'http://localhost:8761/eureka/apps' @{ Accept = 'application/json' }
if ($registry.Code -eq 200) { Pass 'Eureka registry API answers (HTTP 200)' } else { Fail "Eureka registry API -> HTTP $($registry.Code)" }

Write-Host ''
if ($failures -eq 0) { Write-Host 'Platform verified.' } else { Write-Host "$failures check(s) failed."; exit 1 }
