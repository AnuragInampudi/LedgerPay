# Follows container logs. No argument = everything.   Example: .\scripts\logs.ps1 oracle
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..\infra')
docker compose --profile infra --profile platform --profile apps logs -f --tail 200 @args
$code = $LASTEXITCODE; Pop-Location; exit $code
