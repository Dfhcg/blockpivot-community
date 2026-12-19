# Phase 8 deployment: BlockPivot platform (reverse-proxy terminated TLS)

This is a deployment sketch, not a verified production runbook. Nothing in this document has been
executed on a real host; no TLS handshake, backup restore, or failover drill has been performed.

## Topology

- Caddy terminates TLS for the public site and reverse-proxies to the platform HTTP listener.
- The platform listener must bind loopback (`127.0.0.1`) or a private interface only; the current
  platform API has no native TLS listener, so the proxy-to-upstream hop must be protected (same
  host loopback or private network with host firewall rules). Never expose the platform port to
  the internet.
- The daemon keeps its own TLS listener (PKCS#12 keystore) and is reachable only from the site
  backend, never from the browser.
- PostgreSQL listens on loopback/private network, requires password or peer auth, and is reachable
  only from the platform process.

## Platform process startup

`com.blockpivot.platform.PlatformMain` is the composition root. It reads configuration from the
environment only, has no secret-bearing defaults, and refuses to start rather than booting into a
half-configured state. Note that `gradle run` starts the **daemon** (`mainClass` is
`DaemonMain`); the platform is started explicitly:

```
java -cp build/libs/... com.blockpivot.platform.PlatformMain
```

| Variable | Required | Default | Rule |
| --- | --- | --- | --- |
| `BP_DB_URL` | yes | - | must start with `jdbc:` |
| `BP_DB_USER` | yes | - | - |
| `BP_DB_PASSWORD` | yes | - | blank is treated as missing |
| `BP_BIND` | no | `127.0.0.1` | non-loopback refused unless `BP_ALLOW_NON_LOOPBACK=true` |
| `BP_PORT` | no | `8080` | 1..65535 |
| `BP_SESSION_KEY_ID` | yes | - | `[A-Za-z0-9._-]{1,64}` |
| `BP_SESSION_SECRET_HEX` | yes | - | even-length hex, >= 32 bytes |
| `BP_RESPONSE_SIGNING_SECRET_HEX` | yes | - | even-length hex, >= 32 bytes |
| `BP_SESSION_TTL_SECONDS` | no | `900` | 1..900, matching the contract cap |
| `BP_SECRET_PROVIDER` | yes | - | `file`, `env`, or `kms` (see below) |
| `BP_SECRET_DIR` | for `file` | - | must be an existing readable directory |
| `BP_ALLOW_ENV_SECRETS` | for `env` | `false` | dev-only escape hatch |
| `BP_RATE_LIMIT` / `BP_RATE_WINDOW_SECONDS` | no | `120` / `60` | - |
| `BP_LOGIN_MAX_FAILURES` / `BP_LOGIN_WINDOW_SECONDS` | no | `5` / `900` | - |
| `BP_DRY_RUN` | no | `false` | validate config and exit 0 without binding or connecting |

Site HMAC secrets are **not** in the database, per the contract, so the provider must be named:

- `file` - one `<keyId>.hex` file per key id inside `BP_SECRET_DIR`. A missing directory is a startup
  failure, not a stream of silent authentication rejections.
- `env` - reads `BP_SITE_SECRET_<KEYID>`. Development only and gated behind `BP_ALLOW_ENV_SECRETS=true`,
  because environment blocks leak into child processes, crash dumps, and `/proc/<pid>/environ`.
- `kms` - accepted as a name so a deployment can declare its intent, but this build contains no KMS
  client, so starting with it fails with an explicit message instead of pretending to work.

Run `BP_DRY_RUN=true` as a pre-deploy check: it exercises every rule above and prints the resolved
plan with the secrets redacted. Rejected configurations exit with status 2.

**What dry run does not prove:** it never calls `api.start()`, so real listening, request handling, and
database connectivity remain unverified here. `DriverManagerDataSource` is a pool-less
`DriverManager` shim; a production deployment should replace it with a pooled, KMS-backed
`DataSource` (see the credential limitation documented on that class).

## Caddy example (original, minimal)

Replace hostnames, ports, and certificate policy before use. The example uses automatic TLS with
a public hostname; for internal use configure an internal CA instead.

```caddyfile
# Global options: disable admin API exposure, log to file with rotation handled by the host.
{
    admin off
}

platform.example.invalid {
    encode zstd gzip
    header {
        Strict-Transport-Security "max-age=31536000; includeSubDomains"
        X-Content-Type-Options "nosniff"
        Referrer-Policy "no-referrer"
        -Server
    }
    reverse_proxy 127.0.0.1:8080 {
        header_up X-Forwarded-Proto https
        header_up X-Forwarded-Host {host}
    }
}
```

Notes:
- Do not append, rewrite, or normalize paths in the proxy; request signatures cover the canonical
  path and query. Any rewrite breaks verification.
- The current platform verifies HMAC headers or Bearer tokens; the proxy must not inject or strip
  `Authorization`, `X-BP-*` headers, or duplicate query keys.
- Request body size limits and per-IP rate limits must be enforced at the proxy as defense in
  depth; the app also limits body size, but proxy limits protect the app from trivial floods.

## Secret handling

- Provide secrets via a secret manager or environment variables injected at process start, never
  via command-line flags (visible in process listings) and never in the repository.
- Daemon: `BP_DAEMON_API_KEY`, `BP_DAEMON_API_KEY_SALT_HEX`, `BP_DAEMON_ADMIN_PROOF`,
  `BP_DAEMON_APPROVAL_SECRET_HEX`, `BP_DAEMON_TLS_KEYSTORE`,
  `BP_DAEMON_TLS_KEYSTORE_PASSWORD`. Restrict the keystore file to the service account.
- Platform: database credentials, HMAC request/response signing keys, session signing key, and
  projection cache key (256-bit) are not yet wired in this repository; provisioning is pending.
- Rotate by deploying a new key alongside the old one where the code supports dual keys; most
  current components support only a single key, so rotation requires a maintenance window.

## Backup and restore sketch (not rehearsed)

1. Back up PostgreSQL with `pg_dump --format=custom --no-owner` to an encrypted, access-controlled
   destination; keep at least one copy off-host.
2. Back up platform configuration and secret references separately; never store secrets in the
   database backup.
3. Restore into a fresh database with a matching schema version; the migration draft has no
   version table, so verify the schema manually until a migration runner exists.
4. After restore, verify integrity: counts of accounts/cards/redemptions/subscriptions, audit log
   continuity, and that revoked grants remain revoked (no resurrection of expired rows).
5. Site projection caches are encrypted with a site-local key and are not part of platform
   backup; if lost, the site re-syncs from the platform. Never restore a cache from before a
   revocation.

## Logging and monitoring

- Logs must not contain card plaintext, session tokens, API keys, HMAC secrets, or request bodies.
- Alert on: repeated 401/403, rate-limit denials, failed audit writes (the current audit hook
  swallows failures), projection signature failures, clock rollback verdicts, and cache load
  failures.
- Audit sink: current `JdbcAuditSink` is insert-only with application-level separation; database
  roles should grant only INSERT/SELECT to the application on `audit_events`.

## Threat model summary

- Assumed: TLS terminates at a trusted proxy; platform and daemon hosts are not compromised;
  PostgreSQL is only reachable from trusted networks; site service accounts and secrets are not
  shared across sites.
- In scope: network attackers, malicious site clients, replayed/forged requests, cache tampering,
  clock manipulation, privilege escalation via cross-site identifiers.
- Out of scope (not yet verified): compromised proxy, compromised platform process, database
  administrator errors, brute-force DoS beyond proxy limits, supply-chain compromise.

A per-control review, the findings it produced, and the explicit list of what remains unverified
live in [`docs/threat-model.md`](../docs/threat-model.md). Two items there need attention before
any real deployment: `PasswordHasher` is PBKDF2-HMAC-SHA256 while the contract targets bcrypt cost=12,
and the platform response-signing key is a single global symmetric key (F1's missing verifying
consumer is closed - `com.blockpivot.site.PlatformClient` verifies `X-BP-Response-Signature` on every
response and rejects mismatches - and F6 is closed, so session-authenticated routes sign as well, but
**only when the caller sends a canonical `X-BP-Nonce` header**: a client that omits it gets an unsigned
response by design and must not treat signing as automatic. Per-site key derivation is still not
implemented, and no code validates TLS certificates as the contract's alternative trust anchor asks.
`GET /v1/site/audit` reads the persisted `audit_events` table in this build (`JdbcAuditReader`); an empty
`entries` array means the site has no recorded events, and a 500 means the table could not be read - the
route never turns a storage failure into an empty page. `GET /v1/site/subscription` reads the persisted subscription **of the account the site is bound to**
(`JdbcSubscriptionReader`); a site whose binding has no account yet, or no subscription row for that
account, answers 404. A row that contradicts the state machine - `read_only` without a
`read_only_until` horizon, `grace` without `grace_until`, a missing version - answers 500 and logs
`BLOCKPIVOT_SUBSCRIPTION_ROW_INVALID` instead of pretending the subscription does not exist. The
`read_only_until` column arrives in migration `002`; nothing in this build writes it yet, so an operator
has to set it when they move a row to `read_only` by hand.
The machine projection carries the same horizon: its body is document version 2 with a
`subscription.readOnlyUntil` field, present (possibly `null`) for every row, so a cached version-1 body
differs by ETag exactly once after this build - the site stores and verifies the bytes it was served and
never parses them, so no client change is needed. The failure directions differ on purpose: a `read_only`
row without a horizon is dropped from the machine projection (a site missing one projection is a safe
degradation) while the operator route turns the same row into a 500 (an operator told "no subscription"
would be misinformed).
One operator caveat stays open (threat model **F9**): the **binding** read paths fold a storage failure
into "no such binding", so a database outage looks like 401s from every site and an empty binding list.
If sites start failing authorisation at once while the audit route still answers normally, suspect the
database before suspecting the bindings.
The out-of-scope
rows above are **assumptions, not controls** - if one breaks there is no code-level defence behind it.

## Site machine endpoints in this build

`POST /v1/site/authorize`, `POST /v1/site/heartbeat` and `POST /v1/site/refresh` are served by the
assembled platform, each under the same site-key HMAC envelope (`X-BP-Key-Id`, `X-BP-Timestamp`,
`X-BP-Nonce`, `X-BP-Signature`, `X-BP-Content-SHA256`). `refresh` needs both the secret provider and
the subscription cursor; `PlatformMain` wires both, so a 503 `INTERNAL_ERROR` on this route means an
operator changed the assembly, not that the site has no subscription. A site with no subscription row
gets `subscription: null` at version 1 - that is a normal, authorised answer.

`refresh` never returns 304. "Nothing changed" is `200` with `notChanged: true`, a freshly issued
validity window and signature, and no `projection` body, because a 304 would leave `valid_until` frozen
and the site would silently fall into read-only fifteen minutes later. Operators checking logs should
therefore expect 200s with an empty content field rather than 304s.

## Binding administration in this build

`POST /v1/site/bindings:create|activate|suspend|revoke` is operator-facing: it authenticates with a
Bearer session and checks a role, never with the site's own HMAC key (a site key proves identity, not
permission, and must not be able to reactivate its own binding). `create` requires a platform
administrator; the other three require a platform administrator or a site administrator of the site
named **in the body**. Every request carries the `version` the operator's screen read, so a stale
"activate" answers 409 instead of overwriting a revoke that happened in the meantime.

| Outcome | Status | Meaning for the operator |
| --- | --- | --- |
| created | 201 | pending row inserted; it now appears in `GET /v1/site/bindings` with `boundAt: null` |
| activated / suspended / revoked | 200 | the row as it is now, including the new `version` |
| already_exists / stale / transition_denied | 409 `CONFLICT` | someone else changed it, or that transition is not allowed from the current status |
| invalid / fingerprint_invalid | 400 `VALIDATION_FAILED` | body rejected before any store call |
| not_found | 404 `NOT_FOUND` | no binding for that site and key id |
| secret_missing | 503 `INTERNAL_ERROR` | the key id has no provisioned secret; activating would only produce silent 401s |

Neither 503 case is a site problem: it also fires when `attachBindingAdmin` was not wired at all. Note
that **no route hands the secret to the site** - `BP_SECRET_DIR/<key_id>.hex` provisioning and the
daemon's own configuration remain a manual deployment step (see the operator checklist above).

## Verification status

No real TLS termination, Caddy config validation, backup restore, failover, secret-manager
injection, or firewall rule test has been run. Treat this file as a checklist for a later
non-build verification phase.
