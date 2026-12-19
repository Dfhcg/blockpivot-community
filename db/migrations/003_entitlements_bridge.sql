-- 003: bridge table that lets the PHP storefront (www/) publish an account's
-- purchased tier to the Java platform.
--
-- The storefront owns the money flow: orders and card redemptions land in MySQL
-- (www/sql/schema.sql `entitlements`). The platform never writes there; it reads
-- the resulting entitlement and maps the tier code onto the platform's own
-- capability set. The platform-side `subscriptions` table remains the authority
-- for what a site may do; this row only says which tier the account paid for.
--
-- The storefront writes with its own MySQL user, which must have SELECT-only
-- rights on this table from the platform's perspective: the platform account
-- gets SELECT here and nothing else, so a storefront compromise cannot erase
-- platform-side entitlement history (the storefront can only publish, and the
-- row content is validated on read).

CREATE TABLE IF NOT EXISTS storefront_entitlements (
  account_email text PRIMARY KEY,
  tier_code text NOT NULL CHECK (tier_code IN ('free','pro','business')),
  expires_at timestamptz NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- How a storefront row turns into platform capabilities. Kept as a comment on
-- purpose: capabilities are a platform-side decision, so the mapping lives in
-- JdbcStorefrontEntitlementReader, and this table only carries what the
-- storefront is allowed to say (tier code + expiry, nothing else).
