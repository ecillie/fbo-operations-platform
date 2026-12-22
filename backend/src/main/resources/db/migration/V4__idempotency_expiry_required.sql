-- An ordinary (non-inventory) idempotency record must have an expiry. The V2
-- check compared expires_at without requiring it, and a NULL comparison does not
-- fail a CHECK, so a NULL expiry was accepted and the record would never expire.
ALTER TABLE idempotency_records
    DROP CONSTRAINT idempotency_records_retention_ck,
    ADD CONSTRAINT idempotency_records_retention_ck
        CHECK (
            (
                fuel_transaction_id IS NULL
                AND expires_at IS NOT NULL
                AND expires_at >= completed_at + INTERVAL '24 hours'
            )
            OR (
                fuel_transaction_id IS NOT NULL
                AND expires_at IS NULL
            )
        );
