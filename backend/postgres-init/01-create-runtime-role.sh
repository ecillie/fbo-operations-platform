#!/bin/sh
# Creates the unprivileged login role that the application runs as. Migrations grant it
# access through FBO_APPLICATION_DATABASE_ROLE, so it must exist before they run.
# The Postgres image runs this only on an empty data directory.
set -eu

: "${POSTGRES_USER:?}" "${POSTGRES_DB:?}" "${FBO_DATABASE_USERNAME:?}" "${FBO_DATABASE_PASSWORD:?}"

if [ "$FBO_DATABASE_USERNAME" = "$POSTGRES_USER" ]; then
	echo "FBO_DATABASE_USERNAME must differ from the database owner $POSTGRES_USER" >&2
	exit 1
fi

# \getenv keeps the password out of the process arguments.
psql --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv runtime_username FBO_DATABASE_USERNAME
\getenv runtime_password FBO_DATABASE_PASSWORD
CREATE ROLE :"runtime_username" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD :'runtime_password';
SQL
