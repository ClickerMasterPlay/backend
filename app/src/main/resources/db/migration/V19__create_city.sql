-- City persistence only. Existing players start with no buildings;
-- this migration never spends currency, grants tools or starts production.
CREATE TABLE city_buildings (
    user_id UUID NOT NULL,
    building_code VARCHAR(32) NOT NULL,
    built_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_collected_at TIMESTAMPTZ,

    PRIMARY KEY (user_id, building_code),
    CONSTRAINT fk_city_buildings_user
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT chk_city_buildings_code CHECK (building_code IN (
        'gray_house', 'blue_house', 'tavern', 'forge', 'chapel', 'mill', 'castle'
    )),
    CONSTRAINT chk_city_buildings_cursor CHECK (
        (building_code IN ('gray_house', 'blue_house', 'tavern', 'mill')
            AND last_collected_at IS NOT NULL AND last_collected_at >= built_at)
        OR
        (building_code IN ('forge', 'chapel', 'castle') AND last_collected_at IS NULL)
    )
);

CREATE TABLE city_build_requests (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    idempotency_key UUID NOT NULL,
    building_code VARCHAR(32) NOT NULL,
    credits_cost BIGINT NOT NULL,
    diamonds_cost BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PROCESSING',
    response_json JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT fk_city_build_requests_user
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT uq_city_build_requests_idempotency UNIQUE (idempotency_key),
    CONSTRAINT chk_city_build_requests_code CHECK (building_code IN (
        'gray_house', 'blue_house', 'tavern', 'forge', 'chapel', 'mill', 'castle'
    )),
    CONSTRAINT chk_city_build_requests_cost
        CHECK (credits_cost >= 0 AND diamonds_cost >= 0),
    -- Reserve a key with INSERT ... ON CONFLICT DO NOTHING, then complete
    -- inside the same transaction. Failed transactions leave no reservation.
    CONSTRAINT chk_city_build_requests_response CHECK (
        (status = 'PROCESSING' AND response_json IS NULL)
        OR
        (status = 'COMPLETED' AND response_json IS NOT NULL
            AND jsonb_typeof(response_json) = 'object')
    )
);

CREATE INDEX idx_city_build_requests_user_created_at
    ON city_build_requests (user_id, created_at DESC);

ALTER TABLE ledger ADD COLUMN city_operation_id UUID;
-- A logical audit correlation ID, intentionally not a purchase FK:
-- build uses city_build_requests.id; collection uses a fresh operation UUID.
-- It remains in the audit even if a stored idempotent response is pruned.
CREATE INDEX idx_ledger_city_operation
    ON ledger (city_operation_id) WHERE city_operation_id IS NOT NULL;

ALTER TABLE ledger DROP CONSTRAINT chk_ledger_operation_type;
ALTER TABLE ledger ADD CONSTRAINT chk_ledger_operation_type CHECK (
    operation_type IN (
        'PURCHASE', 'CLICK_REWARD', 'OFFLINE_REWARD', 'DEPOSIT',
        'CHALLENGE_REWARD', 'DAILY_REWARD', 'CITY_BUILD', 'CITY_INCOME'
    )
);
ALTER TABLE ledger ADD CONSTRAINT chk_ledger_city_operation CHECK (
    (operation_type IN ('CITY_BUILD', 'CITY_INCOME')
        AND city_operation_id IS NOT NULL AND purchase_id IS NULL)
    OR
    (operation_type NOT IN ('CITY_BUILD', 'CITY_INCOME') AND city_operation_id IS NULL)
);

-- Definition only: no inventory item is granted and no shop product is added.
INSERT INTO tools (code, name, power_multiplier)
VALUES ('city_pickaxe', 'City Pickaxe', 2.0);
