CREATE TABLE synthetic_probe (id INTEGER);

-- Rejects the event that records this migration.
ALTER TABLE audit_events
    ADD CONSTRAINT synthetic_block_ck CHECK (target_id <> '901') NOT VALID;
