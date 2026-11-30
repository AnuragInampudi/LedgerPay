# Stops and removes all LedgerPay containers. Data volumes are kept (see reset-db.ps1).
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..\infra')
docker compose --profile infra --profile platform --profile apps down
$code = $LASTEXITCODE; Pop-Location; exit $code
