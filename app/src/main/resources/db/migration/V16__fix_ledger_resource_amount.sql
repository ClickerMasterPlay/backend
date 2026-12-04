-- ledger.amount must be the CREDITS delta of the operation so that
-- SUM(amount) reconstructs the credit balance (V9 already relies on this).
-- Resource accruals used to store the resource quantity in amount, corrupting
-- credit reconstruction. Resource quantity lives in resource_amount only.
UPDATE ledger
SET amount = 0
WHERE resource_code IS NOT NULL
  AND amount <> 0;

-- Resource rows are always written separately from credit rows, so a row with
-- a resource must not carry a credit amount.
ALTER TABLE ledger
    ADD CONSTRAINT chk_ledger_resource_amount_zero
    CHECK (resource_code IS NULL OR amount = 0);
