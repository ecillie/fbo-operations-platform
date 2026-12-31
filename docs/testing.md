# Testing and pull-request checks

## 1. Purpose and scope

This document defines how FBO Manager verifies architecture, business rules, contracts, security, migrations, and concurrency, and which checks a pull request must pass (GitHub issue [#36](https://github.com/ecillie/FBO_Manager/issues/36)). Each feature issue ships the tests it needs, and CI issues [#26](https://github.com/ecillie/FBO_Manager/issues/26) and [#87](https://github.com/ecillie/FBO_Manager/issues/87) add the remaining gates. Branches, release workflows, versions, and issue closing are covered in [CI and release promotion](ci-promotion.md).

Testing follows risk, not a target number of tests. Fast unit and component tests cover most behavior. PostgreSQL 18 integration and concurrency tests prove rules that depend on transactions, locks, indexes, constraints, triggers, and views. A small end-to-end suite proves the assembled frontend, backend, and database work together.

## 2. Verification layers

| Layer | Scope and tools | Required coverage / execution |
| --- | --- | --- |
| Backend unit | Pure domain objects, policies, normalization, state machines, application orchestration with ports faked; JUnit 5 and assertion/test-double libraries supplied by Spring Boot | Every PR; no Spring context or database. Branch cases include valid, invalid, boundary, and compensating behavior. |
| Architecture/module | Spring Modulith `ApplicationModules.verify()` plus ArchUnit dependency/layer rules from the [backend design rules](../backend/README.md#design-rules) | Every PR; fails cycles, internal-package access, controller-to-repository coupling, domain framework leakage, or forbidden module dependency. |
| PostgreSQL integration | Repository adapters, migrations, constraints, indexes, triggers, views, transactions, query shape; Testcontainers with pinned PostgreSQL 18 | Every backend PR. No H2/SQLite substitute for accepted database behavior. |
| API/security/contract | Full HTTP serialization, envelopes, validation, auth/CSRF/capabilities, idempotency, status/error mapping, OpenAPI conformance; Spring Boot test server and real PostgreSQL | Every API/backend PR; compare implementation and `contracts/openapi/v1.yaml`. |
| Concurrency | Two or more real database connections/HTTP clients synchronized at contested decision points | Every backend PR for core race cases; repeat enough to detect nondeterminism, with deterministic barriers rather than sleeps. |
| Frontend unit/component | Formatting and state helpers; React Testing Library/Vitest for routes, forms, accessibility, capability rendering, loading/error/conflict/unknown-outcome states; MSW handlers, with request and response bodies checked against the OpenAPI schemas | Every frontend PR in browser-like DOM; test observable behavior rather than component internals. |
| Browser end-to-end | Built `fbo-web`, built `fbo-api`, PostgreSQL 18, a pinned local Keycloak with synthetic users, and Playwright on Chromium | Every browser flow on every PR that changes the frontend, backend, or contract. No real identity-provider credentials. |
| Performance/reliability | Representative PostgreSQL dataset, 50 simulated authenticated users, dependency failure, graceful drain, and query-plan checks | Scheduled, and before a release when affected; baseline evidence kept with commit and run metadata. |
| Manual exploratory/accessibility/security | Human review of usability, keyboard/screen-reader behavior, and threat-model changes | Local full stack built from the release branch; supplements but never replaces automated rules. |

From `frontend/`, `pnpm verify` runs the component tests with coverage and then, only if they pass, the browser flows. **A local run of the browser flows destroys and recreates this repository's development database.** The [frontend guide](../frontend/README.md#browser-tests) lists what it needs.

An end-to-end test does not replace a focused unit or PostgreSQL test. A mocked repository cannot prove a partial unique index, transaction rollback, or row lock. A snapshot cannot prove accessible names, keyboard behavior, or correct API errors.

## 3. Business-rule and state-machine test map

| Rule/workflow | Unit | PostgreSQL integration / concurrency | API/security | Frontend / E2E |
| --- | :---: | :---: | :---: | :---: |
| Airport singleton, IANA timezone, UTC/local DST boundaries | ✓ | singleton/check/migration and time-boundary queries | validation/error format | scheduling display/input across skipped/repeated local times |
| Parking hierarchy has no cycles; spot/category preferences guide but do not prohibit overrides | policy | recursive trigger/query, cycle rollback | capability + reason for override | hierarchy editor and override warning/reason |
| One active visit per aircraft; visit transitions `EXPECTED → INBOUND → ON_RAMP → DEPARTED`, with valid cancellation | transition policy | partial unique index, transition transaction, competing visits | success, invalid transition, not-found, idempotency | turnaround happy path and conflict refresh |
| One `ON_RAMP` aircraft per spot and arrive/park is atomic | lock/order policy | two-client race has one commit; losing visit/spot unchanged | `409 PARKING_SPOT_OCCUPIED`, replay behavior | two-user conflict recovery in critical E2E |
| Fuel service requires compatible type, positive decimal quantity, and unit | validation/policy | checks/FKs/precision | `400` shape vs `422` compatibility | form validation and server-error focus |
| Service request and pending task are created atomically | orchestration | forced second-write failure leaves neither; idempotent replay creates once | response envelope/error | request creation reflected in dashboard |
| Vehicle type/fuel-truck subtype compatibility; operational state is derived | policy | constraints/views | validation/compatibility response | available-resource choices refresh |
| One in-progress task per worker and vehicle; dispatch/start atomic | transition/eligibility | synchronized worker and vehicle races; no partial assignment | `409` codes, capabilities, idempotency | dispatcher conflict and authoritative refresh |
| One in-progress shift per worker; at-work status derived | transition policy | partial index/view, concurrent start | workforce role boundaries | scheduling/attendance status |
| Fuel transaction references exactly one holder and is append-only | ledger policy | check constraints; update/delete rejection | no update/delete contract | immutable history display |
| Receipt positive, dispense negative/link to request, adjustment nonzero/reasoned | sign/reason policy | constraints/triggers and audit transaction | capability/error/idempotency | entry and reconciliation error states |
| Tank-to-truck transfer creates equal/opposite entries or neither | transfer calculation | forced failure/race proves atomic pair and group; one replay effect | unknown-outcome retry and conflict | transfer completion/history E2E |
| Estimated balances may be outside nominal range and remain visible | display/policy | balance views with negative/over-capacity history | response decimal strings | anomaly presentation without blocking |
| Current worker/vehicle/dashboard state is one bounded snapshot | projection mapping | one snapshot, query-count/N+1, bounds/truncation/indexes | schema/pagination/freshness | visible-page 10-second poll, hidden pause, resume |
| Active linked worker and current capabilities control every protected action | auth policy | session/identity/role transaction | `401`/`403`, expiry/revocation/inactive/live role change/CSRF | sign-in/out, forbidden route/action, session expiry |
| Required audit and idempotency evidence commits with sensitive changes | orchestration | audit failure rolls back change; key/fingerprint races; retention job boundaries | request/replay headers and safe errors | explicit retry after simulated response loss |

Every state machine is also tested for terminal-state immutability, missing timestamps, invalid backward or skipped transitions, current-state conflict, and retained history. Every regression fix starts with a test that fails for the reported behavior at the lowest layer that can prove it.

## 4. Test data and isolation

- Builders and scenario fixtures use named defaults, explicit overrides, a fixed or injectable `Clock`, deterministic UUID/random seeds, and unique test identifiers. Tests never depend on wall-clock timing, execution order, or another test's IDs.
- Unit and component tests own their state in process. PostgreSQL integration classes use a fresh database/schema, or transaction rollback only where rollback cannot mask commit, trigger, connection, or concurrency behavior. Concurrency, API, and E2E tests commit their fixture setup and clean up explicitly or use a disposable database.
- CI runs PostgreSQL 18 from a repository-pinned image digest. Tests apply the real Flyway migrations from an empty database, never ORM auto-DDL or a parallel test-only schema.
- Fixture data is separate from application reference seed data. Reference seeds are rerun to prove they are idempotent.
- Parallel tests use independent databases/schemas and framework-allocated ports. Concurrency contenders synchronize on latches or test barriers with bounded timeouts, never sleeps.
- Fixtures use synthetic people, contacts, aircraft, and identity subjects. Real operational data, tokens, backup contents, and secrets never appear in fixtures or snapshots, and test failure output follows the same secret/token redaction rule as application logs.

### 4.1 Migration verification

CI performs all of these checks:

1. Migrate an empty PostgreSQL 18 database to head and verify the schema objects, constraints, indexes, triggers, views, privileges, and seed rows expected by the [database design](database.md).
2. Rerun the reference-data seeds and prove there are no duplicates or destructive resets.
3. On a release branch, build the previous release's schema and data fixture, apply the new migrations, and run integrity and application smoke tests.
4. Verify released migration checksums are unchanged and that a second concurrent migration runner is serialized by the advisory lock.
5. Fail a migration in a test database and prove the API does not start against a partially applied version.

Migrations are forward-only. Released migrations are never edited and there are no down migrations; a mistake is fixed with a new migration (or, before release, a recreated ephemeral database). Schema changes follow expand/migrate/contract so the code at any release tag works against the schema of the previous tag. A PostgreSQL major upgrade needs its own compatibility plan covering dump/restore or `pg_upgrade`, extensions, drivers, Flyway, queries, and performance.

## 5. Coverage and flaky tests

Coverage is a backstop, not proof of correctness. CI enforces the frontend threshold: `pnpm coverage` fails below it. CI does not measure backend coverage yet, so the backend thresholds are not enforced.

- at least 90% line and 85% branch coverage for backend domain and application packages combined;
- at least 80% line and 75% branch coverage for backend code overall, excluding generated code, records with no behavior, and configuration explicitly excluded in the build;
- at least 80% line and 75% branch coverage for frontend source containing behavior, excluding generated OpenAPI types and static entry wiring; and
- an enumerated test for every accepted state-transition edge, seeded role/capability row, required audit family, and explicit concurrency case named in the feature issues.

The thresholds apply to repository totals once the baseline implementation lands and may ratchet upward. New or changed critical code meets the critical threshold even while the repository baseline is lower. Exclusions are committed, narrow, and reviewed; no pull request lowers a threshold to pass.

Flaky tests are defects. CI retries infrastructure setup only when the test itself did not start; it never reruns a failed assertion to turn a check green. A quarantined test needs an owner, a linked issue, an expiry of at most seven days, and an equivalent risk control before merge.

## 6. Pull-request checks

| Gate | Required behavior |
| --- | --- |
| Source hygiene | Repository formatting, frontend/backend lint, Java compiler warnings/static analysis, TypeScript strict typecheck, generated-file consistency, and documentation/link/Mermaid checks. |
| Reproducible dependencies | Maven Wrapper and pinned plugin/dependency rules; package-manager frozen lockfile. CI fails on uncommitted lockfile or generated OpenAPI client drift. |
| Architecture and tests | Backend unit/module/architecture, PostgreSQL integration, API/security/contract, concurrency, frontend unit/component/accessibility, and browser suites. |
| Database/API | Empty and prior-version migration checks, seed rerun, OpenAPI lint, implementation conformance, examples, generated-client build, and breaking-change comparison against the PR base (`Dev` for feature PRs, `Prod` for release compatibility). |
| Security/supply chain | Secret scan over history and diff, dependency vulnerability review, static security analysis, license allowlist, and least-privilege workflow check. |
| Build | Frontend and backend production packages build from the reviewed commit. CI never runs with secrets in an untrusted fork context. |

All required checks must pass on the current head. [CI and release promotion](ci-promotion.md#not-set-up-yet) lists which of these gates exist today; issues #26 (with `Dev` branch protection) and #87 add the rest.

While the project has one developer, feature PRs into `Dev` have no review gate: they merge once their checks pass, so the checks carry the review. The release PR from `Release-x.x.x` into `Prod` is the human checkpoint. Before merging it, the developer reviews the release diff for scope, tests, migrations, security, and documentation, and confirms that all checks pass on the release branch, the migrations apply cleanly to an empty database and to the previous release's schema, and the critical browser and API flows pass against the local full stack built from the release branch. Security, database, identity, and fuel-ledger changes carry explicit risk notes into that review.

When a second qualified contributor joins, branch protection requires at least one approval from someone other than the author, dismisses approval on material new commits, and uses `CODEOWNERS` for the sensitive paths. Conversations must be resolved before merge, and administrators do not bypass required checks for convenience.

## 7. Supply-chain controls

- Dependabot or an equivalent bot proposes Maven, npm, GitHub Action, and pinned service-image updates. Lockfiles and wrappers are committed; floating `latest` dependencies, actions, and images are prohibited.
- Third-party CI actions are pinned to commit SHAs. Workflows default to read-only contents and grant job-specific permissions. Fork PRs receive no secrets. Workflows that write use a short-lived [GitHub App token](ci-promotion.md#github-app), not a personal access token.
- A maintained secret scanner, Java/JavaScript dependency vulnerability scanner, and static security analysis run in CI. A release has no unresolved critical vulnerability, and no known-exploited or high vulnerability without a time-bound, owner-approved exception and compensating control.
- License checks allow approved permissive licenses and fail on unknown or denied/copyleft obligations pending review. A package's source, provenance, and license are reviewed before it is added.
- Secrets are never printed; protected output is masked and log redaction is tested. A committed secret is revoked or rotated even if the commit is later removed.

Tools may change as long as the control and its failure behavior stay equivalent. Issues #26 and #87 record the exact workflow names, status-check identifiers, scanner versions, severity policy, and exception owners.

## 8. Documentation change rules

A code PR updates the architecture documentation in the same change when it alters any of these:

- system/container/component boundary or permitted dependency direction;
- identity provider/session/token/CSRF model, role capability, audit semantics, trust boundary, data classification, or secret path;
- API major conventions, data representation, idempotency, error model, transaction boundary, lock order, or current-state freshness;
- database source-of-truth rule, schema invariant, state machine, authoritative/derived field, migration ownership, or retention;
- runtime/PostgreSQL major, configuration or secret boundary, port, or resource/health contract;
- log/audit separation or data-access policy; or
- required test/review/security gate, branch or release flow, or the forward-only migration rule.

Update the relevant guide, the [architecture summary](architecture.md), and Mermaid sources as applicable. CI link and Mermaid checks catch stale references; the developer checks semantic consistency.

## 9. Intentional MVP compromises

- The system runs only in CI and on the local full stack; nothing is deployed.
- Every browser flow runs on every PR that changes the frontend, backend, or contract, on Chromium only. Performance and fault suites run on a schedule and on `Release-x.x.x` branches, according to risk, because they are slower.
- Feature PRs merge into `Dev` without human review while the project has one developer; the release PR into `Prod` is the review point.
- Coverage thresholds target behavior-bearing code and enumerated critical cases rather than 100% of generated or configuration code.

These compromises hold only while the MVP scale and quality targets remain valid. Evidence of a missed target opens a new issue and, when a major choice changes, an update to the affected guide.
