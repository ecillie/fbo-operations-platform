-- An identity link gives a provider subject a worker. The issuer and subject are the
-- only lookup key; mutable claims are not stored.
CREATE TABLE worker_identities (
    worker_identity_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    worker_id BIGINT NOT NULL,
    issuer VARCHAR(2048) NOT NULL,
    subject VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    disabled_at TIMESTAMPTZ,
    last_authenticated_at TIMESTAMPTZ,
    updated_by_worker_id BIGINT,
    CONSTRAINT worker_identities_issuer_subject_uq
        UNIQUE (issuer, subject),
    CONSTRAINT worker_identities_worker_fk
        FOREIGN KEY (worker_id)
        REFERENCES workers (worker_id)
        ON DELETE RESTRICT,
    CONSTRAINT worker_identities_updated_by_worker_fk
        FOREIGN KEY (updated_by_worker_id)
        REFERENCES workers (worker_id)
        ON DELETE RESTRICT,
    CONSTRAINT worker_identities_issuer_ck
        CHECK (issuer = btrim(issuer) AND issuer <> ''),
    CONSTRAINT worker_identities_subject_ck
        CHECK (subject = btrim(subject) AND subject <> '')
);

CREATE INDEX worker_identities_worker_idx
    ON worker_identities (worker_id);

CREATE TRIGGER worker_identities_set_updated_at
BEFORE UPDATE ON worker_identities
FOR EACH ROW
EXECUTE FUNCTION set_updated_at();

-- Only keyed hashes of the session and CSRF values are stored. issued_at is when the
-- current session value was issued, which rotation moves and created_at does not.
CREATE TABLE application_sessions (
    application_session_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    worker_id BIGINT NOT NULL,
    session_hash VARCHAR(128) NOT NULL,
    csrf_hash VARCHAR(128) NOT NULL,
    issued_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_used_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    absolute_expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    rotation_required BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT application_sessions_session_hash_uq
        UNIQUE (session_hash),
    CONSTRAINT application_sessions_worker_fk
        FOREIGN KEY (worker_id)
        REFERENCES workers (worker_id)
        ON DELETE RESTRICT,
    CONSTRAINT application_sessions_session_hash_ck
        CHECK (session_hash = btrim(session_hash) AND session_hash <> ''),
    CONSTRAINT application_sessions_csrf_hash_ck
        CHECK (csrf_hash = btrim(csrf_hash) AND csrf_hash <> ''),
    CONSTRAINT application_sessions_expiry_order_ck
        CHECK (absolute_expires_at > created_at)
);

CREATE INDEX application_sessions_worker_idx
    ON application_sessions (worker_id);
