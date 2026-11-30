# ADR-0006: Authenticate with RS256 JWTs, verified through a JWKS endpoint

- **Status:** Accepted
- **Date:** 2026-11-29
- **Phase:** 3 (spec §3.3 decision 9)

## Context

Six services must know who is calling and what they may do, on every request, without sharing a
session store and without calling auth-service each time. Service-to-service calls
(payment-service → account-service) need to be authenticated as well.

## Decision

1. **auth-service issues JSON Web Tokens signed with RS256** (RSA + SHA-256). It alone holds the
   private key, loaded from a PEM file whose path comes from configuration.
2. **The public key is published as a JWKS document** at `GET /.well-known/jwks.json`. Every other
   service is an OAuth2 *resource server* that downloads this key and verifies tokens locally.
3. **User access tokens** live 15 minutes and carry `sub` (user's public ID), `email`, `roles`,
   `iss=ledgerpay-auth`, `aud=ledgerpay`, `iat`, `exp`, `jti`.
4. **Service tokens** are obtained with `POST /api/v1/auth/service-token` using HTTP Basic client
   credentials (BCrypt-hashed in `SERVICE_CLIENTS`). They live 5 minutes and carry
   `scope=internal` and no roles.
5. A verifier accepts a token only if signature, expiry, issuer and audience all check out.
6. `roles` map to `ROLE_*` authorities and `scope` to `SCOPE_*` through one converter in `platform-common`.
7. Each token header carries a `kid` (the key's thumbprint), which keeps key rotation possible.

## Alternatives considered

| Option | Why not |
|---|---|
| HS256 (one shared secret) | Simpler and faster, but every service that can *verify* a token can also *forge* one. One compromised service compromises all. |
| Server-side sessions (cookie + session store) | Easy revocation, but needs a shared store (Redis is deliberately not in this project) and a lookup on every request; awkward for service-to-service calls. |
| Opaque tokens + introspection endpoint | Instant revocation, but auth-service becomes a dependency of every request and a single point of failure. |
| Spring Authorization Server (full OAuth2 / OIDC) | The production-grade choice, with refresh tokens and standard flows. It is a large framework; hand-issuing tokens shows the mechanics an interviewer asks about. Listed as future work. |
| Refresh tokens | Not in the spec. Without them a user logs in again after 15 minutes — acceptable for a demo, not for a product. |

## Consequences

- **Good:** no shared secret; verification is local and fast; auth-service can be down and
  already-issued tokens still work; services stay stateless.
- **Bad:** a JWT cannot be revoked before it expires. A disabled or locked user keeps access for
  up to 15 minutes. Mitigation today is the short lifetime; a deny-list or token versioning would be needed for more.
- **Bad:** the payload is readable by anyone holding the token. It contains the e-mail address;
  nothing more sensitive may ever be added.
- **Bad:** key rotation is possible (`kid`) but not implemented: there is one key, and replacing
  it invalidates all tokens at once.
- **Bad:** the private key is a file on disk. In Kubernetes it is a `Secret` mounted only into
  auth-service; a real system would use an HSM or a cloud KMS.
- **Known limitation:** the login lockout counts failures *after* the password check, without a
  lock. Many simultaneous guesses can each be checked before the fifth failure is recorded.
  Rate limiting at the gateway is the proper defence.
