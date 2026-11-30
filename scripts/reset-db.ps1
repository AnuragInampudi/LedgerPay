# DESTRUCTIVE: deletes the Oracle data volume, so the next start re-creates all five schemas
# empty. Use it when you want a clean database or changed a password in infra\.env.
param([switch]$Yes)

$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..\infra')

if (-not $Yes) {
    $answer = Read-Host "Delete ALL LedgerPay database data? Type 'yes' to continue"
    if ($answer -ne 'yes') { Write-Host 'Cancelled.'; Pop-Location; exit 1 }
}

docker compose --profile infra rm --stop --force oracle
docker volume rm ledgerpay_oracle-data
docker compose --profile infra up -d oracle
Write-Host 'Oracle is starting with an empty volume. Run scripts\verify-infra.ps1 to wait for it.'
Pop-Location
