# Database

FBO Manager stores everything in one PostgreSQL 18 database for one FBO at one airport. The schema is defined by the Flyway migrations in [`backend/src/main/resources/db/migration`](../backend/src/main/resources/db/migration). This document explains the design intent and the business rules behind that schema. For column names, types, and lengths, read the SQL.

| Migration | Contents |
| --- | --- |
| [`V1__baseline_schema.sql`](../backend/src/main/resources/db/migration/V1__baseline_schema.sql) | Enum types, tables, constraints, partial unique indexes, validation triggers, and the four derived views. |
| [`V2__transactional_idempotency.sql`](../backend/src/main/resources/db/migration/V2__transactional_idempotency.sql) | The `idempotency_records` table. |
| [`V3__application_privileges.sql`](../backend/src/main/resources/db/migration/V3__application_privileges.sql) | Least-privilege grants for the application role. |
| [`V4__idempotency_expiry_required.sql`](../backend/src/main/resources/db/migration/V4__idempotency_expiry_required.sql) | Requires `expires_at` on ordinary idempotency records. |
| [`V5__audit_events.sql`](../backend/src/main/resources/db/migration/V5__audit_events.sql) | The append-only `audit_events` table. |
| [`V6__identity_and_sessions.sql`](../backend/src/main/resources/db/migration/V6__identity_and_sessions.sql) | The `worker_identities` and `application_sessions` tables. |
| [`V7__role_capabilities.sql`](../backend/src/main/resources/db/migration/V7__role_capabilities.sql) | The `role_capabilities` table. |
| [`V8__unique_customer_names.sql`](../backend/src/main/resources/db/migration/V8__unique_customer_names.sql) | Makes customer names unique, ignoring case. |
| [`R__reference_data.sql`](../backend/src/main/resources/db/migration/R__reference_data.sql) | Generic reference catalogs (repeatable migration). |

When the SQL and this document disagree, the SQL is correct and this document should be fixed.

## Scope and conventions

- **One airport.** `airport_settings` holds the airport's ICAO code, name, optional IATA code, and IANA timezone. A unique index on the constant expression `(1)` allows only one row. Operational tables have no `airport_id`; every row belongs to the configured airport. Multi-airport tenancy is out of scope. The ICAO code is permanent once saved: the application refuses a save that names another one, so correcting it needs a direct database change.
- **Natural keys where they are stable.** Codes, tail numbers, vehicle identifiers, tank names, and role names are primary keys. Check constraints require uppercase codes and trimmed, non-empty names. Generated `BIGINT` identity keys are used only where no safe natural key exists: customers, aircraft visits, service requests, workers, worker shifts, tasks, fuel transactions, identity links, and sessions.
- **Customer names are unique.** Customers keep a generated key, but no two may share a name, ignoring case (unique index `customers_name_uq`); stored names are trimmed. `V8` fails and changes nothing on a database that already holds duplicate names, so rename them before upgrading.
- **Natural keys do not change.** Foreign keys to natural keys use `ON UPDATE CASCADE`, so a deliberate correction propagates everywhere, but these keys are treated as immutable after creation.
- **Foreign keys block deletes.** Foreign keys use `ON DELETE RESTRICT`. Only the two parking-preference junction tables cascade on delete. Records with history are deactivated (`is_active`) rather than deleted.
- **Types.** Timestamps are `TIMESTAMPTZ`, stored in UTC and displayed in the airport timezone. Quantities are `NUMERIC(14, 3)`, never floating point. Statuses are PostgreSQL enum types. Mutable tables have `created_at` and `updated_at`, and a `set_updated_at` trigger maintains `updated_at`; `application_sessions` has `created_at` but no `updated_at`.
- **One registration per aircraft.** `tail_number` identifies an aircraft. Supporting registration history or tail-number reuse would need a generated `aircraft_id` and a separate registration-history table.

PostgreSQL was chosen for row-level locking when dispatchers compete for the same spot, vehicle, worker, or fuel holder; partial unique indexes for "only one active" rules; composite foreign keys and check constraints; fixed-precision decimals; and recursive queries over nested parking areas. SQLite is not used, because its concurrency behavior differs exactly where this system needs reliable multi-user writes.

## Entity groups

| Group | Tables | Purpose |
| --- | --- | --- |
| Airport | `airport_settings` | Singleton airport identity and timezone. |
| Aircraft and customers | `customers`, `aircraft_manufacturers`, `aircraft_models`, `aircraft_categories`, `aircraft_operation_types`, `fuel_types`, `aircraft` | A physical aircraft, its make and model, its current owner and operator, and the fuel it requires. The model sets the physical category (jet, turboprop, ...). The operation type (commercial, general aviation, medical, military, ...) is a separate classification on the aircraft. |
| Parking | `parking_areas`, `parking_spots`, `parking_area_preferences`, `parking_spot_preferences` | Areas nest through a nullable self-reference. Each spot belongs to one area. The preference tables rank aircraft categories per area or spot; a lower rank is a stronger preference. |
| Visits and services | `aircraft_visits`, `service_types`, `service_requests` | One visit is one arrival-and-departure cycle. Each requested service on a visit is a separate row, so a visit can request the same service type more than once. |
| Fleet | `service_vehicle_types`, `service_vehicles`, `fuel_trucks` | `fuel_trucks` is a one-to-zero-or-one subtype of `service_vehicles` that adds fuel type, capacity, and unit. |
| Fuel | `fuel_tanks`, `fuel_inventory_transactions` | Fuel-farm tanks and the append-only ledger of fuel entering or leaving a tank or truck. |
| Workforce and tasks | `roles`, `workers`, `worker_shifts`, `tasks` | Workers, their scheduled and actual shifts, and the work items that tie together a visit, a service request, a vehicle, and a worker. |
| Identity and sessions | `worker_identities`, `application_sessions` | Links from provider subjects to workers, and the application's own sessions. |
| Idempotency | `idempotency_records` | Stored command outcomes used to replay retried API commands. |
| Audit | `audit_events` | Append-only record of security and operational events. It has no foreign keys and is not shown in the ER diagram. |

## ER diagram

The diagram shows relationships only. `||` means exactly one, `o|` zero or one, and `o{` zero or many. An `o|` on the parent side marks a nullable foreign key. `AIRPORT_SETTINGS` has no relationships because every row implicitly belongs to the single airport.

```mermaid
erDiagram
    AIRPORT_SETTINGS {
        string icao_code PK
    }

    CUSTOMERS o|--o{ AIRCRAFT : owns
    CUSTOMERS o|--o{ AIRCRAFT : operates
    AIRCRAFT_MANUFACTURERS ||--o{ AIRCRAFT_MODELS : makes
    AIRCRAFT_CATEGORIES ||--o{ AIRCRAFT_MODELS : classifies
    AIRCRAFT_MODELS ||--o{ AIRCRAFT : describes
    AIRCRAFT_OPERATION_TYPES ||--o{ AIRCRAFT : classifies_operation
    FUEL_TYPES ||--o{ AIRCRAFT : requires

    PARKING_AREAS o|--o{ PARKING_AREAS : contains
    PARKING_AREAS ||--o{ PARKING_SPOTS : contains
    PARKING_AREAS ||--o{ PARKING_AREA_PREFERENCES : has
    AIRCRAFT_CATEGORIES ||--o{ PARKING_AREA_PREFERENCES : preferred_for
    PARKING_SPOTS ||--o{ PARKING_SPOT_PREFERENCES : has
    AIRCRAFT_CATEGORIES ||--o{ PARKING_SPOT_PREFERENCES : preferred_for

    AIRCRAFT ||--o{ AIRCRAFT_VISITS : makes
    PARKING_SPOTS o|--o{ AIRCRAFT_VISITS : hosts_over_time
    AIRCRAFT_VISITS ||--o{ SERVICE_REQUESTS : requests
    SERVICE_TYPES ||--o{ SERVICE_REQUESTS : categorizes
    FUEL_TYPES o|--o{ SERVICE_REQUESTS : requested_fuel

    SERVICE_VEHICLE_TYPES ||--o{ SERVICE_VEHICLES : classifies
    SERVICE_VEHICLES ||--o| FUEL_TRUCKS : specializes_as
    FUEL_TYPES ||--o{ FUEL_TRUCKS : carried_by
    FUEL_TYPES ||--o{ FUEL_TANKS : stored_in

    ROLES ||--o{ WORKERS : assigned_to
    WORKERS ||--o{ WORKER_SHIFTS : scheduled_for
    WORKERS ||--o{ WORKER_IDENTITIES : signs_in_as
    WORKERS o|--o{ WORKER_IDENTITIES : last_changed
    WORKERS ||--o{ APPLICATION_SESSIONS : holds

    AIRCRAFT_VISITS o|--o{ TASKS : work_for
    SERVICE_REQUESTS o|--o{ TASKS : fulfilled_by
    SERVICE_VEHICLES o|--o{ TASKS : uses
    WORKERS o|--o{ TASKS : assigned

    FUEL_TYPES ||--o{ FUEL_INVENTORY_TRANSACTIONS : identifies
    FUEL_TANKS o|--o{ FUEL_INVENTORY_TRANSACTIONS : ledger_for
    FUEL_TRUCKS o|--o{ FUEL_INVENTORY_TRANSACTIONS : ledger_for
    SERVICE_REQUESTS o|--o{ FUEL_INVENTORY_TRANSACTIONS : caused_by
    WORKERS ||--o{ FUEL_INVENTORY_TRANSACTIONS : records
    FUEL_INVENTORY_TRANSACTIONS o|--o{ IDEMPOTENCY_RECORDS : retains_evidence_for
```

## Authoritative and derived data

The schema stores each fact once. Current-state answers are computed from that fact instead of being kept in a second status column.

| Question | Authoritative data | How it is derived |
| --- | --- | --- |
| Is a parking spot occupied? | `aircraft_visits` with status `ON_RAMP` and that `parking_spot_code` | `parking_spots.operational_status` only records `AVAILABLE` or `OUT_OF_SERVICE`. Occupancy is never stored on the spot. |
| Where is a vehicle? | The vehicle's `IN_PROGRESS` task and that task's visit | View `service_vehicle_current_status`. |
| Is a worker at work, and on what? | The worker's `IN_PROGRESS` shift and `IN_PROGRESS` task | View `worker_current_status`. |
| How much fuel is in a tank or truck? | The sum of `quantity_delta` in `fuel_inventory_transactions` for that holder | Views `fuel_tank_balances` and `fuel_truck_balances`. |
| Where should an aircraft park? | The parking-preference tables | Advisory only. Dispatchers can assign any available spot. |

### Views

| View | Returns |
| --- | --- |
| `fuel_tank_balances` | Each tank's capacity and unit, `current_quantity` (sum of ledger deltas, `0` with no entries), and `available_capacity` (capacity minus current quantity). |
| `fuel_truck_balances` | The same figures for each fuel truck. |
| `service_vehicle_current_status` | `OUT_OF_SERVICE` if the vehicle is marked so, otherwise `AT_AIRCRAFT` if it has an `IN_PROGRESS` task, otherwise `AVAILABLE`; plus the current task ID and the tail number of the task's visit. |
| `worker_current_status` | Name and role, `is_at_work` (an `IN_PROGRESS` shift exists), and the current `IN_PROGRESS` task's ID and title. |

Fuel balances are operational estimates. A balance can go negative or exceed nominal capacity, and `available_capacity` can be negative. The database does not reject such entries; the values stay visible so that someone reconciles them. Tank and truck capacity is a reference figure, not a ledger limit.

## State machines

| Entity | Normal path | Alternate terminal state | Field rules the database enforces |
| --- | --- | --- | --- |
| Aircraft visit | `EXPECTED` → `INBOUND` → `ON_RAMP` → `DEPARTED`, which keeps its last spot | `CANCELLED` before arrival | `ON_RAMP` requires a spot and an actual arrival time. `DEPARTED` requires actual arrival and departure times. Departure cannot precede arrival, for both estimated and actual times. |
| Service request | `REQUESTED` → `IN_PROGRESS` → `COMPLETED` | `CANCELLED` | `completed_at` is set if and only if the status is `COMPLETED`. |
| Task | `PENDING` → `IN_PROGRESS` → `COMPLETED` | `CANCELLED` | `IN_PROGRESS` requires an assigned worker and `started_at`. `COMPLETED` requires `completed_at`, which cannot precede `started_at`. |
| Worker shift | `SCHEDULED` → `IN_PROGRESS` → `COMPLETED` | `ABSENT` or `CANCELLED` | The scheduled end must follow the scheduled start. `IN_PROGRESS` requires an actual start and no actual end. `COMPLETED` requires both. An actual end requires an actual start. |

The database enforces the allowed values and the field rules in the last column. It does not enforce the order of transitions. The backend services check the current status under a row lock before changing it and return a typed conflict (for example `VISIT_STATE_CONFLICT` or `TASK_STATE_CONFLICT`) when a transition is not allowed.

## Invariants

Each rule below is enforced in the database by a constraint, a partial unique index, or a trigger, except the open-area rule under [Visits and parking](#visits-and-parking), which only the backend service enforces. The backend also checks many of the others before writing so it can return a clear error, but for those the database is the final guard.

### Visits and parking

- An aircraft has at most one active visit (`EXPECTED`, `INBOUND`, or `ON_RAMP`). Partial unique index `aircraft_visits_one_active_per_aircraft_uq`.
- A spot holds at most one `ON_RAMP` visit. Partial unique index `aircraft_visits_one_on_ramp_per_spot_uq`.
- A visit can go `ON_RAMP` only at an existing spot that is `AVAILABLE`. Trigger `validate_visit_parking`.
- A visit needs a spot in an open area: the area and every area above it are active. The backend service enforces this when a visit arrives at or moves to a spot, not a constraint or trigger.
- A spot with an `ON_RAMP` visit cannot be marked `OUT_OF_SERVICE`. Trigger `prevent_occupied_spot_shutdown`.
- Parking areas cannot form a cycle. Trigger `prevent_parking_area_cycle` walks the ancestors with a recursive query. Sibling area names and spot names within an area are unique, ignoring case.

### Services

- A fuel service request (its type has `is_fuel_service`) requires a fuel type, a positive quantity, and a unit. A non-fuel request cannot name a fuel type. Trigger `validate_service_request_fuel_fields`.
- A service type's `is_fuel_service` flag cannot change once requests of that type exist. Trigger `protect_service_type_fuel_flag`.

### Fleet

- A `fuel_trucks` row can exist only for a vehicle whose type has `is_fuel_truck`. Trigger `validate_fuel_truck_type`.
- A vehicle that has fuel-truck details cannot be reclassified to a non-fuel-truck type. Trigger `prevent_fuel_vehicle_reclassification`.

### Tasks and workforce

- A worker has at most one `IN_PROGRESS` task, and a vehicle has at most one `IN_PROGRESS` task. Partial unique indexes `tasks_one_in_progress_per_worker_uq` and `tasks_one_in_progress_per_vehicle_uq`.
- A worker has at most one `IN_PROGRESS` shift. Partial unique index `worker_shifts_one_in_progress_per_worker_uq`.
- A task linked to a service request belongs to that request's visit. If the task's visit is empty, trigger `validate_task_context` fills it in from the request; if the visit differs from the request's, the trigger rejects the row.
- A task can go `IN_PROGRESS` with a vehicle only if that vehicle is `AVAILABLE`, which the same trigger checks.
- A task with no visit or service request is an airport-wide task.

### Fuel ledger

- **Append-only.** Trigger `prevent_fuel_inventory_mutation` rejects every `UPDATE` and `DELETE`. The only exception is an update made by a foreign-key cascade during a natural-key correction. In addition, V3 revokes `UPDATE` and `DELETE` on the table from the application role. Mistakes are corrected with a compensating `ADJUSTMENT`.
- **One holder.** Each entry references exactly one tank or one truck (`num_nonnulls(...) = 1`).
- **Matching fuel and unit.** An entry's fuel type and unit must match its holder's. An entry that references a service request must reference a fuel service of the same fuel type. Trigger `validate_fuel_inventory_transaction`.
- **Signs and required fields by type.**

  | Type | Rule |
  | --- | --- |
  | `OPENING_BALANCE`, `RECEIPT` | `quantity_delta > 0`. |
  | `DISPENSE` | `quantity_delta < 0`, and `service_request_id` is required. |
  | `TRANSFER` | `transfer_group_id` is required. |
  | `ADJUSTMENT` | Non-empty `notes` are required. Either sign is allowed. |
  | All | `quantity_delta <> 0`. |

- **Paired transfers.** A tank-to-truck transfer is written as two `TRANSFER` rows in one transaction: a negative delta on the tank and a positive delta on the truck. Both rows share a `transfer_group_id` drawn from sequence `fuel_transfer_group_id_seq`. The database requires the group ID but does not check that both sides exist; the fuel service writes both rows or neither.
- Every entry records the worker who made it (`recorded_by_worker_id`).

## Concurrency and locking

Every write command runs in one PostgreSQL transaction. That transaction covers the business change, its idempotency record, and any ledger entries.

- The validation triggers lock the rows they read with `FOR UPDATE`: the target spot when a visit goes `ON_RAMP`, the vehicle when a task goes `IN_PROGRESS`, and the tank or truck when a ledger entry is inserted. Concurrent writes against the same spot, vehicle, or fuel holder therefore run one after another.
- The backend repositories lock the rows a command will change before validating its current state. The fuel service locks the tank, the truck (and its vehicle row), the service request, and the recording worker before writing ledger entries. Lock order for each workflow is defined in [API contracts and data flows](api-contract.md).
- The partial unique indexes are the final backstop. If two dispatchers race for the same spot, worker, or vehicle, the second transaction fails and rolls back without a partial effect. A lock timeout or deadlock also rolls back the whole command and is reported as a retryable conflict.

## Identity and sessions

`worker_identities` links an OIDC `(issuer, subject)` pair, which is unique, to one worker. No mutable claim such as an email address is stored. A link is disabled by setting `disabled_at`, not deleted; `updated_by_worker_id` records the worker who made the change, when there was one.

`application_sessions` holds one row per session. Only a keyed hash of the session value is stored. `issued_at` is when the current value was issued, which rotation moves; `created_at` does not change. `absolute_expires_at` is fixed at creation, `last_used_at` drives the idle timeout, `revoked_at` ends the session, and `rotation_required` asks for a new value on the next use. The `csrf_hash` column is required but unused, because the CSRF token is derived from the session value.

The application takes the worker's row lock before it changes that worker's sessions, so creation, rotation, revocation, and deactivation run one at a time. The session rules are in the [security architecture](security.md#3-session-and-token-lifecycle).

## Idempotency records

`idempotency_records` lets a client retry a write command without repeating its effect. The primary key is `(api_version, operation_id, idempotency_key)`. `api_version` is the API major version (such as `v1`), `operation_id` is the OpenAPI operation, and the caller's key is 16–128 characters from `[A-Za-z0-9._:-]`.

How a command uses it (see `JdbcIdempotentCommandExecutor`):

1. Inside the command's transaction, the executor inserts a claim row with `ON CONFLICT DO NOTHING`. While the claiming transaction is still open, a concurrent retry with the same key waits on the uncommitted unique key.
2. If the key already exists, the executor compares `command_fingerprint`. A different fingerprint is a conflict (`IDEMPOTENCY_KEY_REUSED`). A matching one replays the stored `response_status` and `response_body` without running the command again.
3. Otherwise the command runs, and the executor overwrites the claim with the real status, body, and completion time.
4. If the transaction rolls back, the claim disappears with the business change, so a later retry runs normally.

The fingerprint is a lowercase SHA-256 hex digest of the canonical command together with the actor's subject and sorted capabilities.

Retention:

- **Ordinary commands** get `expires_at` at least 24 hours after `completed_at`. `ExpiredIdempotencyRecordCleanup` deletes expired records every hour in batches of 1,000, using the partial index `idempotency_records_expiration_idx`. V4 makes `expires_at` required for these records; the V2 check accepted a `NULL`, because a `NULL` comparison does not fail a `CHECK`.
- **Inventory commands** must set `fuel_transaction_id` to a ledger entry they produced, and their `expires_at` must be `NULL`. They are kept as long as the ledger is. The foreign key uses `ON DELETE RESTRICT`, and ledger rows cannot be deleted anyway.

## Audit events

`audit_events` stores structured security and operational events, separately from diagnostic logs. Each row has a generated event ID, a UTC time, a category and action, and an outcome (`success`, `failure`, or `denied`). The other columns are optional, because an event raised outside a request or without a signed-in worker cannot fill them: request ID, actor subject and worker ID, provider issuer and subject hash, target type and ID, source network class, changed field names with their before and after values, reason, and safe error code.

- **Append-only.** Trigger `prevent_audit_event_mutation` rejects every `UPDATE`, `DELETE`, and `TRUNCATE`, including the table owner's. V5 also revokes those three privileges from the application role.
- **No foreign keys.** `actor_worker_id` is not checked against `workers`, so that recording an event never waits on a locked worker row.
- **Allowlisted values only.** `before_values` and `after_values` hold only explicitly allowlisted fields, never secrets or contact fields. The application is responsible for this; the database checks only that each is a JSON object.

## Application privileges

V3 grants the running application only what it needs. The application role is created outside the migrations and is passed to Flyway as the `applicationRole` placeholder, so its password never appears in source control or in Flyway history. The application reads the placeholder from `FBO_APPLICATION_DATABASE_ROLE`, or else from `FBO_DATABASE_USERNAME`, and uses `fbo_app` if neither is set. In the local Compose database, [an init script](../backend/postgres-init/01-create-runtime-role.sh) creates the role as `fbo_runtime`, separate from the owner `fbo_app` that runs migrations.

The application role can:

- `SELECT`, `INSERT`, `UPDATE`, and `DELETE` on the application tables;
- `SELECT` on the views;
- use the sequences;
- execute the functions.

Default privileges give the role the same access to tables, sequences, and functions created later.

The application role cannot:

- create objects in `public` (`CREATE` on the schema is also revoked from `PUBLIC`);
- access `flyway_schema_history`;
- `UPDATE` or `DELETE` rows in `fuel_inventory_transactions`;
- `UPDATE`, `DELETE`, or `TRUNCATE` `audit_events`;
- `INSERT`, `UPDATE`, `DELETE`, or `TRUNCATE` `role_capabilities`.

## Reference data and airport data

`R__reference_data.sql` seeds generic catalogs that every FBO needs:

| Table | Seeded codes |
| --- | --- |
| `fuel_types` | `JET_A`, `AVGAS_100LL` (both in `US_GALLON`) |
| `aircraft_categories` | `JET`, `TURBOPROP`, `PISTON`, `HELICOPTER` |
| `aircraft_operation_types` | `COMMERCIAL`, `GENERAL_AVIATION`, `MEDICAL`, `MILITARY` |
| `service_types` | `FUEL` (the only fuel service, `US_GALLON`), `GPU`, `LAVATORY`, `PASSENGER_PICKUP`, `PASSENGER_DROPOFF`, `CATERING_PICKUP`, `CATERING_DROPOFF`, `MISCELLANEOUS` |
| `service_vehicle_types` | `FUEL_TRUCK` (the only fuel-truck type), `GPU`, `TUG`, `TOW_VEHICLE`, `LAVATORY`, `OTHER` |
| `roles` | `ADMINISTRATOR`, `DISPATCHER`, `FUEL_MANAGER`, `WORKFORCE_MANAGER`, `OPERATOR`, `VIEWER` |
| `role_capabilities` | Each seeded role's capabilities (see security.md section 4) |

The seed inserts missing rows. For `aircraft_categories`, `aircraft_operation_types`, and `service_types` it does nothing else, so a rerun keeps edits and deactivations made to their seeded rows. For the other catalogs it is an upsert that updates the seeded columns only when they differ. It deletes only a seeded role's capability grants that it no longer lists; codes an airport adds survive. Flyway reruns the file whenever its checksum changes, and a rerun resets any local edits to the other seeded rows' names, descriptions, units, or flags.

Airport-specific data is never seeded: airport settings, parking areas and spots, preferences, customers, aircraft manufacturers, models and aircraft, vehicles, fuel tanks, workers, and shifts. An administrator enters these for each airport.

## Retention

- Visits, service requests, tasks, shifts, and fuel transactions are kept. `RESTRICT` foreign keys stop a referenced row from being deleted. Tables with `is_active` are deactivated instead of deleted.
- The fuel ledger is permanent and immutable, and so are the idempotency records linked to it.
- Audit events are never purged.
- Identity links are disabled, not deleted. Expired and revoked session rows are kept; their cleanup is deferred.
- Ordinary idempotency records are deleted by an hourly job after `expires_at`.
- Formal retention periods have not been set for the MVP.
