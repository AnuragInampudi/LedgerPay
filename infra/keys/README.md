# Dev RSA keys for JWT signing

auth-service signs JWTs with an **RSA private key** (RS256). Every other service verifies
tokens with the matching **public key**, which auth-service publishes as a JWKS document.

The key files are **never committed** (`infra/keys/*.pem` is in `.gitignore`). Each developer
generates their own pair:

```bash
./infra/keys/generate-dev-keys.sh        # Git Bash / WSL / Linux / macOS
```
```powershell
.\infra\keys\generate-dev-keys.ps1       # Windows PowerShell
```

Result:

| File | Format | Used by |
|---|---|---|
| `infra/keys/private.pem` | PKCS#8, 2048-bit RSA | auth-service only |
| `infra/keys/public.pem`  | X.509 SubjectPublicKeyInfo | auth-service (to build the JWKS) |

Both scripts refuse to overwrite existing keys; pass `--force` / `-Force` to rotate them.
Both need `openssl` (it ships with Git for Windows).

In Kubernetes (Phase 11) the private key is mounted from a `Secret` instead.
