-- Append-only security and operational events. actor_worker_id has no foreign key: a
-- denial is recorded in its own transaction, which must not wait on a worker row that
-- the refused command still holds locked.
CREATE TABLE audit_events (
    audit_event_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    category VARCHAR(64) NOT NULL,
    action VARCHAR(64) NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    request_id VARCHAR(128),
    actor_subject VARCHAR(255),
    actor_worker_id BIGINT,
    provider_issuer VARCHAR(2048),
    provider_subject_hash VARCHAR(128),
    target_type VARCHAR(64),
    target_id VARCHAR(200),
    source_network_class VARCHAR(32),
    changed_fields TEXT[] NOT NULL DEFAULT '{}',
    before_values JSONB,
    after_values JSONB,
    reason VARCHAR(500),
    error_code VARCHAR(64),
    CONSTRAINT audit_events_category_format_ck
        CHECK (category ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    CONSTRAINT audit_events_action_format_ck
        CHECK (action ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    CONSTRAINT audit_events_outcome_ck
        CHECK (outcome IN ('success', 'failure', 'denied')),
    CONSTRAINT audit_events_request_id_format_ck
        CHECK (request_id ~ '^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$'),
    CONSTRAINT audit_events_actor_subject_ck
        CHECK (actor_subject = btrim(actor_subject) AND actor_subject <> ''),
    CONSTRAINT audit_events_actor_worker_ck
        CHECK (actor_worker_id > 0),
    CONSTRAINT audit_events_provider_issuer_ck
        CHECK (provider_issuer = btrim(provider_issuer) AND provider_issuer <> ''),
    CONSTRAINT audit_events_provider_subject_hash_ck
        CHECK (provider_subject_hash = btrim(provider_subject_hash) AND provider_subject_hash <> ''),
    CONSTRAINT audit_events_target_type_format_ck
        CHECK (target_type ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    CONSTRAINT audit_events_target_ck
        CHECK (target_id IS NULL OR (target_type IS NOT NULL AND target_id = btrim(target_id) AND target_id <> '')),
    CONSTRAINT audit_events_source_network_class_format_ck
        CHECK (source_network_class ~ '^[A-Z][A-Z0-9_]{0,31}$'),
    CONSTRAINT audit_events_changed_fields_ck
        CHECK (array_position(changed_fields, NULL) IS NULL),
    CONSTRAINT audit_events_before_values_ck
        CHECK (jsonb_typeof(before_values) = 'object'),
    CONSTRAINT audit_events_after_values_ck
        CHECK (jsonb_typeof(after_values) = 'object'),
    CONSTRAINT audit_events_reason_ck
        CHECK (reason = btrim(reason) AND reason <> ''),
    CONSTRAINT audit_events_error_code_format_ck
        CHECK (error_code ~ '^[A-Z0-9_]{1,64}$')
);

CREATE FUNCTION prevent_audit_event_mutation()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'Audit events are append-only';
END;
$$;

-- Statement level, so that TRUNCATE is covered along with UPDATE and DELETE.
CREATE TRIGGER audit_events_append_only
BEFORE UPDATE OR DELETE OR TRUNCATE
ON audit_events
FOR EACH STATEMENT
EXECUTE FUNCTION prevent_audit_event_mutation();

-- The V3 default privileges grant UPDATE and DELETE on every new table.
DO $$
BEGIN
    EXECUTE format('REVOKE UPDATE, DELETE, TRUNCATE ON TABLE public.audit_events FROM %I', '${applicationRole}');
END;
$$;
