-- Credits are kept verbatim. Only the existing diamond balance is retained;
-- stone/iron/gold/netherite (and any other legacy resources) are discarded.
-- Refuse malformed diamond balances rather than silently rounding or losing them.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM player_progress
        WHERE resources ? 'diamond' AND resources->'diamond' <> 'null'::jsonb
          AND jsonb_typeof(resources->'diamond') <> 'number'
    ) THEN
        RAISE EXCEPTION 'Cannot migrate a non-numeric diamond balance';
    END IF;
    IF EXISTS (
        SELECT 1 FROM player_progress
        WHERE resources->'diamond' <> 'null'::jsonb
          AND ((resources->>'diamond')::numeric < 0
            OR (resources->>'diamond')::numeric > 9223372036854775807
            OR (resources->>'diamond')::numeric <> trunc((resources->>'diamond')::numeric))
    ) THEN
        RAISE EXCEPTION 'Cannot migrate an invalid diamond balance';
    END IF;
END $$;

ALTER TABLE player_progress ADD COLUMN diamonds BIGINT NOT NULL DEFAULT 0;
UPDATE player_progress SET diamonds = COALESCE((resources->>'diamond')::numeric::bigint, 0);
ALTER TABLE player_progress
    ADD CONSTRAINT chk_progress_credits CHECK (credits >= 0),
    ADD CONSTRAINT chk_progress_diamonds CHECK (diamonds >= 0);

ALTER TABLE ledger
    ADD COLUMN diamond_amount BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN diamonds_balance_after BIGINT;
UPDATE ledger SET diamond_amount = resource_amount WHERE resource_code = 'diamond';
ALTER TABLE ledger ADD CONSTRAINT chk_ledger_diamonds_balance
    CHECK (diamonds_balance_after IS NULL OR diamonds_balance_after >= 0);
-- Keep audit entries, including zero-value legacy entries, but remove their
-- obsolete material data. Old diamond balances-after were not recorded: keep NULL.
ALTER TABLE ledger DROP COLUMN resource_code, DROP COLUMN resource_amount;

ALTER TABLE block_types ADD COLUMN reward_diamonds BIGINT NOT NULL DEFAULT 0;
UPDATE block_types SET reward_diamonds = reward_amount WHERE reward_resource = 'diamond';
ALTER TABLE block_types ADD CONSTRAINT chk_block_reward_diamonds CHECK (reward_diamonds >= 0);
ALTER TABLE block_types DROP COLUMN reward_resource, DROP COLUMN reward_amount;

ALTER TABLE current_leaderboard ADD COLUMN diamonds BIGINT NOT NULL DEFAULT 0;
UPDATE current_leaderboard c SET diamonds = p.diamonds
    FROM player_progress p WHERE c.user_id = p.user_id;
ALTER TABLE current_leaderboard DROP COLUMN total_resources_value;
-- Historical snapshots cannot reliably recover diamond counts from a weighted
-- aggregate of several materials. Preserve historic scores, use zero for that field.
ALTER TABLE leaderboard_snapshots ADD COLUMN diamonds BIGINT NOT NULL DEFAULT 0;
ALTER TABLE leaderboard_snapshots DROP COLUMN total_resources_value;

-- Adapt stored idempotent responses, not just live DTOs. This is a shape
-- migration only: no old request is executed and no currency is granted again.
CREATE FUNCTION currency_payload_v18(payload jsonb) RETURNS jsonb
LANGUAGE plpgsql AS $$
DECLARE
    result jsonb;
BEGIN
    IF jsonb_typeof(payload) = 'array' THEN
        SELECT COALESCE(jsonb_agg(currency_payload_v18(item) ORDER BY ordinal), '[]'::jsonb)
          INTO result FROM jsonb_array_elements(payload) WITH ORDINALITY AS a(item, ordinal);
        RETURN result;
    ELSIF jsonb_typeof(payload) <> 'object' OR payload IS NULL THEN
        RETURN payload;
    END IF;
    SELECT COALESCE(jsonb_object_agg(k, currency_payload_v18(v)), '{}'::jsonb)
      INTO result FROM jsonb_each(payload) AS o(k, v);
    IF payload ? 'resources' THEN
        result := (result - 'resources') || jsonb_build_object(
            'diamonds', COALESCE(payload->'diamonds', payload#>'{resources,diamond}', '0'::jsonb));
    END IF;
    IF payload ? 'grantedResources' THEN
        result := (result - 'grantedResources') || jsonb_build_object(
            'grantedDiamonds', COALESCE(payload->'grantedDiamonds', payload#>'{grantedResources,diamond}', '0'::jsonb));
    END IF;
    IF payload ? 'collectedResources' THEN
        result := (result - 'collectedResources') || jsonb_build_object(
            'collectedDiamonds', COALESCE(payload#>'{collectedResources,diamond}', '0'::jsonb));
    END IF;
    IF payload ? 'offlineRewards' THEN
        result := (result - 'offlineRewards') || jsonb_build_object(
            'offlineDiamonds', COALESCE(payload#>'{offlineRewards,diamond}', '0'::jsonb));
    END IF;
    RETURN result;
END $$;

UPDATE processed_click_batches SET response_json = currency_payload_v18(response_json);
UPDATE purchases SET response_json = currency_payload_v18(response_json);
UPDATE daily_reward_claims SET
    reward_json = jsonb_build_object(
        'credits', COALESCE(reward_json->'credits', '0'::jsonb),
        'diamonds', COALESCE(reward_json->'diamonds', reward_json->'diamond', '0'::jsonb)),
    response_json = (currency_payload_v18(response_json) - 'diamonds') || jsonb_build_object(
        'grantedCredits', COALESCE(response_json->'grantedCredits', '0'::jsonb),
        'grantedDiamonds', COALESCE(response_json->'grantedDiamonds',
                                  response_json#>'{grantedResources,diamond}', '0'::jsonb),
        -- Very old responses never included the credit balance. Do not invent it:
        -- clients must reread /economy/balance when replaying such a response.
        'balance', COALESCE(currency_payload_v18(response_json->'balance'), 'null'::jsonb));
DROP FUNCTION currency_payload_v18(jsonb);
ALTER TABLE player_progress DROP COLUMN resources;
