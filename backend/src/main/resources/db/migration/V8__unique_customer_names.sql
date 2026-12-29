-- Customer names are unique regardless of case. customers_name_ck already keeps
-- stored names trimmed. The index cannot be built over existing duplicates, so
-- this migration fails on them and changes nothing; resolve them by hand.
CREATE UNIQUE INDEX customers_name_uq
    ON customers (lower(name));
