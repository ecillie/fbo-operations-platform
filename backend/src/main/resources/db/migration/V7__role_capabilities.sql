-- What each role may do. The reference seed owns the rows of the seeded roles.
CREATE TABLE role_capabilities (
    role_name VARCHAR(120) NOT NULL,
    capability TEXT NOT NULL,
    CONSTRAINT role_capabilities_pk
        PRIMARY KEY (role_name, capability),
    CONSTRAINT role_capabilities_role_fk
        FOREIGN KEY (role_name)
        REFERENCES roles (name)
        ON DELETE RESTRICT,
    CONSTRAINT role_capabilities_capability_ck
        CHECK (capability = btrim(capability) AND capability <> '')
);

-- Grants change only by migration. The V3 default privileges grant writes on
-- every new table.
DO $$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON TABLE public.role_capabilities FROM %I',
        '${applicationRole}');
END;
$$;
