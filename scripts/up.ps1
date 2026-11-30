# Starts Compose profiles. Default: infra.   Example: .\scripts\up.ps1 infra platform apps
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..\infra')

if (-not (Test-Path .env)) {
    Write-Host "infra\.env is missing. Copy infra\.env.example to infra\.env and set the passwords."
    Pop-Location; exit 1
}

$profiles = if ($args.Count -gt 0) { $args } else { @('infra') }
$profileArgs = foreach ($p in $profiles) { '--profile'; $p }
docker compose @profileArgs up -d
$code = $LASTEXITCODE; Pop-Location; exit $code
