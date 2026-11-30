#!/usr/bin/env bash
# Generates a DEV-ONLY RSA key pair for JWT signing (RS256). See README.md in this folder.
set -euo pipefail

cd "$(dirname "$0")"

if [[ -f private.pem && "${1:-}" != "--force" ]]; then
  echo "private.pem already exists - nothing done. Use --force to replace it." >&2
  exit 1
fi

command -v openssl >/dev/null || { echo "openssl not found on PATH" >&2; exit 1; }

# genpkey writes the private key in PKCS#8 ("BEGIN PRIVATE KEY"), which Java reads natively.
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out private.pem
# Derive the public half from the private key.
openssl pkey -in private.pem -pubout -out public.pem
chmod 600 private.pem

echo "Created infra/keys/private.pem and infra/keys/public.pem (both gitignored)."
