# Full build: compile, unit tests, coverage gate. Add -Pit to also run integration tests.
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
& .\mvnw.cmd -B -ntp verify @args
$code = $LASTEXITCODE; Pop-Location; exit $code
