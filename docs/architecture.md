# FBO Manager MVP Architecture

This is the entry point for the FBO Manager MVP architecture. Accepted decisions are in the [ADR index](architecture/decisions/README.md). Details live in these guides:

- [API contracts and operational data flows](architecture/api-contracts-and-data-flows.md)
- [Security architecture and threat model](architecture/security.md)
- [Testing, CI/CD, and release strategy](architecture/testing-and-release.md) and [CI and releases](ci-cd.md)
- [Database design](database.md)
- [Backend module boundaries](../backend/README.md#module-boundaries)

## 1. Purpose and scope

The MVP serves one FBO at one airport. Its users are named FBO staff working in a browser. It runs locally and in CI only.

It covers:

- one airport configuration and its timezone;
- customers, aircraft reference data, operational classifications, and physical aircraft;
- aircraft visits from expected arrival through departure or cancellation;
- nested parking areas and spots, and assignment of an on-ramp aircraft to one available spot;
- service requests per visit, including fuel quantities and units;
- service vehicles and fuel trucks, fuel tanks, and an auditable inventory ledger for tanks and trucks;
- workers, roles, and shifts, with derived at-work status;
- airport-wide and aircraft-related tasks with worker and vehicle assignment; and
- current-state views for the ramp board.

Out of scope: deployment and hosted environments ([ADR 0009](architecture/decisions/0009-release-branches-without-deployment.md)); more than one airport; billing, invoicing, payments, and accounting exports; flight tracking, weather, NOTAM, and fuel-vendor integrations; customer portals; native mobile clients and offline operation; analytics, forecasting, and data warehouses; multi-zone high availability and point-in-time recovery; and automated parking or dispatch decisions that an authorized user cannot review or override. A future native client would reuse the backend API and needs its own architecture decision.

## 2. Drivers

1. **Correctness over write availability.** A conflicting assignment or inventory movement is rejected, not accepted into inconsistent state.
2. **PostgreSQL is the source of truth.** Current state is derived from authoritative records, constraints, and transactions, not duplicated flags.
3. **Critical writes are atomic.** Parking assignment, visit transitions, worker and vehicle dispatch, and fuel movements each commit in one transaction.
4. **History is retained.** Completed visits, services, tasks, shifts, and fuel transactions are never destroyed by normal workflows.
5. **Fuel inventory is auditable.** It is an append-only ledger; corrections are compensating entries.
6. **One time convention.** Timestamps are stored in UTC and shown in the configured airport timezone.
7. **Keep it simple.** One backend and one PostgreSQL database. No message broker, microservices, analytics store, or distributed cache until a workflow or measured target needs one.

When qualities conflict the order is: operational correctness, then security and auditability, then recoverability and availability, then performance and usability, then implementation convenience.

## 3. Actors

These are responsibilities, not roles. A configured role may combine them; the seeded roles and capabilities are in [security](architecture/security.md#4-roles-and-capabilities). Authorization uses explicit capabilities, never a job title sent by the client.

| Actor | Responsibilities |
| --- | --- |
| Administrator | Airport, reference data, users, roles, parking, fleet, and fuel holders. |
| Manager | Supervision, exceptions, controlled overrides, audit and history review. |
| CSR/dispatcher | Visits, parking assignment, service requests, task dispatch. |
| Line-service worker | Own assigned tasks and permitted service updates. |
| Fueler | Fuel transfers and dispenses with inventory evidence. |
| Read-only user | Monitors the ramp board, queues, fleet, staffing, and inventory. |

## 4. Core workflows

Uniqueness, state-machine, and ledger rules are in the [database design](database.md). Transaction boundaries, lock order, and conflict responses are in [API contracts §7](architecture/api-contracts-and-data-flows.md#7-critical-operational-sequences). The rules below are the ones not stated there.

**Aircraft turnaround.** The dispatcher identifies or creates the customer, model, and aircraft, then schedules an `EXPECTED` visit with estimated times and adds any service requests. The visit becomes `INBOUND` on approach. The system recommends compatible available parking from category preferences, and the dispatcher selects or overrides. Arrival records the actual time and moves the visit to `ON_RAMP` together with the parking assignment. Departure records the actual time, moves the visit to `DEPARTED`, and releases the spot.

- An out-of-service or occupied spot cannot be assigned.
- Estimated and actual departure times cannot precede their arrival times. `ON_RAMP` requires an actual arrival and a spot; `DEPARTED` requires actual arrival and departure.
- An invalid transition is rejected without rewriting timestamps. A cancelled visit keeps its history and releases nothing it did not hold.
- A manual parking override needs an authorized actor and is audited.

**Fuel fulfillment.** A fuel service request carries fuel type, positive quantity, and unit, and gets a task for the same visit. An eligible on-shift worker and a compatible available truck are assigned. If the truck needs replenishing, a fueler records a tank-to-truck transfer: a negative tank entry and a positive truck entry with one transfer-group ID. A dispense is a negative truck entry linked to the service request and the acting worker. The request and task then complete with consistent timestamps.

- The service request, the aircraft's requirement, the truck, the tank, and the ledger entries must agree on fuel type and unit. A mismatch rejects the whole operation. There is no automatic unit conversion.
- An estimated balance outside zero to capacity does not reject a valid movement; it stays visible for reconciliation.
- Corrections are compensating adjustments that record a reason and an actor. Adjustments need a restricted capability.

**Workforce dispatch.** A manager schedules a shift. Clock-in records the actual start and makes the worker available. A dispatcher assigns an eligible worker and an optional compatible vehicle to a pending task. Starting the task claims both atomically; completing it records the time and releases them. Clock-out completes the shift once active work is resolved or reassigned.

- A worker has at most one in-progress shift.
- Inactive workers and vehicles get no new assignments. An out-of-service vehicle cannot start a task.
- A service-backed task belongs to the same visit as its service request.
- Assigning an off-shift worker needs an explicit authorized override; there is no silent bypass.

**Airport administration.** An administrator configures the singleton airport and its IANA timezone, then reference catalogs, aircraft models, the parking hierarchy, fleet, tanks, workers, and roles. Records that should no longer be selected are deactivated, and history keeps resolving its original references.

- Used reference or operational records are never hard-deleted. Unsafe deletion or incompatible reclassification is rejected.
- An occupied spot cannot be taken out of service.
- A natural-key correction, if supported, runs in a controlled transaction and writes an audit record.

## 5. Planning scale and assumptions

| Dimension | Expected | Test headroom |
| --- | ---: | ---: |
| Concurrent authenticated staff | 25 | 50 |
| Aircraft visits per day | 100 | 500 |
| Service requests per day | 500 | 2,500 |
| Tasks per day | 1,000 | 5,000 |
| Parking spots, active workers, active vehicles (each) | 100 | 500 |

Performance tests also load at least one year of visit history and enough fuel transactions to exercise holder history and balances. A result reports the PostgreSQL version, application version, environment, dataset size, percentile, and cache state. One local response time is not evidence.

The system may be used at any hour. There are no offline writes. The airport timezone is set before scheduling begins. Quantities use controlled units and fixed-precision decimals. The legal retention schedule for history is a later decision.

## 6. Quality targets

| Attribute | MVP target | Verified by |
| --- | --- | --- |
| Consistency | Concurrent assignment of one spot, worker, or vehicle: exactly one commits; the other gets a conflict and no partial change. | PostgreSQL concurrency tests |
| Inventory correctness | Every accepted movement appears exactly once; transfers commit both sides or neither. | Concurrent ledger and rollback tests |
| Idempotency | A retried fuel write has one inventory effect and returns the original result or a clear conflict. | API and ledger-history test |
| Read latency | p95 below 500 ms at 25 concurrent users. | Repeatable load test, representative data |
| Write latency | p95 below 1 s at 25 concurrent users, without lock contention. | Repeatable load test |
| Dashboard freshness | Committed state visible within 15 s (10 s polling, [ADR 0003](architecture/decisions/0003-api-contracts-and-operational-data-flows.md)). | End-to-end refresh test |
| Graceful failure | PostgreSQL down during a write: safe failure, traceable error, no partial state. | Dependency-failure test |
| Authentication | Unauthenticated or expired call gets 401 and no data. | API security test |
| Authorization | Missing capability gets 403; sensitive attempts are traceable. | Capability-matrix test |
| Secret protection | No credentials, tokens, secrets, raw SQL, or stack traces in logs or client errors. | Error-path tests, log inspection |
| Auditability | Fuel adjustments, dispatch overrides, and security/configuration changes keep actor, UTC time, action, target, result, and reason. | Audit-event test |
| Time correctness | Schedules across midnight and DST keep UTC order and correct airport-local boundaries. | Timezone-boundary tests |
| Contract stability | Undocumented breaking API changes are caught before merge. | OpenAPI diff in CI |
| Reproducibility | Pinned dependencies and ordered migrations build a working system from documented commands. | Clean-environment CI job |
| Accessibility | Core browser workflows meet WCAG 2.2 AA expectations. | Automated checks plus keyboard/screen-reader review |

Availability (99.5%), RPO (24 hours), and RTO (four hours) are deferred with deployment. A target may change after pilot measurement if the change records the evidence, the operational impact, the affected issues, and the approving decision. Unmeasured claims are risks, not met requirements.

## 7. System context and containers

```mermaid
flowchart LR
    staff["FBO staff"] -->|"HTTPS"| spa["Browser SPA<br/>React + TypeScript"]
    spa -->|"same-origin HTTPS/JSON<br/>session cookie only"| api["Backend API<br/>Java 25, Spring Boot 4.1"]
    api -->|"SQL"| db[("PostgreSQL 18")]
    api <-->|"OIDC code flow + PKCE"| idp["OIDC provider<br/>(external)"]
```

The browser, like any future native client, is untrusted. The backend repeats every authorization and business-rule check and is the only writer of operational data. No client talks to the database directly. The OIDC provider is needed only for new logins; ordinary requests check local session state.

## 8. Application structure

**Frontend.** A React 19.2 and TypeScript 6 SPA built with Vite 8.1, organized by capability over shared shell, design-system, API-client, and test-support layers. TanStack Query owns server state, React Hook Form owns form state, and the URL owns navigation and filter state. The browser never owns roles, availability, balances, or workflow state. `frontend/` currently holds only its README. See [ADR 0001](architecture/decisions/0001-frontend-application-architecture.md).

**Backend.** A synchronous Java 25 and Spring Boot 4.1 modular monolith verified by Spring Modulith. Shared modules are `shared`, `persistence`, and `web`; capability modules are `administration`, `aircraft`, `fleet`, `fuel`, `operations`, `parking`, `services`, `tasks`, `visits`, and `workforce`. A module's public API is its root package and everything under `internal/` is private, repositories included. Application services own use-case orchestration, transactions, and domain errors. The module list, allowed dependencies, and cross-module access types are in [backend/README.md](../backend/README.md#module-boundaries); the decision is [ADR 0002](architecture/decisions/0002-backend-application-architecture.md).

## 9. Identity and security

Login is delegated to an OIDC provider ([ADR 0004](architecture/decisions/0004-delegated-identity-and-capability-authorization.md)). The backend links an exact issuer and subject to an active worker, discards provider tokens, and issues a revocable opaque session in an `HttpOnly` cookie; unsafe methods also need CSRF validation. Every endpoint except health probes is authenticated, and capabilities and active-worker state are checked server-side on each request. Sensitive actions write append-only audit events separate from logs. Roles, sessions, rate limits, secrets, the administrator bootstrap, and the threat model are in [security](architecture/security.md).

## 10. API conventions

The API is versioned under `/api/v1` and documented in OpenAPI, with shared success and error envelopes and bounded, paginated collections. Writes that could duplicate an operational or inventory effect require an `Idempotency-Key`, and the outcome commits in the same transaction as the effect. The ramp board reads one dashboard projection composed from authoritative tables in a single snapshot. Details are in [API contracts and operational data flows](architecture/api-contracts-and-data-flows.md) and [ADR 0003](architecture/decisions/0003-api-contracts-and-operational-data-flows.md).

## 11. Data

PostgreSQL 18 holds all operational state. The schema is owned by ordered Flyway migrations in [`backend/src/main/resources/db/migration`](../backend/src/main/resources/db/migration). Worker, vehicle, parking, and inventory status are derived from records rather than edited directly. Tables, constraints, state machines, and business rules are in the [database design](database.md).

## 12. Testing and releases

Verification is layered: unit tests, module-boundary tests, PostgreSQL migration and repository tests, API/security/OpenAPI tests, real-database concurrency tests, and, once the frontend exists, component, accessibility, and browser tests ([ADR 0007](architecture/decisions/0007-layered-verification-and-immutable-promotion.md)). Code moves `feature -> Dev -> Release-x.x.x -> Prod`; a person merges into `Prod`, which tags the release and deploys nothing ([ADR 0009](architecture/decisions/0009-release-branches-without-deployment.md)). See [testing and release](architecture/testing-and-release.md) and [CI and releases](ci-cd.md). When a change alters an architectural rule, the docs change in the same PR ([rules](architecture/testing-and-release.md#8-documentation-change-rules)).

## 13. Deferred

[ADR 0009](architecture/decisions/0009-release-branches-without-deployment.md) defers hosted environments, infrastructure code, container images and registries, managed PostgreSQL, managed telemetry and alerting, backups and restore exercises, DNS/TLS, and go-live. [ADR 0005](architecture/decisions/0005-portable-single-region-container-deployment.md) (hosting) and [ADR 0006](architecture/decisions/0006-managed-telemetry-and-tested-backup-recovery.md) (telemetry and recovery) record that design for later. Bringing deployment back needs a new ADR.

These application rules still apply to the code now:

- configuration comes from environment variables, and secrets are never committed;
- a private management port serves liveness and readiness probes; readiness includes the database, liveness does not;
- shutdown stops taking work, drains in-flight work, and closes database connections;
- Flyway runs as a separate run mode, never at application startup;
- migrations are forward-only: released migrations are never edited and there are no down migrations;
- logs are structured JSON with an allowlist and redaction; and
- audit events are stored in PostgreSQL, separate from logs.

Also deferred: push updates beyond polling, multi-zone availability and point-in-time recovery, native or offline clients, and a legal retention schedule.

## 14. Risks

| Risk | Response |
| --- | --- |
| OIDC provider outage or a compromised account | Existing sessions do not call the provider and new logins fail safely. MFA, exact subject links, local revocation, and a 12-hour absolute session lifetime limit exposure. |
| Concurrent writes or an unknown client outcome | Constraints, locks, and atomic transactions plus persisted idempotency: one result commits and a retry replays it. |
| Nothing proves the system runs outside a developer machine and CI | Accepted for now. The rules in section 13 keep a later deployment possible. |
| Initial capacity settings are wrong | Run the headroom profile locally and tune settings without weakening correctness or security targets. |
