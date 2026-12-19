-- 002: the horizon of the read_only state.
--
-- 001 gave subscriptions a grace_until but no way to state when read_only ends. The state machine and
-- the operator read route both need it: SubscriptionStateMachine.Subscription refuses to be constructed
-- with state=READ_ONLY and a null horizon, because "read-only until sometime" cannot be compared against
-- now() and would have to be guessed at rendering time. Guessing would invent an entitlement horizon,
-- which is exactly what the deployment guide promises never happens.
--
-- The column is nullable because only one status needs it. The check keeps a row from claiming
-- read_only without stating an end; without it the read route would answer "this site is read-only"
-- and no code could say for how long.

ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS read_only_until timestamptz NULL;

-- PostgreSQL has no ADD CONSTRAINT IF NOT EXISTS, so guard each one. Running this migration twice is
-- harmless; a migration runner may or may not be transactional here.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'subscriptions_read_only_requires_horizon'
    ) THEN
        ALTER TABLE subscriptions ADD CONSTRAINT subscriptions_read_only_requires_horizon
            CHECK (status <> 'read_only' OR read_only_until IS NOT NULL);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'subscriptions_read_only_after_expiry'
    ) THEN
        ALTER TABLE subscriptions ADD CONSTRAINT subscriptions_read_only_after_expiry
            CHECK (read_only_until IS NULL OR read_only_until >= expires_at);
    END IF;
END
$$;

-- Existing rows: none can be status='read_only' today, because until this migration a row in that state
-- had nowhere to record its horizon and no writer produced one. If an operator has hand-written such a
-- row, the first constraint above will reject this migration - deliberately. Filling the horizon with
-- now() + interval '30 days' would fabricate an entitlement date; the operator has to decide it.
