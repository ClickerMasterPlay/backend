-- Unconstrained NUMERIC retains all finite decimal digits; NUMERIC(p,s)
-- would silently round rewards exceeding its fixed scale.
ALTER TABLE player_progress ALTER COLUMN credits TYPE NUMERIC USING credits::numeric;
ALTER TABLE ledger
    ALTER COLUMN amount TYPE NUMERIC USING amount::numeric,
    ALTER COLUMN balance_after TYPE NUMERIC USING balance_after::numeric;
ALTER TABLE challenge_progress ALTER COLUMN credits_earned TYPE NUMERIC USING credits_earned::numeric;
ALTER TABLE current_leaderboard ALTER COLUMN credits TYPE NUMERIC USING credits::numeric;
ALTER TABLE leaderboard_snapshots ALTER COLUMN credits TYPE NUMERIC USING credits::numeric;

-- Preserve the previous BIGINT ceiling and reject PostgreSQL numeric specials.
ALTER TABLE player_progress ADD CONSTRAINT chk_progress_credits_finite_range
    CHECK (credits >= 0 AND credits <= 9223372036854775807);
ALTER TABLE challenge_progress ADD CONSTRAINT chk_challenge_credits_earned_range
    CHECK (credits_earned >= 0 AND credits_earned <= 9223372036854775807);

-- Do not rewrite stored responses or reissue historical rewards.
-- Integer JSON numbers decode naturally into the new decimal DTOs.
