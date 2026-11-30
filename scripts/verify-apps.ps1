# Checks the business services running in Docker (Compose profile "apps").
# It grows with each phase; today it covers auth-service (Phase 3):
#   healthy, registered in Eureka, configured by the Config Server,
#   register -> login -> /me, JWKS, and a service token for payment-service.

$failures = 0
function Pass($message) { Write-Host "  OK    $message" }
function Fail($message) { Write-Host "  FAIL  $message"; $script:failures++ }

# Calls a URL and returns status code and body; never throws.
function Invoke-Http($method, $url, $headers = @{}, $jsonBody = $null) {
    try {
        $arguments = @{ Method = $method; Uri = $url; Headers = $headers; UseBasicParsing = $true; TimeoutSec = 15 }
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

# Reads infra\.env into a table without printing it.
$settings = @{}
Get-Content (Join-Path $PSScriptRoot '..\infra\.env') | Where-Object { $_ -match '^(\w+)=(.*)$' } |
    ForEach-Object { $settings[$Matches[1]] = $Matches[2] }

$auth = 'http://localhost:8081'

$status = 'unknown'
foreach ($i in 1..36) {
    $status = docker inspect -f '{{.State.Health.Status}}' ledgerpay-auth-service 2>$null
    if ($status -eq 'healthy') { break }
    Start-Sleep -Seconds 5
}
if ($status -eq 'healthy') { Pass 'auth-service is healthy' } else { Fail "auth-service status: $status" }

# Registration with Eureka happens up to 30 s after start, so retry.
$registered = $false
foreach ($i in 1..12) {
    $eureka = Invoke-Http 'GET' 'http://localhost:8761/eureka/apps/AUTH-SERVICE' @{ Accept = 'application/json' }
    if ($eureka.Body -like '*"status":"UP"*') { $registered = $true; break }
    Start-Sleep -Seconds 5
}
if ($registered) { Pass 'auth-service is registered in Eureka as UP' } else { Fail 'auth-service is not registered in Eureka' }

$info = Invoke-Http 'GET' "$auth/actuator/info"
if ($info.Body -like '*config-server*') { Pass 'auth-service got its configuration from config-server' } else { Fail "/actuator/info: $($info.Body)" }

# A fresh e-mail each run, and a throw-away password for this throw-away user.
$stamp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$email = "verify-$stamp-$(Get-Random)@example.com"
$password = "Verify-$stamp-Pw9"

$register = Invoke-Http 'POST' "$auth/api/v1/auth/register" @{} (@{ email = $email; password = $password; fullName = 'Verify Script' } | ConvertTo-Json)
if ($register.Code -eq 201) { Pass 'register -> HTTP 201' } else { Fail "register -> HTTP $($register.Code)" }

$login = Invoke-Http 'POST' "$auth/api/v1/auth/login" @{} (@{ email = $email; password = $password } | ConvertTo-Json)
$token = $null
if ($login.Body) { $token = ($login.Body | ConvertFrom-Json).accessToken }
if ($token) { Pass 'login returns an access token' } else { Fail 'login returned no token' }

$me = Invoke-Http 'GET' "$auth/api/v1/auth/me" @{ Authorization = "Bearer $token" }
if ($me.Body -like "*$email*" -and $me.Body -like '*CUSTOMER*') { Pass "/me returns the profile of the token's user" } else { Fail "/me: $($me.Body)" }

$anonymous = Invoke-Http 'GET' "$auth/api/v1/auth/me"
if ($anonymous.Code -eq 401) { Pass '/me without a token -> HTTP 401' } else { Fail "/me without a token -> HTTP $($anonymous.Code)" }

$wrong = Invoke-Http 'POST' "$auth/api/v1/auth/login" @{} (@{ email = $email; password = 'Wrong-Password-123' } | ConvertTo-Json)
if ($wrong.Code -eq 401) { Pass 'login with a wrong password -> HTTP 401' } else { Fail "wrong password -> HTTP $($wrong.Code)" }

$jwks = Invoke-Http 'GET' "$auth/.well-known/jwks.json"
if ($jwks.Body -like '*"kty":"RSA"*' -and $jwks.Body -notlike '*"d":*') { Pass 'JWKS publishes the RSA public key only' } else { Fail 'JWKS looks wrong' }

$admin = Invoke-Http 'POST' "$auth/api/v1/auth/login" @{} (@{ email = 'admin@ledgerpay.dev'; password = $settings['AUTH_ADMIN_PASSWORD'] } | ConvertTo-Json)
if ($admin.Body -like '*accessToken*') { Pass 'the seeded administrator can log in' } else { Fail 'admin login failed' }

$pair = "payment-service:$($settings['PAYMENT_SERVICE_CLIENT_SECRET'])"
$basic = @{ Authorization = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($pair)) }
$service = Invoke-Http 'POST' "$auth/api/v1/auth/service-token" $basic
if ($service.Body -like '*accessToken*' -and $service.Body -like '*"expiresIn":300*') {
    Pass 'payment-service gets a 5-minute service token'
} else {
    Fail 'service token request failed'
}

# ---- through the gateway (Phase 4) -------------------------------------------------------
$gateway = 'http://localhost:8080'

# The gateway needs a moment to download the registry from Eureka before lb:// routes work.
$gwToken = $null
foreach ($i in 1..18) {
    $gwLogin = Invoke-Http 'POST' "$gateway/api/v1/auth/login" @{} (@{ email = $email; password = $password } | ConvertTo-Json)
    if ($gwLogin.Body -like '*accessToken*') { $gwToken = ($gwLogin.Body | ConvertFrom-Json).accessToken; break }
    Start-Sleep -Seconds 5
}
if ($gwToken) { Pass 'login THROUGH THE GATEWAY returns an access token' } else { Fail 'gateway login failed' }

$gwMe = Invoke-Http 'GET' "$gateway/api/v1/auth/me" @{ Authorization = "Bearer $gwToken" }
if ($gwMe.Body -like "*$email*") { Pass 'gateway routes /me to auth-service' } else { Fail "gateway /me: $($gwMe.Body)" }

$gwAnonymous = Invoke-Http 'GET' "$gateway/api/v1/auth/me"
if ($gwAnonymous.Code -eq 401) { Pass 'gateway rejects a request without a token (HTTP 401)' } else { Fail "gateway without token -> HTTP $($gwAnonymous.Code)" }

$internal = Invoke-Http 'POST' "$gateway/internal/v1/transfers" @{ Authorization = "Bearer $gwToken" }
if ($internal.Code -eq 404) { Pass 'gateway hides /internal/** (HTTP 404)' } else { Fail "/internal -> HTTP $($internal.Code)" }

$hidden = Invoke-Http 'POST' "$gateway/api/v1/auth/service-token" $basic
if ($hidden.Code -eq 404) { Pass 'gateway hides the service-token endpoint (HTTP 404)' } else { Fail "service-token via gateway -> HTTP $($hidden.Code)" }

$docs = Invoke-Http 'GET' "$gateway/docs/auth-service/v3/api-docs"
if ($docs.Code -eq 200) { Pass 'gateway serves the auth-service OpenAPI document' } else { Fail "docs via gateway -> HTTP $($docs.Code)" }

# ---- account-service, through the gateway (Phase 5) --------------------------------------
$status = 'unknown'
foreach ($i in 1..36) {
    $status = docker inspect -f '{{.State.Health.Status}}' ledgerpay-account-service 2>$null
    if ($status -eq 'healthy') { break }
    Start-Sleep -Seconds 5
}
if ($status -eq 'healthy') { Pass 'account-service is healthy' } else { Fail "account-service status: $status" }

$bearer = @{ Authorization = "Bearer $gwToken" }
$newAccount = @{ type = 'CHECKING'; currency = 'USD'; nickname = 'verify' } | ConvertTo-Json

# the gateway may not have account-service in its registry copy yet, so retry the first call
$first = $null
foreach ($i in 1..18) {
    $response = Invoke-Http 'POST' "$gateway/api/v1/accounts" $bearer $newAccount
    if ($response.Code -eq 201) { $first = $response.Body | ConvertFrom-Json; break }
    Start-Sleep -Seconds 5
}
$secondResponse = Invoke-Http 'POST' "$gateway/api/v1/accounts" $bearer $newAccount
$second = $null
if ($secondResponse.Body) { $second = $secondResponse.Body | ConvertFrom-Json }
if ($first -and $second) { Pass 'two accounts opened through the gateway' } else { Fail 'opening accounts failed' }

$key = [guid]::NewGuid().ToString()
$depositHeaders = @{ Authorization = "Bearer $gwToken"; 'Idempotency-Key' = $key }
$depositBody = @{ amount = '1000.00'; currency = 'USD' } | ConvertTo-Json
$deposit1 = Invoke-Http 'POST' "$gateway/api/v1/accounts/$($first.id)/deposits" $depositHeaders $depositBody
$deposit2 = Invoke-Http 'POST' "$gateway/api/v1/accounts/$($first.id)/deposits" $depositHeaders $depositBody
if ($deposit1.Code -eq 201) { Pass 'deposit 1000.00 -> HTTP 201' } else { Fail "deposit -> HTTP $($deposit1.Code)" }
if ($deposit2.Code -eq 200) { Pass 'same deposit again -> HTTP 200 (replayed, not added twice)' } else { Fail "deposit replay -> HTTP $($deposit2.Code)" }

$account = Invoke-Http 'GET' "$gateway/api/v1/accounts/$($first.id)" $bearer
if ($account.Body -like '*"amount":"1000.00"*') { Pass 'balance is 1000.00 (the money was added once)' } else { Fail "balance: $($account.Body)" }

# A service token lets "payment-service" post a transfer directly at account-service.
$serviceToken = $null
if ($service.Body) { $serviceToken = ($service.Body | ConvertFrom-Json).accessToken }
$userId = $null
if ($gwMe.Body) { $userId = ($gwMe.Body | ConvertFrom-Json).userId }
$transferBody = @{ reference = "VERIFY-$key"; sourceAccountPublicId = $first.id; destinationAccountNumber = $second.accountNumber
    amount = '250.00'; currency = 'USD'; initiatedByUserId = $userId; description = 'verify' } | ConvertTo-Json
$transfer = Invoke-Http 'POST' 'http://localhost:8082/internal/v1/transfers' @{ Authorization = "Bearer $serviceToken" } $transferBody
if ($transfer.Code -eq 201) { Pass 'internal transfer of 250.00 with a service token -> HTTP 201' } else { Fail "internal transfer -> HTTP $($transfer.Code)" }

$refused = Invoke-Http 'POST' 'http://localhost:8082/internal/v1/transfers' $bearer '{}'
if ($refused.Code -eq 403) { Pass 'a customer token is refused on /internal (HTTP 403)' } else { Fail "customer on /internal -> HTTP $($refused.Code)" }

$lines = Invoke-Http 'GET' "$gateway/api/v1/accounts/$($first.id)/transactions" $bearer
if ($lines.Body -like '*"totalElements":2*' -and $lines.Body -like '*DEBIT*' -and $lines.Body -like '*CREDIT*') {
    Pass 'transactions show the deposit (CREDIT) and the transfer (DEBIT)'
} else {
    Fail "transactions: $($lines.Body)"
}

# ---- payment-service, through the gateway (Phase 6) --------------------------------------
$status = 'unknown'
foreach ($i in 1..36) {
    $status = docker inspect -f '{{.State.Health.Status}}' ledgerpay-payment-service 2>$null
    if ($status -eq 'healthy') { break }
    Start-Sleep -Seconds 5
}
if ($status -eq 'healthy') { Pass 'payment-service is healthy' } else { Fail "payment-service status: $status" }

$paymentBody = @{ sourceAccountId = $first.id; destinationAccountNumber = $second.accountNumber
    amount = '100.00'; currency = 'USD'; description = 'verify' } | ConvertTo-Json

# payment-service finds account-service and auth-service through Eureka; give the registry copies time
$payment = $null
$paymentHeaders = $null
foreach ($i in 1..18) {
    $paymentHeaders = @{ Authorization = "Bearer $gwToken"; 'Idempotency-Key' = [guid]::NewGuid().ToString() }
    $response = Invoke-Http 'POST' "$gateway/api/v1/payments" $paymentHeaders $paymentBody
    if ($response.Code -eq 201 -and $response.Body -like '*"status":"COMPLETED"*') { $payment = $response.Body | ConvertFrom-Json; break }
    Start-Sleep -Seconds 5
}
if ($payment) { Pass 'payment of 100.00 through the gateway -> HTTP 201, COMPLETED' } else { Fail 'payment failed' }

$replay = Invoke-Http 'POST' "$gateway/api/v1/payments" $paymentHeaders $paymentBody
if ($replay.Code -eq 200 -and $payment -and ($replay.Body | ConvertFrom-Json).id -eq $payment.id) {
    Pass 'same payment again -> HTTP 200 with the same payment (replayed)'
} else {
    Fail "payment replay -> HTTP $($replay.Code)"
}

$account = Invoke-Http 'GET' "$gateway/api/v1/accounts/$($first.id)" $bearer
if ($account.Body -like '*"amount":"650.00"*') {
    Pass 'source balance is 650.00 (1000 - 250 - 100: the payment moved money once)'
} else {
    Fail "balance after payment: $($account.Body)"
}

$limits = Invoke-Http 'GET' "$gateway/api/v1/payments/limits" $bearer
if ($limits.Body -like '*"dailyLimit"*' -and $limits.Body -like '*"amount":"100.00"*') { Pass 'limits show 100.00 used today' } else { Fail "limits: $($limits.Body)" }

$adminToken = $null
if ($admin.Body) { $adminToken = ($admin.Body | ConvertFrom-Json).accessToken }
$breakers = Invoke-Http 'GET' 'http://localhost:8083/actuator/circuitbreakers' @{ Authorization = "Bearer $adminToken" }
if ($breakers.Body -like '*"account-service"*' -and $breakers.Body -like '*"state":"CLOSED"*') {
    Pass 'circuit breaker for account-service is CLOSED'
} else {
    Fail "circuit breakers: $($breakers.Body)"
}

Write-Host ''
Write-Host 'notification-service'
$status = 'unknown'
foreach ($i in 1..36) {
    $status = docker inspect -f '{{.State.Health.Status}}' ledgerpay-notification-service 2>$null
    if ($status -eq 'healthy') { break }
    Start-Sleep -Seconds 5
}
if ($status -eq 'healthy') { Pass 'notification-service is healthy' } else { Fail "notification-service status: $status" }

# E-mails are sent asynchronously (outbox -> queue -> listener -> Mailpit), so poll Mailpit's API.
$mailQuery = [uri]::EscapeDataString("to:$email")
$inbox = $null
foreach ($i in 1..24) {
    $inbox = Invoke-Http 'GET' "http://localhost:8025/api/v1/search?query=$mailQuery" @{}
    if ($inbox.Body -like '*Welcome to LedgerPay*' -and $inbox.Body -like '*Payment of 100.00 USD completed*') { break }
    Start-Sleep -Seconds 5
}
if ($inbox.Body -like '*Welcome to LedgerPay*') { Pass 'Mailpit holds the welcome mail for the registered user' } else { Fail 'no welcome mail in Mailpit' }
if ($inbox.Body -like '*Payment of 100.00 USD completed*') { Pass 'Mailpit holds the payment confirmation mail' } else { Fail 'no payment confirmation mail in Mailpit' }

# A freshly started service is healthy before the gateway's copy of the Eureka registry knows it
# (the gateway answers 503 until then), so this call is retried for a while.
$history = $null
foreach ($i in 1..18) {
    $history = Invoke-Http 'GET' "$gateway/api/v1/notifications" $bearer
    if ($history.Body -like '*"content"*') { break }
    Start-Sleep -Seconds 5
}
if ($history.Body -like '*"template":"PAYMENT_COMPLETED"*' -and $history.Body -like '*"status":"SENT"*' -and $history.Body -notlike "*$email*") {
    Pass 'notification history through the gateway shows the mail as SENT, recipient masked'
} else {
    Fail "notification history: $($history.Body)"
}

$failedList = Invoke-Http 'GET' "$gateway/api/v1/admin/notifications/failed" $bearer
if ($failedList.Code -eq 403) { Pass 'failed-notifications list refuses a customer -> HTTP 403' } else { Fail "admin list as customer -> HTTP $($failedList.Code)" }

# ---- batch-service, through the gateway (Phase 8) ------------------------------------------
Write-Host ''
Write-Host 'batch-service'
$status = 'unknown'
foreach ($i in 1..36) {
    $status = docker inspect -f '{{.State.Health.Status}}' ledgerpay-batch-service 2>$null
    if ($status -eq 'healthy') { break }
    Start-Sleep -Seconds 5
}
if ($status -eq 'healthy') { Pass 'batch-service is healthy' } else { Fail "batch-service status: $status" }

$utcNow = [DateTime]::UtcNow
$today = $utcNow.ToString('yyyy-MM-dd')
$thisMonth = $utcNow.ToString('yyyy-MM')
$adminBearer = @{ Authorization = "Bearer $adminToken" }

# Starts a job as administrator and returns its execution ID ($null if the start was refused).
# runTag makes every start a new job instance, so the script can be run again and again.
function Start-BatchJob([string]$jobName, [string]$parameterName, [string]$parameterValue) {
    foreach ($i in 1..18) {
        $body = @{ params = @{ $parameterName = $parameterValue; runTag = [guid]::NewGuid().ToString() } } | ConvertTo-Json
        $response = Invoke-Http 'POST' "$gateway/api/v1/admin/jobs/$jobName/runs" $adminBearer $body
        if ($response.Code -eq 202) { return ($response.Body | ConvertFrom-Json).executionId }
        Start-Sleep -Seconds 5   # the gateway may not know the new service yet (503)
    }
    return $null
}

# Polls the status of a run until it is no longer running; returns the last answer.
function Wait-BatchJob([string]$jobName, $executionId) {
    $run = $null
    foreach ($i in 1..30) {
        $run = Invoke-Http 'GET' "$gateway/api/v1/admin/jobs/$jobName/runs/$executionId" $adminBearer
        # the top-level status is the status of the JOB (the steps have their own)
        if ($run.Code -eq 200 -and ($run.Body | ConvertFrom-Json).status -in 'COMPLETED', 'FAILED') { break }
        Start-Sleep -Seconds 2
    }
    return $run
}

$reconId = Start-BatchJob 'dailyReconciliationJob' 'businessDate' $today
if ($reconId) { Pass 'reconciliation job started through the gateway -> HTTP 202' } else { Fail 'reconciliation job did not start' }
$reconRun = Wait-BatchJob 'dailyReconciliationJob' $reconId
if ($reconRun.Code -eq 200 -and ($reconRun.Body | ConvertFrom-Json).status -eq 'COMPLETED') { Pass 'reconciliation job COMPLETED' } else { Fail "reconciliation run: $($reconRun.Body)" }

$recon = Invoke-Http 'GET' "$gateway/api/v1/admin/recon/runs?date=$today" $adminBearer
$newest = $null
if ($recon.Code -eq 200) { $newest = @($recon.Body | ConvertFrom-Json)[0].run }   # the newest run is first
if ($newest -and $newest.mismatches -eq 0 -and $newest.unbalancedJournals -eq 0 -and $newest.accountsChecked -gt 0) {
    Pass 'reconciliation of the real ledger: every balance matches, every journal is balanced'
} else {
    Fail "reconciliation result: $($recon.Body)"
}

$statementId = Start-BatchJob 'monthlyStatementJob' 'period' $thisMonth
$statementRun = Wait-BatchJob 'monthlyStatementJob' $statementId
if ($statementRun.Code -eq 200 -and ($statementRun.Body | ConvertFrom-Json).status -eq 'COMPLETED' -and $statementRun.Body -like '*statementWorker:partition*') {
    Pass 'statement job COMPLETED in partitions'
} else {
    Fail "statement run: $($statementRun.Body)"
}

$statementSubject = "Your LedgerPay statement for $thisMonth"
foreach ($i in 1..24) {
    $inbox = Invoke-Http 'GET' "http://localhost:8025/api/v1/search?query=$mailQuery" @{}
    if ($inbox.Body -like "*$statementSubject*") { break }
    Start-Sleep -Seconds 5
}
if ($inbox.Body -like "*$statementSubject*") {
    Pass 'Mailpit holds the statement mail (batch -> outbox -> queue -> notification-service)'
} else {
    Fail 'no statement mail in Mailpit'
}

$customerStart = Invoke-Http 'POST' "$gateway/api/v1/admin/jobs/dailyReconciliationJob/runs" $bearer (@{ params = @{ businessDate = $today } } | ConvertTo-Json)
if ($customerStart.Code -eq 403) { Pass 'starting a job as a customer -> HTTP 403' } else { Fail "job start as customer -> HTTP $($customerStart.Code)" }

Write-Host ''
if ($failures -eq 0) { Write-Host 'Apps verified.' } else { Write-Host "$failures check(s) failed."; exit 1 }
