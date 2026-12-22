# ADR 0002: Backend application architecture and dependency boundaries

- **Status:** Accepted
- **Date:** 2026-08-09
- **Decision owners:** FBO Manager architecture contributors
- **Tracking issue:** [#31](https://github.com/ecillie/FBO_Manager/issues/31)
- **Related issues:** [#6](https://github.com/ecillie/FBO_Manager/issues/6), [#7](https://github.com/ecillie/FBO_Manager/issues/7), [#8](https://github.com/ecillie/FBO_Manager/issues/8), [#10](https://github.com/ecillie/FBO_Manager/issues/10), [#11](https://github.com/ecillie/FBO_Manager/issues/11), and [#12](https://github.com/ecillie/FBO_Manager/issues/12)

> **Amended 2026-12-22:** the module layout was refined. The single `platform` module was split into `shared`, `persistence`, and `web`, and each capability module now publishes its API from its root package with a flat `internal/` package. The decision is otherwise unchanged.

## Context

FBO Manager needs one backend for the single-airport MVP. It serves the browser API, enforces authorization and business workflows, preserves operational history, and coordinates concurrency-sensitive PostgreSQL writes. The [MVP architecture](../../architecture.md), the [database design](../../database.md), and the [Flyway baseline](../../../backend/src/main/resources/db/migration/V1__baseline_schema.sql) set the constraints:

- PostgreSQL is authoritative, and one backend application with one database is preferred.
- Parking assignment, visit transitions, worker and vehicle dispatch, and fuel movements are transactional. Competing writes produce an explicit conflict and never partial state.
- Fuel inventory is an append-only ledger, and a paired transfer commits both entries or neither.
- Database constraints and triggers are defense in depth. They do not replace application workflow rules.
- HTTP clients are untrusted.
- At 25 concurrent users, normal reads must stay under 500 ms and normal writes under 1 s at the 95th percentile.

[ADR 0003](0003-api-contracts-and-operational-data-flows.md) defines the API contract, [ADR 0004](0004-delegated-identity-and-capability-authorization.md) identity and capabilities, and [ADR 0009](0009-release-branches-without-deployment.md) the release flow.

## Decision

### Style and technology

The backend is a synchronous, servlet-based Spring Boot modular monolith: one executable application and one transaction boundary, divided into Spring Modulith modules. Critical cross-module workflows are direct synchronous calls that may share one local PostgreSQL transaction. There is no message broker, no distributed transaction, and no event choreography for critical state. Domain events may be used later for non-critical post-commit reactions.

| Concern | Selection |
| --- | --- |
| Runtime and framework | Java 25 LTS; Spring Boot 4.1.0 through `spring-boot-starter-parent` |
| HTTP | Spring MVC on embedded Tomcat; no WebFlux or reactive return types |
| Modules | Spring Modulith 2.1.0, closed modules with explicit allowed dependencies |
| Build | Maven 3.9.16 through the committed Maven Wrapper (`./mvnw`) |
| Persistence | Spring Data JPA/Hibernate for transactional mapping where it fits; Spring `JdbcClient` for explicit SQL, views, and projections; PostgreSQL JDBC driver; HikariCP |
| Schema | Flyway with handwritten, ordered SQL migrations |
| Configuration and health | Immutable, validated `@ConfigurationProperties`; Actuator liveness and database-aware readiness |
| Tests | Spring Boot Test, JUnit, and PostgreSQL 18 through Testcontainers; no H2 |

Versions come from the Boot and Modulith BOMs, and overriding a managed version needs a recorded reason. Patch updates are routine. Changing the Java LTS line, the Boot minor line, the persistence approach, or the module model needs architecture review.

### Module layout

Every package directly under `com.ecillie.fbomanager` is a closed Spring Modulith module. A module's public API is the set of types in its root package. Everything under `internal/` is private to the module. The current layout and allowed-dependency table are in the [backend README](../../../backend/README.md#module-boundaries).

- `shared` holds value types, domain errors, paging, `ActorContext`/`Capability`, `AirportTime`, and configuration properties. It depends on nothing.
- `persistence` holds database-failure mapping, `DomainFailures`, the idempotent command executor, and `JdbcRows`. `web` holds HTTP envelopes, `ApiException`, paging and idempotency annotations, and request validators. `persistence` depends only on `shared`; `web` depends on `shared` and, for its error handler only, on `persistence`. None of the three contains business rules.
- Capability modules (`administration`, `aircraft`, `parking`, `visits`, `services`, `fleet`, `fuel`, `workforce`, `tasks`, `operations`) publish `XService`, `XModels`, and, where other modules need them, `XResourceAccess` or `XQueries` from their root package. Repositories, service implementations, and JDBC adapters (`XRepository`, `DefaultXService`, `JdbcXRepository`) sit flat in `internal/`.
- Repositories are never published. Another module reads through `XResourceAccess`, which takes locks inside the caller's transaction, or `XQueries`, which is read-only.
- The module that owns the business outcome orchestrates it. `visits` coordinates parking, `tasks` coordinates worker and vehicle claims through `workforce` and `fleet`, and `fuel` coordinates a dispense with `services`.
- `operations` is a read-only composition module. It builds the ramp board, queues, current status, and fuel summaries from other modules' `XQueries`. It never writes and never owns a source of truth.

### Dependency rules

1. Controllers bind and validate HTTP input, call one application service, and map the result to a response DTO. They never touch repositories, `EntityManager`, or `JdbcClient`, and they never open transactions.
2. Application services orchestrate the use case, check trusted capability inputs, own the transaction, choose locks, and return immutable results. They depend on their own repositories and on other modules' root-package APIs.
3. Domain types are free of Spring MVC, JPA, configuration, and global clock or actor lookups. Those values arrive as parameters.
4. Repositories return domain or application types. JPA records, Spring Data interfaces, and JDBC rows never leave `internal/` or appear in a module API.
5. Each module declares `@ApplicationModule(type = CLOSED, allowedDependencies = ...)`. Undeclared dependencies, cycles, and access to another module's `internal/` fail the build through `ApplicationModuleStructureTests`.
6. A helper used by one module stays in that module. `shared`, `persistence`, and `web` stay small, stable, and business-neutral.

### Persistence

JPA entities are persistence records, not the domain or API model. Open EntityManager in View is disabled and Hibernate runs with `ddl-auto=validate`. Flyway migrations under `src/main/resources/db/migration` are the only schema source, and applied migrations are immutable. Fuel quantities map to `BigDecimal`, never to binary floating point. Instants are `Instant` and are interpreted in the airport `ZoneId` only at explicit boundaries. Natural keys are normalized in value objects. Every list query is bounded, with explicit filters and sorts, and no operational table gets an unbounded `findAll`. Known constraint names and SQLSTATE classes become stable domain errors at the adapter.

### Transactions and locking

A public application-service method is the unit of work. It carries `@Transactional` with `REQUIRED` propagation, joins any outer transaction, commits once on success, and rolls back on any exception. Repository write and lock methods run with `MANDATORY` propagation and never commit. Core workflows do not use `REQUIRES_NEW`, nested transactions, or self-invocation. No network call or user interaction happens while a transaction is open. Spring's transaction manager is the only unit-of-work abstraction.

Services lock contested rows before deciding on them. Rows of one kind are locked in ascending normalized key order, and each workflow fixes the order across kinds: aircraft before inserting a visit; parking spots, then visits, for arrival or reassignment; the worker and shift for shift start; workers, then vehicles, then tasks for task start or reassignment; the holder row for each fuel entry; both holders in canonical order for a transfer. Deadlocks, lock timeouts, serialization failures, and final uniqueness races become traceable conflicts. A fuel entry is not rejected because the resulting estimate is negative or above nominal capacity.

### Errors and results

Request DTOs use Bean Validation for structure. Services repeat business and authorization checks. Expected failures use the closed unchecked `DomainException` hierarchy in `shared` (validation 422, not found 404, conflict 409, unauthenticated 401, forbidden 403, dependency unavailable 503, unexpected 500). Each error carries a stable code and safe details, and never SQL, credentials, or stack traces. One global handler in `web` maps every failure to the ADR 0003 error envelope. Services return immutable records, never `ResponseEntity`, entities, or Spring Data `Page`. `Optional` is used only for normal lookups, and a required missing resource becomes a not-found error.

### Configuration and cross-cutting concerns

Configuration is typed, immutable, and validated at startup from the environment. Feature code never calls `System.getenv` or scatters `@Value`. The application provides one UTC `Clock` and airport `ZoneId`, request correlation IDs, structured redacted logs, liveness that ignores PostgreSQL, readiness that checks it, and graceful shutdown. Middleware sets context but never queries repositories or makes business authorization decisions.

## Consequences

### Benefits

- One application and one database keep critical cross-module workflows as ordinary ACID transactions.
- Closed modules and root-package APIs make dependencies explicit, and Spring Modulith fails the build when they are broken.
- Separate domain, HTTP, and persistence types keep schema and ORM details out of the API.
- Flyway preserves the PostgreSQL enums, constraints, triggers, partial indexes, functions, and views the design depends on.
- Disabling Open EntityManager in View keeps query ownership and transaction scope visible.

### Costs and risks

- Mapping between persistence, domain, and HTTP types is deliberate duplication.
- Spring proxy transaction behavior (self-invocation, flush timing, rollback) is easy to misread, so rollback tests must cover it.
- An overly broad root-package API would keep the coupling under another name. `XResourceAccess` and `XQueries` must stay narrow.
- A flat `internal/` package relies on naming and review to keep controllers, services, and repositories apart.
- One process and one database mean a defect can affect the whole backend. That is accepted at MVP scale.
- Pessimistic locks add latency under contention. Lock order, short transactions, and concurrency tests must hold the performance targets.

## Rejected alternatives

| Alternative | Reason not selected for the MVP |
| --- | --- |
| FastAPI or NestJS | Either could work. The Spring stack gives transactions, configuration, health, dependency management, and module enforcement in one ecosystem. |
| WebFlux and R2DBC | The workload is modest and the dependencies block. Reactive code adds transaction and debugging complexity without a measured need. |
| Microservices | Distributed transactions, network failures, and extra operations add risk without scale or organizational pressure. |
| Global technical-layer packages | Application-wide `controller`, `service`, and `repository` packages hide capability ownership. |
| Controllers calling repositories, or Spring Data REST | They bypass orchestration, authorization, transaction ownership, and error translation. |
| JPA entities as domain and response models | Annotations, lazy relations, and schema shape would leak across boundaries. |
| Hibernate-generated schema or `ddl-auto=update` | The schema needs reviewed SQL for enums, triggers, views, partial indexes, and named constraints. |
| Spring Data JDBC only, jOOQ everywhere, or raw JDBC everywhere | Each is credible, but each brings extra code generation or repetitive mapping. JPA plus explicit `JdbcClient` SQL fits the MVP. jOOQ may be revisited. |
| H2 for repository tests | It cannot verify PostgreSQL locks, partial indexes, enums, triggers, views, or SQLSTATEs. |
| Asynchronous events for critical state, or a custom unit-of-work layer | Parking, dispatch, visit, and paired fuel writes must be atomic, and Spring transactions already supply the semantics. |

## Compliance and revision

Backend reviews check that versions follow the policy above; `ApplicationModuleStructureTests` passes and every module is closed with declared dependencies; controllers do not own transactions or touch repositories; service methods own transactions and rollback is tested; repositories return domain or application types; Open EntityManager in View and schema mutation are off; Flyway rebuilds the full schema from empty; locks follow the documented order; concurrency tests prove one winner and one clear loser for parking, task claims, shifts, and other active-state rules; paired fuel transfers roll back completely; and persistence tests run on PostgreSQL 18.

A later ADR may revise a technology or boundary when evidence shows it fails a quality target or costs too much to maintain. That ADR must state the migration impact, the affected module contracts, and the transaction and locking changes.
