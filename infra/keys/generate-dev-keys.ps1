# Generates a DEV-ONLY RSA key pair for JWT signing (RS256). See README.md in this folder.
param([switch]$Force)

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

if ((Test-Path private.pem) -and -not $Force) {
    Write-Host "private.pem already exists - nothing done. Use -Force to replace it."
    exit 1
}

# openssl is not part of Windows, but Git for Windows ships one.
$openssl = Get-Command openssl -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source
if (-not $openssl) {
    $gitOpenssl = Join-Path $env:ProgramFiles 'Git\usr\bin\openssl.exe'
    if (Test-Path $gitOpenssl) { $openssl = $gitOpenssl }
}
if (-not $openssl) {
    Write-Host "openssl not found. Install Git for Windows or add openssl to PATH."
    exit 1
}

# genpkey writes the private key in PKCS#8 ("BEGIN PRIVATE KEY"), which Java reads natively.
& $openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out private.pem
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
# Derive the public half from the private key.
& $openssl pkey -in private.pem -pubout -out public.pem
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "Created infra\keys\private.pem and infra\keys\public.pem (both gitignored)."
