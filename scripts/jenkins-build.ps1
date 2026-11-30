# Starts the "ledgerpay" pipeline in the local Jenkins, waits for it and prints the result of
# every stage.  Usage:  .\scripts\jenkins-build.ps1 [deploy]
#   deploy   also run the "Deploy to kind" and "Smoke Test" stages (needs scripts\k8s-up.ps1 first)
$jenkins = 'http://localhost:8090'
$deploy = if ($args.Count -gt 0 -and $args[0] -eq 'deploy') { 'true' } else { 'false' }

# The admin password is read from the gitignored ci\jenkins\.env and never printed.
$line = Get-Content (Join-Path $PSScriptRoot '..\ci\jenkins\.env') | Where-Object { $_ -match '^JENKINS_ADMIN_PASSWORD=' } | Select-Object -First 1
$password = $line -replace '^JENKINS_ADMIN_PASSWORD=', ''
$basic = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("admin:$password"))
$headers = @{ Authorization = $basic }

# Jenkins protects POST requests with a one-time token (a "crumb") that belongs to the session.
$crumb = Invoke-RestMethod -Uri "$jenkins/crumbIssuer/api/json" -Headers $headers -SessionVariable session
$headers[$crumb.crumbRequestField] = $crumb.crumb
$number = (Invoke-RestMethod -Uri "$jenkins/job/ledgerpay/api/json?tree=nextBuildNumber" -Headers $headers -WebSession $session).nextBuildNumber

# A job that has never run does not know its parameters yet, so the first start has none.
try {
    Invoke-WebRequest -Method Post -Uri "$jenkins/job/ledgerpay/buildWithParameters?DEPLOY=$deploy" -Headers $headers -WebSession $session -UseBasicParsing | Out-Null
} catch {
    try {
        Invoke-WebRequest -Method Post -Uri "$jenkins/job/ledgerpay/build" -Headers $headers -WebSession $session -UseBasicParsing | Out-Null
    } catch {
        Write-Host "Jenkins refused to start the build: $($_.Exception.Message)"; exit 1
    }
}
Write-Host "Started build #$number (DEPLOY=$deploy): $jenkins/job/ledgerpay/$number/"

$result = $null
foreach ($i in 1..720) {   # up to 60 minutes
    try {
        $state = Invoke-RestMethod -Uri "$jenkins/job/ledgerpay/$number/api/json?tree=building,result" -Headers $headers -WebSession $session
        if (-not $state.building -and $state.result) { $result = $state.result; break }
    } catch { }   # the build may still be in the queue
    Start-Sleep -Seconds 5
}

Write-Host ''
Write-Host 'Stages:'
$run = Invoke-RestMethod -Uri "$jenkins/job/ledgerpay/$number/wfapi/describe" -Headers $headers -WebSession $session
foreach ($stage in $run.stages) {
    Write-Host ('  {0,-26} {1,-12} {2,4} s' -f $stage.name, $stage.status, [int]($stage.durationMillis / 1000))
}
try {
    $tests = Invoke-RestMethod -Uri "$jenkins/job/ledgerpay/$number/testReport/api/json?tree=passCount,failCount,skipCount" -Headers $headers -WebSession $session
    Write-Host ''
    Write-Host "Tests:  passed $($tests.passCount), failed $($tests.failCount), skipped $($tests.skipCount)"
} catch { }
Write-Host "Result: $result"
if ($result -ne 'SUCCESS') { exit 1 }
