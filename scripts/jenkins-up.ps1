# Builds and starts the local Jenkins and the image registry (ci\jenkins).
#   Jenkins:  http://localhost:8090   user "admin", password in ci\jenkins\.env
#   Registry: localhost:5001
# Optional argument: the branch the pipeline job builds (default: main).
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..\ci\jenkins')
try {
    if (-not (Test-Path .env)) {
        # A random password, generated here and stored only in the gitignored .env file.
        $bytes = New-Object byte[] 48
        [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
        $password = (([Convert]::ToBase64String($bytes)) -replace '[^A-Za-z0-9]', '').Substring(0, 24)
        $lines = "JENKINS_ADMIN_PASSWORD=$password",
                 'LEDGERPAY_REPO_URL=https://github.com/anurag-gr/ledgerpay.git',
                 'LEDGERPAY_BRANCH=main'
        # ASCII without a byte-order mark: Docker Compose reads the first key name literally
        [IO.File]::WriteAllLines((Join-Path (Get-Location) '.env'), $lines, (New-Object Text.ASCIIEncoding))
        Write-Host 'Created ci\jenkins\.env with a generated admin password.'
    }

    if ($args.Count -gt 0) { $env:LEDGERPAY_BRANCH = $args[0] }

    docker compose -f docker-compose.jenkins.yml up -d --build
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host 'Waiting for Jenkins'
    foreach ($i in 1..60) {
        $code = 0
        try { $code = [int](Invoke-WebRequest -Uri 'http://localhost:8090/login' -UseBasicParsing -TimeoutSec 10).StatusCode } catch { $code = 0 }
        if ($code -eq 200) {
            Write-Host 'Jenkins is up: http://localhost:8090  (user admin, password: JENKINS_ADMIN_PASSWORD in ci\jenkins\.env)'
            exit 0
        }
        Start-Sleep -Seconds 5
    }
    Write-Host 'Jenkins did not answer in time. Look at: docker logs ledgerpay-jenkins'
    exit 1
} finally {
    Pop-Location
}
