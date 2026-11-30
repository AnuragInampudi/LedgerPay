# Smoke test of the Kubernetes deployment, through the gateway's NodePort:
# health -> register -> login -> two accounts -> deposit -> payment -> mail.
# A smoke test answers one question after a deployment: "is the system alive?". It is not a full test.
$gateway = if ($env:K8S_GATEWAY_URL) { $env:K8S_GATEWAY_URL } else { 'http://localhost:8080' }
$mailpit = if ($env:K8S_MAILPIT_URL) { $env:K8S_MAILPIT_URL } else { 'http://localhost:8025' }

$failures = 0
function Pass($message) { Write-Host "  OK    $message" }
function Fail($message) { Write-Host "  FAIL  $message"; $script:failures++ }

# Calls a URL and returns status code and body; never throws.
function Invoke-Http($method, $url, $headers = @{}, $jsonBody = $null) {
    try {
        $arguments = @{ Method = $method; Uri = $url; Headers = $headers; UseBasicParsing = $true; TimeoutSec = 20 }
        if ($jsonBody) { $arguments.Body = $jsonBody; $arguments.ContentType = 'application/json' }
        $response = Invoke-WebRequest @arguments
        $body = $response.Content
        if ($body -is [byte[]]) { $body = [Text.Encoding]::UTF8.GetString($body) }
        return @{ Code = [int]$response.StatusCode; Body = $body }
    } catch {
        $code = 0
        if ($_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
        return @{ Code = $code; Body = '' }
    }
}

Write-Host "Smoke test against $gateway"

$health = $null
foreach ($i in 1..30) {
    $health = Invoke-Http 'GET' "$gateway/actuator/health"
    if ($health.Body -like '*"status":"UP"*') { break }
    Start-Sleep -Seconds 5
}
if ($health.Body -like '*"status":"UP"*') { Pass 'gateway /actuator/health is UP' } else { Fail "gateway health -> HTTP $($health.Code)" }

$email = "smoke-$([DateTimeOffset]::UtcNow.ToUnixTimeSeconds())-$(Get-Random)@example.com"
$password = "Smoke-$([guid]::NewGuid())-Aa1!"   # generated here, used once, never stored

$register = Invoke-Http 'POST' "$gateway/api/v1/auth/register" @{} (@{ email = $email; password = $password; fullName = 'Smoke Test' } | ConvertTo-Json)
if ($register.Code -eq 201) { Pass 'register -> HTTP 201' } else { Fail "register -> HTTP $($register.Code)" }

$login = Invoke-Http 'POST' "$gateway/api/v1/auth/login" @{} (@{ email = $email; password = $password } | ConvertTo-Json)
$token = $null
if ($login.Code -eq 200) { $token = ($login.Body | ConvertFrom-Json).accessToken }
if ($token) { Pass 'login returns a token' } else { Fail "login -> HTTP $($login.Code)" }
$bearer = @{ Authorization = "Bearer $token" }

function Open-Account($nickname) {
    $response = Invoke-Http 'POST' "$gateway/api/v1/accounts" $bearer (@{ type = 'CHECKING'; currency = 'USD'; nickname = $nickname } | ConvertTo-Json)
    if ($response.Code -eq 201) { return $response.Body | ConvertFrom-Json }
    return $null
}
$first = Open-Account 'smoke-1'
$second = Open-Account 'smoke-2'
if ($first -and $second) { Pass 'two accounts opened' } else { Fail 'open account failed' }

$depositHeaders = @{ Authorization = "Bearer $token"; 'Idempotency-Key' = [guid]::NewGuid().ToString() }
$deposit = Invoke-Http 'POST' "$gateway/api/v1/accounts/$($first.id)/deposits" $depositHeaders (@{ amount = '100.00'; currency = 'USD' } | ConvertTo-Json)
if ($deposit.Code -eq 201) { Pass 'deposit 100.00 -> HTTP 201' } else { Fail "deposit -> HTTP $($deposit.Code)" }

# payment-service calls account-service and auth-service by their Kubernetes Service names
$paymentHeaders = @{ Authorization = "Bearer $token"; 'Idempotency-Key' = [guid]::NewGuid().ToString() }
$paymentBody = @{ sourceAccountId = $first.id; destinationAccountNumber = $second.accountNumber
    amount = '25.00'; currency = 'USD'; description = 'smoke' } | ConvertTo-Json
$payment = Invoke-Http 'POST' "$gateway/api/v1/payments" $paymentHeaders $paymentBody
if ($payment.Body -like '*"status":"COMPLETED"*') { Pass 'payment of 25.00 -> COMPLETED' } else { Fail "payment -> HTTP $($payment.Code)" }

$account = Invoke-Http 'GET' "$gateway/api/v1/accounts/$($first.id)" $bearer
if ($account.Body -like '*"amount":"75.00"*') { Pass 'balance is 75.00' } else { Fail "balance: $($account.Body)" }

$mailQuery = [uri]::EscapeDataString("to:$email")
$inbox = $null
foreach ($i in 1..24) {
    $inbox = Invoke-Http 'GET' "$mailpit/api/v1/search?query=$mailQuery"
    if ($inbox.Body -like '*Payment of 25.00 USD completed*') { break }
    Start-Sleep -Seconds 5
}
if ($inbox.Body -like '*Payment of 25.00 USD completed*') {
    Pass 'payment mail arrived in Mailpit (outbox -> ActiveMQ -> notification-service)'
} else {
    Fail 'no payment mail in Mailpit'
}

Write-Host ''
if ($failures -eq 0) { Write-Host 'Smoke test passed.' } else { Write-Host "$failures check(s) failed."; exit 1 }
