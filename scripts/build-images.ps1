# Builds the jars, then the Docker image of every LedgerPay service.
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')

# Tests are skipped here on purpose: this script only packages. Run scripts\build.ps1 to verify.
& .\mvnw.cmd -B -ntp -DskipTests package
if ($LASTEXITCODE -ne 0) { $code = $LASTEXITCODE; Pop-Location; exit $code }

# All profiles are named so that Compose sees every service; only services with a "build:" section are built.
docker compose -f infra/docker-compose.yml --profile infra --profile platform --profile apps build
$code = $LASTEXITCODE; Pop-Location; exit $code
