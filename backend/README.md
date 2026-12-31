# FBO Manager backend

The backend is one synchronous Spring MVC application under `com.ecillie.fbomanager`. It is a capability-oriented modular monolith: one deployable JAR with closed module boundaries enforced by Spring Modulith.

The [design rules](#design-rules) below apply to every module. See also the [API contracts and data flows](../docs/api-contract.md), [security architecture](../docs/security.md), [database design](../docs/database.md), and [testing strategy](../docs/testing.md).

## Pinned foundation

| Component | Version/source |
| --- | --- |
| Java | Temurin/OpenJDK 25 LTS |
| Spring Boot | `4.1.0`, through the Spring Boot parent |
| Spring Modulith | `2.1.0`, through its BOM |
| Maven | `3.9.16`, through the committed Maven Wrapper |
| PostgreSQL | `18.3-alpine`, pinned by multi-architecture image digest |
| Spotless | `3.9.0`, with Eclipse formatter `4.40` |

Use `./mvnw` for every Maven command. A system Maven installation is neither required nor used by CI.

The persistence foundation uses the PostgreSQL JDBC driver, HikariCP, Spring Data JPA/Hibernate, Spring JDBC `JdbcClient`, and Flyway. JPA mappings are validated against the migrated schema and never generate DDL. Application workflows and persistence adapters are added by their follow-up tickets.

## Prerequisites

- JDK 25
- Docker Desktop or Docker Engine with the Compose plugin
- `curl` for manual health checks

On macOS with Homebrew:

```bash
brew install --cask temurin@25
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export PATH="$JAVA_HOME/bin:$PATH"
java --version
```

The first wrapper command downloads Maven 3.9.16 into the user Maven cache. Confirm both pins from `backend/`:

```bash
./mvnw --version
```

## Start locally

From `backend/`:

```bash
cp .env.example .env
```

In `.env`, replace `replace-with-local-password` (the application's password) and `replace-with-local-owner-password` (the database owner's password) with local-only passwords. Never commit `.env` or a real credential. If you already have a local database volume from before the application had its own role, follow [Upgrading an existing local volume](#upgrading-an-existing-local-volume) instead of the steps below.

The application also needs the sign-in settings: `FBO_OIDC_ISSUER`, `FBO_OIDC_CLIENT_ID`, `FBO_OIDC_CLIENT_SECRET`, `FBO_OIDC_REDIRECT_URI`, `FBO_SESSION_KEY`, and `FBO_SESSION_PREVIOUS_KEY` (empty unless you are rotating keys). The values in `.env.example` are synthetic dummies that match the local Keycloak realm, so they work unchanged. If your `.env` predates them, copy those six lines from `.env.example`.

The local callback is on the frontend's origin, `http://localhost:5173`, and the frontend's development server forwards it to the backend. If your `.env` still has the callback on port 8080, set `FBO_OIDC_REDIRECT_URI` to the value in `.env.example` and export it again. A Keycloak container created before this change keeps the old redirect URI, so recreate it to import the realm again:

```bash
docker compose --env-file .env up --detach --wait --force-recreate keycloak
```

Start the pinned database and the local identity provider, and wait for their health checks:

```bash
docker compose --env-file .env up --detach --wait postgres keycloak
```

Export the settings, run the one-shot migration profile, and then run the service:

```bash
set -a
source .env
set +a

SPRING_PROFILES_ACTIVE=migrate ./mvnw spring-boot:run
./mvnw spring-boot:run
```

The migration command validates checksums, applies pending versioned migrations plus the idempotent reference seed, and exits. The ordinary application has Flyway disabled, validates JPA mappings with `ddl-auto=validate`, and rejects missing or invalid configuration. Stop it with `Ctrl+C`; graceful shutdown refuses new traffic and allows active requests up to the configured timeout.

Every request except sign-in and the health probes needs a session. No worker can sign in until you [create the first administrator](#create-the-first-administrator).

Stop PostgreSQL and Keycloak while preserving the local database:

```bash
docker compose --env-file .env down
```

To intentionally erase the local database and recreate it from scratch:

```bash
docker compose --env-file .env down --volumes
docker compose --env-file .env up --detach --wait postgres keycloak
SPRING_PROFILES_ACTIVE=migrate ./mvnw spring-boot:run
```

`down --volumes` permanently deletes only this Compose project's named `postgres-data` volume. It does not target another PostgreSQL database or Docker volume. The following two commands recreate the project database and apply the authoritative Flyway path. The administrator is deleted with the database, so [create it again](#create-the-first-administrator).

### Create the first administrator

Signing in never creates a worker. The `admin-bootstrap` command creates the first one: an active worker with the `ADMINISTRATOR` role, linked to one provider subject. Run it once, after the migration, with the settings from `.env` still exported. It starts no web server, contacts no provider, and runs as the application database account.

Write the input file outside the repository. It is a JSON object with exactly these six text fields, none blank. For the local test user:

```bash
(umask 077 && cat > "$HOME/fbo-admin-bootstrap.json" <<'JSON'
{
  "issuer": "http://localhost:8180/realms/fbo-local",
  "subject": "00000000-0000-4000-8000-000000000001",
  "firstName": "Synthetic",
  "lastName": "Administrator",
  "email": "fbo-test-user@example.test",
  "phone": "555-0100"
}
JSON
)
chmod 600 "$HOME/fbo-admin-bootstrap.json"
```

`issuer` must equal `FBO_OIDC_ISSUER` exactly, and `subject` is the provider's `sub` claim for the account. Group and others must not be able to read the file (`chmod 600`), and the file system must support POSIX permissions.

Build the JAR and run the command:

```bash
./mvnw -DskipTests package
FBO_ADMIN_BOOTSTRAP_ENABLED=true \
FBO_ADMIN_BOOTSTRAP_FILE="$HOME/fbo-admin-bootstrap.json" \
SPRING_PROFILES_ACTIVE=admin-bootstrap \
java -jar target/fbo-manager-0.0.1-SNAPSHOT.jar
echo $?
```

Then delete the input file. Do not add `FBO_ADMIN_BOOTSTRAP_ENABLED` to `.env`.

| Setting | Default | Meaning |
| --- | --- | --- |
| `FBO_ADMIN_BOOTSTRAP_ENABLED` | `false` | The command changes nothing unless this is `true` |
| `FBO_ADMIN_BOOTSTRAP_FILE` | none | Path of the input file |
| `FBO_OIDC_ISSUER` | none | Must equal the file's `issuer`; no other sign-in or session setting is needed |

The command also needs the usual `FBO_DATABASE_*` settings. It exits with status `0` when it created the administrator. Otherwise it changes nothing, exits with status `1`, and logs one `ERROR` line with a `message` and a `code`:

| Code | Cause |
| --- | --- |
| `BOOTSTRAP_DISABLED` | `FBO_ADMIN_BOOTSTRAP_ENABLED` is not `true` |
| `BOOTSTRAP_ISSUER_NOT_CONFIGURED` | `FBO_OIDC_ISSUER` is blank |
| `BOOTSTRAP_FILE_NOT_SET` | `FBO_ADMIN_BOOTSTRAP_FILE` is blank |
| `BOOTSTRAP_FILE_EXPOSED` | Group or others can read the file |
| `BOOTSTRAP_FILE_UNREADABLE` | The file or its permissions cannot be read |
| `BOOTSTRAP_FILE_INVALID` | Not a JSON object with exactly the six non-blank text fields |
| `BOOTSTRAP_ISSUER_MISMATCH` | The file's `issuer` differs from `FBO_OIDC_ISSUER` |
| `BOOTSTRAP_IDENTITY_LINK_EXISTS` | An enabled identity link already exists |
| `BOOTSTRAP_ADMINISTRATOR_EXISTS` | An `ADMINISTRATOR` worker, active or not, already exists |
| `BOOTSTRAP_FAILED` | Any other failure; `exceptionType` names its class |

A value that a worker or identity service rejects is reported with that service's own code, such as `IDENTITY_INVALID`.

### Sign in

With the service running, the administrator created, and the [frontend's development server](../frontend/README.md#quick-start) running:

1. Open `http://localhost:5173/auth/login`. Use `localhost`, not `127.0.0.1`: the cookies belong to the host that set them, and the provider returns to `localhost`.
2. Sign in to Keycloak as `fbo-test-user` with the password `replace-with-local-test-password`.
3. The callback sets the `__Host-fbo_session` cookie and redirects to `/`, which opens the app.
4. Open `http://localhost:5173/api/v1/session` to see the worker ID, role, capabilities, and CSRF token.

The cookies are `Secure`. A browser that does not treat `http://localhost` as a secure origin does not keep them, and sign-in then ends at `/sign-in-required?reason=failed`. The [API contract](../docs/api-contract.md#54-authentication-sessions-and-csrf) describes the endpoints, including logout.

The realm in [`keycloak/fbo-local-realm.json`](keycloak/fbo-local-realm.json) is for local development only. It is imported into a new container, so recreate the container after editing the file.

### Save the airport settings

`PUT /api/v1/airport-settings` creates the settings on the first save and replaces all of them afterwards. It needs a worker with the `ADMINISTRATION_WRITE` capability, such as the administrator above.

> **The ICAO code is permanent once saved.** Check it before the first save. A later save that names another code is refused, and correcting it needs a direct database change.

The request needs three headers besides `Content-Type`:

- `Cookie`: the `__Host-fbo_session` cookie. After you [sign in](#sign-in), copy its value from the browser's developer tools.
- `Origin`: exactly the value of `FBO_ALLOWED_ORIGIN` (`http://localhost:5173` by default).
- `X-CSRF-Token`: the `csrfToken` of the same session, returned by `GET /api/v1/session`.

Read the token:

```bash
curl -i http://localhost:8080/api/v1/session \
  -H 'Cookie: __Host-fbo_session=<session cookie value>'
```

Then save, replacing every `<...>` placeholder:

```bash
curl -i -X PUT http://localhost:8080/api/v1/airport-settings \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Content-Type: application/json' \
  --data '{
    "icaoCode": "<4-character ICAO code>",
    "name": "<airport name>",
    "iataCode": null,
    "timezone": "<tz database name>",
    "reason": "<why the settings change>"
  }'
```

`iataCode` must always be sent: `null` when the airport has none, otherwise the code as a string. If a response sets a new session cookie, use the new value and read the token again; see [rotation](../docs/api-contract.md#54-authentication-sessions-and-csrf). The field rules are under `updateAirportSettings` in [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml), and the results are in [section 5.5 of the API contract](../docs/api-contract.md#55-airport-settings-and-the-contract).

### Add an aircraft

An aircraft needs a manufacturer, a model, an operation type, and a fuel type. The reference seed provides the categories, operation types, and fuel types, so a new database needs only a manufacturer and a model. The writes below need a worker with the `AIRCRAFT_WRITE` capability, such as the administrator above, and the same [headers](#save-the-airport-settings) as the airport settings.

```bash
curl -i -X POST http://localhost:8080/api/v1/aircraft-manufacturers \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Content-Type: application/json' \
  --data '{"name": "Cessna"}'

curl -i -X POST http://localhost:8080/api/v1/aircraft-manufacturers/Cessna/models \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Content-Type: application/json' \
  --data '{"modelName": "172 Skyhawk", "aircraftCategoryCode": "PISTON", "icaoTypeCode": "C172"}'

curl -i -X POST http://localhost:8080/api/v1/aircraft \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Content-Type: application/json' \
  --data '{
    "tailNumber": "N172SP",
    "manufacturerName": "Cessna",
    "modelName": "172 Skyhawk",
    "operationTypeCode": "GENERAL_AVIATION",
    "fuelTypeCode": "AVGAS_100LL",
    "ownerCustomerId": null,
    "operatorCustomerId": null,
    "notes": null
  }'
```

Each answers `201` with a `Location` header, and sending one again answers `409`. Read the aircraft back with its model, category, fuel type, owner, and operator:

```bash
curl -i http://localhost:8080/api/v1/aircraft/N172SP \
  -H 'Cookie: __Host-fbo_session=<session cookie value>'
```

The other routes and their results are in [section 5.6 of the API contract](../docs/api-contract.md#56-customers-aircraft-and-reference-catalogs).

### Add a parking spot

A spot belongs to an area. The writes below need a worker with the `PARKING_WRITE` capability, such as the administrator above, and the same [headers](#save-the-airport-settings) as the airport settings.

```bash
curl -i -X POST http://localhost:8080/api/v1/parking-areas \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Content-Type: application/json' \
  --data '{"code": "APRON-1", "parentAreaCode": null, "name": "Main apron", "notes": null}'

curl -i -X POST http://localhost:8080/api/v1/parking-spots \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Content-Type: application/json' \
  --data '{"code": "RAMP_A_12", "areaCode": "APRON-1", "name": "A12", "notes": null}'

curl -i -X PUT http://localhost:8080/api/v1/parking-spots/RAMP_A_12/preferences/PISTON \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Content-Type: application/json' \
  --data '{"rank": 1}'
```

Each `POST` answers `201` with a `Location` header, and sending one again answers `409`. List the available spots preferred for piston aircraft:

```bash
curl -i 'http://localhost:8080/api/v1/parking-spots?preferredForCategory=PISTON&available=true' \
  -H 'Cookie: __Host-fbo_session=<session cookie value>'
```

The other routes and their results are in [section 5.7 of the API contract](../docs/api-contract.md#57-parking).

### Create and park a visit

This uses the aircraft `N172SP` and the spot `RAMP_A_12` from above. The writes need a worker with the `VISITS_WRITE` capability, such as the administrator above, and the same [headers](#save-the-airport-settings) as the airport settings. Each command also needs an `Idempotency-Key` of its own, 16 to 128 characters such as a UUID; send the same key again only to retry that command.

```bash
curl -i -X POST http://localhost:8080/api/v1/aircraft-visits \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Idempotency-Key: <new UUID>' \
  -H 'Content-Type: application/json' \
  --data '{
    "tailNumber": "N172SP",
    "estimatedArrivalAt": "2026-08-09T14:15:00Z",
    "estimatedDepartureAt": "2026-08-10T16:00:00Z",
    "notes": null
  }'
```

It answers `201` with the visit, whose `visitId` the next two commands take. Only an inbound visit can arrive, so mark it inbound, then record the arrival, which parks the aircraft at the spot. An actual time may not be more than five minutes in the future.

```bash
curl -i -X POST http://localhost:8080/api/v1/aircraft-visits/<visitId>/inbound \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Idempotency-Key: <new UUID>'

curl -i -X POST http://localhost:8080/api/v1/aircraft-visits/<visitId>/arrival \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Idempotency-Key: <new UUID>' \
  -H 'Content-Type: application/json' \
  --data '{"actualArrivalAt": "2026-08-09T14:07:00Z", "parkingSpotCode": "RAMP_A_12"}'
```

The other routes and their results are in [section 5.8 of the API contract](../docs/api-contract.md#58-aircraft-visits).

### Request fuel for a visit

This uses the visit created and parked above, whose aircraft `N172SP` takes `AVGAS_100LL`. The writes need a worker with the `SERVICES_WRITE` capability, such as the administrator above, and the same [headers](#save-the-airport-settings) as the airport settings. Each command also needs an `Idempotency-Key` of its own, as for the visit.

```bash
curl -i -X POST http://localhost:8080/api/v1/aircraft-visits/<visitId>/service-requests \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Idempotency-Key: <new UUID>' \
  -H 'Content-Type: application/json' \
  --data '{
    "serviceTypeCode": "FUEL",
    "fuelTypeCode": "AVGAS_100LL",
    "requestedQuantity": "20.000",
    "quantityUnit": "US_GALLON",
    "notes": null
  }'
```

It answers `201` with the request, whose `serviceRequestId` the next two commands take, and creates a pending task for the work. Start the request, then complete it. A completion without a body takes the current time.

```bash
curl -i -X POST http://localhost:8080/api/v1/service-requests/<serviceRequestId>/start \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Idempotency-Key: <new UUID>'

curl -i -X POST http://localhost:8080/api/v1/service-requests/<serviceRequestId>/completion \
  -H 'Cookie: __Host-fbo_session=<session cookie value>' \
  -H 'Origin: http://localhost:5173' \
  -H 'X-CSRF-Token: <csrfToken>' \
  -H 'Idempotency-Key: <new UUID>'
```

Each answers `200` with the request. Completing it here also cancels its task, which was never started. The other routes and their results are in [section 5.9 of the API contract](../docs/api-contract.md#59-services).

### Upgrading an existing local volume

A local volume created before the `fbo_runtime` role existed has to be reset, which **permanently deletes the local database**. The init script that creates the role runs only on an empty data directory, and the already applied `V3` migration does not grant anything to a new role.

1. Change these values in `.env`:

   ```bash
   FBO_DATABASE_USERNAME=fbo_runtime
   FBO_DATABASE_PASSWORD=<a new local password for the application>
   FBO_MIGRATION_DATABASE_USERNAME=fbo_app
   FBO_MIGRATION_DATABASE_PASSWORD=<a local password for the database owner>
   FBO_APPLICATION_DATABASE_ROLE=fbo_runtime
   ```

2. Export the new values, because variables already exported in your shell override `.env`, then recreate the database and start the application:

   ```bash
   set -a
   source .env
   set +a

   docker compose --env-file .env down --volumes
   docker compose --env-file .env up --detach --wait postgres keycloak
   SPRING_PROFILES_ACTIVE=migrate ./mvnw spring-boot:run
   ./mvnw spring-boot:run
   ```

3. Add the sign-in settings from `.env.example` if they are missing, and [create the first administrator](#create-the-first-administrator).

## Migrations and database identities

The only runtime schema source is [`src/main/resources/db/migration`](src/main/resources/db/migration):

| Migration | Responsibility |
| --- | --- |
| `V1__baseline_schema.sql` | Flyway-compatible conversion of the former `db/init/001_schema.sql`, preserving all PostgreSQL enums, tables, constraints, partial indexes, functions, triggers, sequences, and current-state views. |
| `V2__transactional_idempotency.sql` | Transactional command-result persistence, namespaced key uniqueness, retention constraints, and cleanup/ledger indexes. |
| `V3__application_privileges.sql` | Least-privilege grants to the externally created role named by `FBO_APPLICATION_DATABASE_ROLE`; denies schema creation, Flyway-history access, and fuel-ledger mutation. |
| `V4__idempotency_expiry_required.sql` | Requires `expires_at` on ordinary (non-inventory) idempotency records; the V2 check let a `NULL` through. |
| `V5__audit_events.sql` | The append-only `audit_events` table. |
| `V6__identity_and_sessions.sql` | The `worker_identities` and `application_sessions` tables. |
| `V7__role_capabilities.sql` | The `role_capabilities` table, which the application role can only read. |
| `V8__unique_customer_names.sql` | Makes customer names unique, ignoring case. |
| `R__reference_data.sql` | Idempotent generic fuel, aircraft-category/operation, service, vehicle-type, and worker-role catalogs, and the seeded roles' capabilities, removing grants no longer listed. Airport-specific data is never seeded. |

A released `V*` migration is immutable. Never repair a checksum by editing an applied file or manually patch a shared database. Use a new forward migration and expand/migrate/contract: add backward-compatible structures first, backfill in bounded work, switch application behavior, and remove obsolete structures only in a later release. There are no down migrations; a mistake is fixed with a new forward migration.

The migration role owns and changes the schema and Flyway history and is used only with `SPRING_PROFILES_ACTIVE=migrate`. The application role runs the API and cannot alter schema or migration history. Run the migration profile before starting the application:

```bash
SPRING_PROFILES_ACTIVE=migrate java -jar target/fbo-manager-0.0.1-SNAPSHOT.jar
java -jar target/fbo-manager-0.0.1-SNAPSHOT.jar
```

The migration profile records each migration from `V5__audit_events.sql` onward, repeatable ones included, as a `MIGRATION_APPLY` row in `audit_events`. The target is `SCHEMA_MIGRATION` with the version, or the description of a repeatable migration, and the actor is `migration:<database user>`. The success row is written in the migration's own transaction, so if it cannot be stored the run fails and the migration is rolled back. A migration that does not run in a transaction stays applied without a history row, so check the schema before rerunning. A failed migration leaves a `failure` row with the code `MIGRATION_FAILED` and no SQL text; if that row cannot be stored, an error is logged and the migration's own failure is reported. A failure of `V5` itself leaves no row, because the table does not exist.

The historical `db/init/001_schema.sql` survives only as the test fixture `src/test/resources/db/baseline/001_schema.sql`; the PostgreSQL suite proves it maps exactly to `V1__baseline_schema.sql`. It is never applied at runtime.

Derived views: `fuel_tank_balances` and `fuel_truck_balances` return estimated current inventory (values may be negative or exceed nominal capacity, for reconciliation); `service_vehicle_current_status` and `worker_current_status` derive availability and the current task.

The local Compose database has both identities. `fbo_app` (`FBO_MIGRATION_DATABASE_*`) is the database owner and runs migrations. `fbo_runtime` (`FBO_DATABASE_*`) runs the application: it is not a superuser, owns no tables, and cannot `UPDATE`, `DELETE`, or `TRUNCATE` `audit_events`. [`postgres-init/01-create-runtime-role.sh`](postgres-init/01-create-runtime-role.sh) creates it when the volume is first initialized, and `FBO_APPLICATION_DATABASE_ROLE` names it so that migrations grant it access.

## Developer commands

Run these from `backend/` with JDK 25 active:

```bash
# Apply deterministic Java and text formatting.
./mvnw spotless:apply

# Check formatting without changing files.
./mvnw spotless:check

# Run all tests, including PostgreSQL 18 migration and data-access tests.
./mvnw test

# Run only the PostgreSQL 18 migration/data-access acceptance suite.
./mvnw -Dtest=PostgreSqlDataAccessIntegrationTests test

# Check formatting, test, verify module rules, and build the executable JAR.
./mvnw verify

# Rebuild from an empty target directory, as CI does.
./mvnw clean verify
```

The packaged application is `target/fbo-manager-0.0.1-SNAPSHOT.jar`.

CI also lints the API contract, [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml), with the rules in [`redocly.yaml`](../redocly.yaml). To run the same lint, which needs Docker and no installed Redocly CLI:

```bash
docker run --rm --network none -v "$(git rev-parse --show-toplevel):/spec:ro" \
  redocly/cli:2.99.0@sha256:6f343e8c70bb5a1419abe420ab89f83d644acfbadd9a87ac90fb0699f5ec121b \
  lint contracts/openapi/v1.yaml
```

CI also fails a pull request whose contract breaks the one on its base commit, for example by removing or renaming a route or a response field. [oasdiff](https://github.com/oasdiff/oasdiff) decides what breaks, and its warnings fail too. Some of its severities are changed: removing an optional response field fails, so does removing a route or field that was first marked `deprecated`, and adding an optional response field passes. There is no override. To compare your working copy with `Dev`, which needs Docker and no installed oasdiff:

```bash
specs="$(mktemp -d)"
git fetch origin Dev
git show origin/Dev:contracts/openapi/v1.yaml >"$specs/base.yaml"
cp "$(git rev-parse --show-toplevel)/contracts/openapi/v1.yaml" "$specs/revision.yaml"
printf '%s\n' \
  'api-path-removed-with-deprecation err' \
  'api-removed-with-deprecation err' \
  'request-parameter-removed-with-deprecation err' \
  'request-property-removed-with-deprecation err' \
  'response-required-property-removed-with-deprecation err' \
  'response-optional-property-removed err' \
  'response-optional-property-added info' >"$specs/severity-levels.txt"
docker run --rm --network none --user "$(id -u):$(id -g)" -v "$specs:/specs:ro" \
  tufin/oasdiff:v1.46.0@sha256:67581554d27e2ea46d16723da327be473d4d5480541f57dabb91fee8a7ae06cf \
  breaking --fail-on WARN --severity-levels /specs/severity-levels.txt \
  /specs/base.yaml /specs/revision.yaml
```

If `git show` reports that the path does not exist, the base has no contract yet and CI passes without comparing.

## Ports and health

All default bindings are loopback-only for local development.

| Port | Binding | Purpose |
| --- | --- | --- |
| `5432` | `127.0.0.1` | PostgreSQL container |
| `8080` | `127.0.0.1` | Application/API traffic; no Actuator endpoints |
| `8081` | `127.0.0.1` | Private management server; only health is exposed |
| `8180` | `127.0.0.1` | Keycloak container, for local sign-in only |

Check the probes while the application and PostgreSQL are running:

```bash
curl --fail http://127.0.0.1:8081/actuator/health/liveness
curl --fail http://127.0.0.1:8081/actuator/health/readiness
```

Both return only `{"status":"UP"}` when healthy. Liveness measures process state and never checks PostgreSQL. Readiness combines Spring's readiness state with a bounded PostgreSQL `SELECT 1`; it returns HTTP `503` and only `{"status":"DOWN"}` when the database cannot serve work. Component names, exception details, URLs, usernames, and passwords are never returned.

`http://127.0.0.1:8080/actuator/health/liveness` returns `404`, which prevents accidental public exposure through the API listener.

## Shared API transport

Application routes use UTF-8 JSON below `/api/v1`. Controllers map request DTOs into application commands, and JSON success bodies use `ApiResponse` or `ApiCollectionResponse`; they never serialize JPA records or Spring Data `Page` objects. The `shared` and `web` modules supply decimal-string generated IDs and quantities, UTC metadata, bounded and allowlisted page queries, operation-scoped idempotency keys, and typed safe application errors.

API responses are non-cacheable and carry restrictive content/security headers. Credentialed CORS allows only `FBO_ALLOWED_ORIGIN`; it never reflects arbitrary origins or accepts wildcards. Forwarding headers are ignored. The `identity` module signs workers in, keeps their sessions, and checks CSRF tokens; see [authentication, sessions, and CSRF](../docs/api-contract.md#54-authentication-sessions-and-csrf). The worker's capabilities are read from the `role_capabilities` records of their role on each request; see [roles and capabilities](../docs/security.md#4-roles-and-capabilities).

The conventions are exercised by `ApiConventionHttpIntegrationTests` through a test-only reference controller in `src/test/java/com/ecillie/fbomanager/conventionfixture/`. It is not part of the application; the fixture sits outside every module package so Spring Modulith does not treat it as module code.

## Configuration

`.env.example` contains safe local values and a password placeholder. Application configuration is immutable, typed, and validated at startup.

| Environment variable | Default/example | Meaning |
| --- | --- | --- |
| `FBO_ENVIRONMENT` | `local` | One of `local`, `ci`, `development`, `nonprod`, or `production` |
| `FBO_DATABASE_NAME` | `fbo_manager` | Compose-only PostgreSQL database name |
| `FBO_DATABASE_PORT` | `5432` | Compose-only loopback host port |
| `FBO_DATABASE_URL` | `jdbc:postgresql://localhost:5432/fbo_manager` | Credential-free PostgreSQL JDBC URL |
| `FBO_DATABASE_USERNAME` | `fbo_runtime` in `.env.example`; `fbo_app` if unset | Application database user; Compose creates it as the unprivileged runtime role |
| `FBO_DATABASE_PASSWORD` | no safe default | Required secret; the application refuses to start when blank |
| `FBO_DATABASE_READINESS_TIMEOUT` | `3s` | Database probe timeout; greater than zero and at most five seconds |
| `FBO_DATABASE_MAXIMUM_POOL_SIZE` / `FBO_DATABASE_MINIMUM_IDLE` | `10` / `2` | Per-instance Hikari pool bounds |
| `FBO_DATABASE_CONNECTION_TIMEOUT` | `30000` | Hikari acquisition timeout in milliseconds |
| `FBO_MIGRATION_DATABASE_URL` | local application URL | Credential-free JDBC URL used only by the migration profile |
| `FBO_MIGRATION_DATABASE_USERNAME` / `FBO_MIGRATION_DATABASE_PASSWORD` | `fbo_app` / no safe default in `.env.example`; application credential if unset | Schema-owner credential for migrations; also the Compose container's owner account |
| `FBO_APPLICATION_DATABASE_ROLE` | `fbo_runtime` in `.env.example`; `FBO_DATABASE_USERNAME` if unset | Existing PostgreSQL role that receives application grants |
| `FBO_MIGRATIONS_ENABLED` | `false` | Emergency/test override; ordinary API startup never runs migrations |
| `FBO_AIRPORT_TIMEZONE` | `America/New_York` | IANA airport timezone exposed as a `ZoneId` bean; [must match the airport settings](#airport-timezone) |
| `FBO_LOG_LEVEL` | `INFO` | One of `DEBUG`, `INFO`, `WARN`, or `ERROR` |
| `FBO_ALLOWED_ORIGIN` | `http://localhost:5173` | Exact HTTP(S) browser origin without credentials or a path |
| `FBO_MAXIMUM_BODY_SIZE` | `256KB` | Maximum API request body; validated between 1 KiB and 1 MiB |
| `FBO_API_ADDRESS` / `FBO_API_PORT` | `127.0.0.1` / `8080` | Application listener |
| `FBO_MANAGEMENT_ADDRESS` / `FBO_MANAGEMENT_PORT` | `127.0.0.1` / `8081` | Distinct private management listener |
| `FBO_SHUTDOWN_TIMEOUT` | `30s` | Graceful shutdown timeout; greater than zero and at most 30 seconds |
| `FBO_BUILD_VERSION` | `dev` | Structured-log build version |
| `FBO_INSTANCE_ID` | `local` | Structured-log instance identifier |
| `FBO_OIDC_ISSUER` | local realm in `.env.example` | OIDC issuer URL: `https`, or `http` on a loopback host, with no credentials, query, or fragment |
| `FBO_OIDC_CLIENT_ID` | dummy in `.env.example` | Client ID registered at the provider |
| `FBO_OIDC_CLIENT_SECRET` | dummy in `.env.example` | Required secret of that client |
| `FBO_OIDC_REDIRECT_URI` | `http://localhost:5173/login/oauth2/code/fbo` in `.env.example` | Callback URL registered at the provider; its path is where the backend receives the callback. Same URL rules as the issuer, but a query is allowed |
| `FBO_SESSION_KEY` | dummy in `.env.example` | Required secret: base64 of at least 32 bytes, for example from `openssl rand -base64 32`. It keys the session hashes and CSRF tokens |
| `FBO_SESSION_PREVIOUS_KEY` | empty | The key being replaced, so that its sessions and CSRF tokens are still accepted |

The sign-in and session settings have no default, are required only by the web application, and are not needed to migrate. A session moves to the current key when it is rotated, at least every four hours while in use. Removing the previous key ends the sessions that have not moved.

Runtime business timestamps use the injected UTC `Clock`; local display and operating-day rules use the airport `ZoneId`. Do not use the host's default timezone for business logic.

### Airport timezone

`FBO_AIRPORT_TIMEZONE` and the `timezone` saved in the [airport settings](#save-the-airport-settings) must name the same zone. Nothing compares them, so keep them equal by hand. When they differ:

- The session's `airportTimezone`, and with it the visit and parking screens that show and read times, follows `FBO_AIRPORT_TIMEZONE`.
- So do the visit date filters, and the operating day of the operations overview, which no route serves yet.
- The airport settings screen shows the saved zone, and formats its own "Last updated" times in it.

Changing the saved zone alone therefore moves no time outside the airport settings screen.

## Logging and correlation IDs

Console output is one JSON object per event, written by `AllowlistingLogFormatter`, which drops whatever it does not allow. Every line has `@timestamp`, `@version`, `logger_name`, `thread_name`, `level`, `level_value`, `service`, `environment`, `version`, and `instanceId`.

- **Platform lines** (loggers in a module package under `com.ecillie.fbomanager`) add `message`, the text as written in the code: `{}` placeholders stay unfilled. Write the message as a literal and pass values as key-values with `addKeyValue`. Only these key-value and logging-context names are written, and only with text, number, or boolean values: `requestId`, `event`, `httpMethod`, `route`, `status`, `durationMs`, `outcome`, `code`, `exceptionType`, `airportTimezone`, `apiPort`, `managementPort`, `timeoutMs`, `dependency`, `operation`, `deleted`, `migration`, `sqlState`, and `workerId`. A throwable passed to the logger is not written. Add a name to `ALLOWED_FIELDS` only when its values are safe to keep.
- **Framework and library lines**, including Spring Boot's startup lines under the `FboManagerApplication` logger, have no `message` and no key-values. They keep `requestId`, the signed-in worker's `workerId`, and, when an exception was logged, `stack_trace`: the class names and stack frames of the exception, its causes, and its suppressed exceptions. When an exception in the cause chain is a `SQLException`, they also carry its SQLSTATE as `sqlState`, if it is exactly five ASCII digits or uppercase letters.

Message arguments, exception messages, markers, and all other fields are dropped, so logs carry no request bodies, headers, query strings, database URLs, credentials, or SQL values. This includes the text that would explain a startup failure: diagnose it from the logger, the exception classes, the frames, and `sqlState`.

Every request receives an `X-Request-Id` response header. A caller-supplied ID is accepted only when it contains 1–128 ASCII letters, digits, dots, underscores, colons, or hyphens; otherwise the application replaces it with a UUID. The ID is present in the logging context for the request and removed afterward.

## Module boundaries

Every package directly under `com.ecillie.fbomanager` is a closed Spring Modulith module. A module's public API is the types in its root package; everything under `internal/` is private to it.

```
com.ecillie.fbomanager
├── shared/        value types, domain errors, paging, ActorContext/Capability, AirportTime, FboManagerProperties
├── persistence/   PersistenceFailure mapping, DomainFailures, idempotent command executor, JdbcRows
├── web/           HTTP envelopes, ApiException, paging/idempotency annotations, request validators
├── audit/         AuditLog, AuditEvent and its category, action, and outcome vocabulary
└── <capability>/  XService, XModels, XResourceAccess / XQueries
    └── internal/  XRepository, DefaultXService, JdbcXRepository
```

Repositories are internal. Another module reads through a published `XResourceAccess` (locking writes inside the caller's transaction) or `XQueries` (read-only views, used by `operations`).

| Module | Allowed dependencies |
| --- | --- |
| `shared` | none |
| `persistence` | `shared` |
| `web` | `persistence`, `shared` |
| `audit` | `persistence`, `shared` |
| `administration` | `audit`, `persistence`, `shared`, `web` |
| `aircraft` | `administration`, `audit`, `persistence`, `shared`, `web` |
| `fleet` | `persistence`, `shared` |
| `parking` | `audit`, `persistence`, `shared`, `web` |
| `workforce` | `audit`, `persistence`, `shared` |
| `identity` | `audit`, `persistence`, `shared`, `web`, `workforce` |
| `fuel` | `aircraft`, `fleet`, `persistence`, `services`, `shared`, `web`, `workforce` |
| `tasks` | `fleet`, `persistence`, `services`, `shared`, `workforce` |
| `services` | `audit`, `persistence`, `shared`, `visits`, `web` |
| `visits` | `aircraft`, `audit`, `parking`, `persistence`, `shared`, `web` |
| `operations` | `fleet`, `fuel`, `parking`, `shared`, `tasks`, `visits`, `workforce` |

`aircraft` checks fuel types through its own `FuelTypeLookup` interface, which `fuel` implements. A direct call to `fuel` would form a cycle.

`parking` likewise learns which spots are occupied through its own `SpotOccupancyLookup` interface, which `visits` implements, so `parking` never depends on `visits`.

`web` depends on `persistence` only for its error handler: a `PersistenceFailure` or Spring `DataAccessException` that no service converted (a failed read, for example) goes through the same `PostgreSqlPersistenceExceptionMapper` and `DomainFailures` as service writes, so every database failure gets one status and code. A database outage or statement timeout is a retryable `503`; a violated unique index that the API contract names (such as `PARKING_SPOT_OCCUPIED`) keeps its own code.

`ApplicationModuleStructureTests` verifies the graph and that every module is closed. Its isolated invalid fixture deliberately imports another module's internal type and proves that verification fails for the intended reason.

Spring Modulith's module-entry tracing cannot render a public module method whose parameter is a bare type variable (for example `<T> ApiResponse<T> response(T data)`); calls fail with a `NullPointerException` in `FormattableType.of`. Keep such helpers internal to their module, as `web.internal.ApiResponseFactory` is.

## Design rules

These rules apply to every module.

**Style.** The backend is synchronous Spring MVC on embedded Tomcat, with no WebFlux or reactive return types. Critical cross-module workflows are direct synchronous calls that may share one local PostgreSQL transaction. There is no message broker, no distributed transaction, and no event choreography for critical state. Versions come from the Spring Boot and Spring Modulith BOMs; overriding a managed version needs a recorded reason.

**Layers.**

1. Controllers bind and validate HTTP input, call one application service, and map the result to a response DTO. They never touch repositories, `EntityManager`, or `JdbcClient`, and never open transactions.
2. Application services orchestrate the use case, check capabilities on the trusted `ActorContext`, own the transaction, choose locks, and return immutable records, never `ResponseEntity`, entities, or Spring Data `Page`. `audit` records each capability refusal that leaves a method taking an `ActorContext`, so services do not record their own.
3. Domain types are free of Spring MVC, JPA, configuration, and global clock or actor lookups; those values arrive as parameters.
4. Repositories return domain or application types. JPA records, Spring Data interfaces, and JDBC rows never leave `internal/`.
5. The module that owns the business outcome orchestrates it: `visits` coordinates parking, `tasks` coordinates worker and vehicle claims through `workforce` and `fleet`, and `fuel` coordinates a dispense with `services`. `operations` only reads.
6. A helper used by one module stays in that module. `shared`, `persistence`, and `web` stay small and business-neutral.

**Persistence.** Open EntityManager in View is disabled and Hibernate runs with `ddl-auto=validate`; Flyway migrations are the only schema source. Quantities map to `BigDecimal`, never binary floating point. Instants are `Instant`, interpreted in the airport `ZoneId` only at explicit boundaries. Natural keys are normalized in value objects. Every list query is bounded with explicit filters and sorts; no operational table gets an unbounded `findAll`.

**Transactions and locking.** A public application-service method is the unit of work: `@Transactional` with `REQUIRED` propagation, one commit on success, rollback on any exception. Repository write and lock methods use `MANDATORY` propagation and never commit. Core workflows do not use `REQUIRES_NEW`, nested transactions, or self-invocation, and no network call happens while a transaction is open.

Services lock contested rows before deciding on them. Rows of one kind are locked in ascending normalized key order, and each workflow fixes the order across kinds: the aircraft before inserting a visit; parking areas, then spots, for parking changes; the spot, then the visit, for arrival and reassignment; the worker and shift for shift start; the worker, then the vehicle, then for a linked task the visit and the request, then the task, for a task dispatch; the visit for creating, editing and starting a service request and for adding a further task to one, and for the last three then the request; the request, then its tasks by ascending ID, for completing or cancelling a request, which does not lock the visit; the request, then all tasks of the request, for completing or cancelling a linked task; the holder row for each fuel entry; both holders in canonical order for a transfer. Deadlocks, lock timeouts, serialization failures, and uniqueness races become conflicts. A fuel entry is not rejected because the resulting estimate is negative or above capacity.

An area change locks every area, and one that closes an area then locks the spots beneath it before it reads occupancy. An arrival or reassignment takes no area lock: it reads whether the area is open after it holds the spot, so it sees a closure that held the spot first. A closure locks areas before spots, so an arrival that held its spot and waited for an area would deadlock with it.

**Errors.** Request DTOs use Bean Validation for structure, and services repeat business and authorization checks. Expected failures use the sealed `DomainException` hierarchy in `shared`; each carries a stable code and safe details, never SQL, credentials, or stack traces. The one global handler in `web` maps every failure to the API error envelope. `Optional` is used only for normal lookups; a required missing resource is a not-found error.

**Configuration.** Configuration is typed, immutable, and validated at startup from the environment. Feature code never calls `System.getenv` or scatters `@Value`. The application provides one UTC `Clock` and the airport `ZoneId`. Filters set request context but never query repositories or make authorization decisions.

## Common failures

The application log omits error message text ([Logging](#logging-and-correlation-ids)), so an error quoted below may not appear there. Match on the logger and exception classes instead; PostgreSQL's own messages, such as a failed password, are in `docker compose --env-file .env logs postgres`.

- **`release version 25 not supported` or Maven reports Java 21:** activate JDK 25 with `export JAVA_HOME=$(/usr/libexec/java_home -v 25)` and rerun `./mvnw --version`.
- **Startup says `fbo.database.password` must not be blank:** copy `.env.example`, replace the password placeholder, and export `.env` before starting Maven or the JAR.
- **Compose reports that `FBO_DATABASE_PASSWORD` or `FBO_MIGRATION_DATABASE_PASSWORD` is required:** pass `--env-file .env` and ensure both passwords have a value.
- **The database container exits with `FBO_DATABASE_USERNAME must differ from the database owner`:** `.env` still has the old values. The half-initialized volume will not run the init script again, so follow [Upgrading an existing local volume](#upgrading-an-existing-local-volume).
- **`password authentication failed for user "fbo_runtime"`, or `role "fbo_runtime" does not exist`:** the local volume predates the runtime role; see [Upgrading an existing local volume](#upgrading-an-existing-local-volume).
- **Startup fails right after the context warning, with no cause in the log:** a sign-in or session setting may be missing or invalid. The JSON log does not name it. Check the six `FBO_OIDC_*` and `FBO_SESSION_*` values.
- **Sign-in ends at `/sign-in-required?reason=unavailable`:** the provider cannot be reached at `FBO_OIDC_ISSUER` or answers 5xx during sign-in, or the session or its audit event cannot be stored. Check that the `keycloak` and database services are healthy.
- **Sign-in ends at `/sign-in-required?reason=failed`:** the subject has no enabled link to an active worker, the provider answers the code exchange with a 4xx (for example, because the client settings do not match it), or the sign-in expired (10 minutes) or the service restarted before it finished. Start again at `/auth/login`.
- **Port 5432, 8080, or 8081 is already allocated:** stop the conflicting process or change the matching environment variable. Keep API and management bindings distinct. Keycloak's port 8180 is fixed in `compose.yaml`; the `FBO_OIDC_ISSUER` value in `.env.example` uses the same port.
- **Docker cannot connect to the daemon:** start Docker Desktop/Engine, then rerun the Compose command.
- **Liveness is up but readiness is down:** inspect `docker compose --env-file .env ps`, verify PostgreSQL is healthy, and confirm the JDBC URL, user, password, and mapped port agree.
- **Startup reports a missing table or Hibernate validation error:** run `SPRING_PROFILES_ACTIVE=migrate ./mvnw spring-boot:run` with migration credentials, then restart the ordinary application.
- **Flyway says the application role does not exist:** create the application login role and set `FBO_APPLICATION_DATABASE_ROLE` to that simple lowercase PostgreSQL identifier.
- **`spotless:check` fails:** run `./mvnw spotless:apply`, review the formatting changes, and rerun `./mvnw verify`.
- **The management endpoint is unreachable from another host:** loopback-only is the safe default.

CI uses the same committed wrapper, JDK 25, pinned PostgreSQL image, `clean verify`, the one-shot migration profile, and live liveness/readiness smoke checks.
