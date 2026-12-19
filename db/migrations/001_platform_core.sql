-- Phase 4 PostgreSQL baseline schema (draft; not executed).
-- Application supplies UUIDs. Use a migration runner with schema-version tracking.
CREATE TABLE IF NOT EXISTS accounts (
  id uuid PRIMARY KEY,
  email text NOT NULL CHECK (length(email) BETWEEN 3 AND 320),
  password_hash text NOT NULL CHECK (length(password_hash) BETWEEN 1 AND 512),
  status text NOT NULL CHECK (status IN ('active','locked','closed')),
  email_verified_at timestamptz NULL,
  auth_version bigint NOT NULL DEFAULT 1 CHECK (auth_version > 0),
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS accounts_email_lower_unique ON accounts (lower(email));

CREATE TABLE IF NOT EXISTS tiers (
  id uuid PRIMARY KEY,
  code text NOT NULL UNIQUE CHECK (length(code) BETWEEN 1 AND 64),
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 128),
  capabilities jsonb NOT NULL DEFAULT '[]'::jsonb,
  price_minor bigint NULL CHECK (price_minor IS NULL OR price_minor >= 0),
  currency char(3) NULL,
  active boolean NOT NULL DEFAULT true,
  revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0),
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  CHECK ((price_minor IS NULL) = (currency IS NULL))
);

-- Created before site-owned records so all tenant foreign keys are declared inline.
CREATE TABLE IF NOT EXISTS site_bindings (
  id uuid PRIMARY KEY,
  site_id uuid NOT NULL UNIQUE,
  account_id uuid NULL REFERENCES accounts(id),
  key_id text NOT NULL UNIQUE CHECK (length(key_id) BETWEEN 1 AND 64),
  fingerprint_digest bytea NULL CHECK (fingerprint_digest IS NULL OR octet_length(fingerprint_digest) = 32),
  status text NOT NULL CHECK (status IN ('pending','active','suspended','revoked')),
  last_seen_at timestamptz NULL,
  grace_days integer NOT NULL DEFAULT 3 CHECK (grace_days BETWEEN 0 AND 365),
  version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
  bound_at timestamptz NULL,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS cards (
  id uuid PRIMARY KEY,
  site_id uuid NOT NULL REFERENCES site_bindings(site_id),
  prefix char(4) NOT NULL,
  salt bytea NOT NULL CHECK (octet_length(salt) = 16),
  secret_hash bytea NOT NULL CHECK (octet_length(secret_hash) = 32),
  lookup_digest bytea NOT NULL UNIQUE CHECK (octet_length(lookup_digest) = 32),
  lookup_key_version smallint NOT NULL CHECK (lookup_key_version > 0),
  hash_version smallint NOT NULL CHECK (hash_version > 0),
  tier_id uuid NULL REFERENCES tiers(id),
  duration_seconds bigint NOT NULL CHECK (duration_seconds > 0),
  status text NOT NULL CHECK (status IN ('issued','redeemed','void','expired')),
  expires_at timestamptz NULL,
  issued_by uuid NULL REFERENCES accounts(id),
  redeemed_at timestamptz NULL,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (site_id, prefix, id)
);
CREATE INDEX IF NOT EXISTS cards_site_prefix_status_idx ON cards (site_id, prefix, status);

CREATE TABLE IF NOT EXISTS redemptions (
  id uuid PRIMARY KEY,
  site_id uuid NOT NULL REFERENCES site_bindings(site_id),
  account_id uuid NOT NULL REFERENCES accounts(id),
  card_id uuid NULL REFERENCES cards(id),
  card_lookup_digest bytea NOT NULL CHECK (octet_length(card_lookup_digest) = 32),
  http_idempotency_key text NOT NULL CHECK (length(http_idempotency_key) BETWEEN 1 AND 128),
  request_hash bytea NOT NULL CHECK (octet_length(request_hash) = 32),
  outcome jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (site_id, account_id, card_lookup_digest),
  UNIQUE (site_id, account_id, http_idempotency_key)
);
CREATE UNIQUE INDEX IF NOT EXISTS redemptions_card_id_unique ON redemptions (card_id) WHERE card_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS orders (
  id uuid PRIMARY KEY,
  site_id uuid NOT NULL REFERENCES site_bindings(site_id),
  account_id uuid NOT NULL REFERENCES accounts(id),
  tier_id uuid NOT NULL REFERENCES tiers(id),
  amount_minor bigint NOT NULL CHECK (amount_minor >= 0),
  currency char(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
  status text NOT NULL CHECK (status IN ('created','pending','paid','cancelled','refunded','failed')),
  provider_code text NOT NULL DEFAULT 'manual_placeholder',
  provider_ref text NULL,
  idempotency_key text NOT NULL CHECK (length(idempotency_key) BETWEEN 1 AND 128),
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (site_id, account_id, idempotency_key)
);

CREATE TABLE IF NOT EXISTS subscriptions (
  id uuid PRIMARY KEY,
  site_id uuid NOT NULL REFERENCES site_bindings(site_id),
  account_id uuid NOT NULL REFERENCES accounts(id),
  tier_id uuid NOT NULL REFERENCES tiers(id),
  status text NOT NULL CHECK (status IN ('active','grace','read_only','locked','cancelled')),
  starts_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL,
  grace_until timestamptz NULL,
  version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
  source_order_id uuid NULL REFERENCES orders(id),
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (site_id, account_id), CHECK (expires_at >= starts_at)
);

CREATE TABLE IF NOT EXISTS api_nonces (
  key_id text NOT NULL REFERENCES site_bindings(key_id),
  nonce_digest bytea NOT NULL CHECK (octet_length(nonce_digest) = 32),
  expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (key_id, nonce_digest)
);
CREATE INDEX IF NOT EXISTS api_nonces_expires_idx ON api_nonces (expires_at);

CREATE TABLE IF NOT EXISTS audit_events (
  id uuid PRIMARY KEY,
  actor_id uuid NULL REFERENCES accounts(id),
  site_id uuid NULL REFERENCES site_bindings(site_id),
  action text NOT NULL CHECK (length(action) BETWEEN 1 AND 128),
  subject_type text NULL CHECK (subject_type IS NULL OR length(subject_type) <= 64),
  subject_id text NULL CHECK (subject_id IS NULL OR length(subject_id) <= 128),
  outcome text NOT NULL CHECK (length(outcome) BETWEEN 1 AND 64),
  trace_id text NOT NULL CHECK (length(trace_id) BETWEEN 1 AND 128),
  safe_metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS audit_events_site_created_idx ON audit_events (site_id, created_at);
-- Production DB role must be granted INSERT/SELECT only; do not grant UPDATE/DELETE.

-- Role/grant schema supports scoped RBAC. Authorization policy remains in application code.
CREATE TABLE IF NOT EXISTS account_role_grants (
  id uuid PRIMARY KEY,
  account_id uuid NOT NULL REFERENCES accounts(id),
  role_code text NOT NULL CHECK (role_code IN ('PLATFORM_ADMIN','SITE_ADMIN','SITE_OPERATOR','SITE_VIEWER','SITE_SERVICE')),
  site_id uuid NULL REFERENCES site_bindings(site_id),
  expires_at timestamptz NULL,
  granted_by uuid NULL REFERENCES accounts(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  CHECK ((role_code = 'PLATFORM_ADMIN' AND site_id IS NULL) OR (role_code <> 'PLATFORM_ADMIN' AND site_id IS NOT NULL)),
  UNIQUE (account_id, role_code, site_id)
);
CREATE INDEX IF NOT EXISTS account_role_grants_account_idx ON account_role_grants (account_id, expires_at);

-- One-shot confirmation proofs are not stored; only consumed approval IDs are retained.
CREATE TABLE IF NOT EXISTS approval_uses (
  approval_id uuid PRIMARY KEY,
  expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS approval_uses_expires_idx ON approval_uses (expires_at);
