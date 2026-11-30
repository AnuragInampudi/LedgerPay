# Runs one service from source with the "local" profile, with the variables of infra\.env in
# its environment (so the secrets never have to be typed or stored anywhere else).
#   .\scripts\run.ps1 config-server
param([Parameter(Mandatory = $true)][string]$Module)

$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')

if (-not (Test-Path infra\.env)) {
    Write-Host "infra\.env is missing. Copy infra\.env.example to infra\.env and set the passwords."
    Pop-Location; exit 1
}

# Set each KEY=value line as an environment variable of THIS process only; mvnw inherits them.
Get-Content infra\.env | Where-Object { $_ -match '^(\w+)=(.*)$' } | ForEach-Object {
    [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
}

& .\mvnw.cmd -ntp -pl $Module spring-boot:run "-Dspring-boot.run.profiles=local"
$code = $LASTEXITCODE; Pop-Location; exit $code
