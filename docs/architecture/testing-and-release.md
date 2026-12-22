# Testing, CI/CD, and Release Strategy

## 1. Purpose and scope

> **Scope change (2026-12-22):** [ADR 0009](decisions/0009-release-branches-without-deployment.md) removes deployment from the MVP and replaces the branch and promotion flow. Sections 6, 8, 9, and 11 describe the current flow; references to NonProd, signed images, and production deployment elsewhere in older records are deferred.

This document defines how FBO Manager verifies architecture, business rules, contracts, security, migrations, concurrency, and release safety for GitHub issue [#36](https://github.com/ecillie/FBO_Manager/issues/36). [ADR 0007](decisions/0007-layered-verification-and-immutable-promotion.md) controls verification and immutable artifacts; [ADR 0008](decisions/0008-environment-aligned-branch-promotion.md) controls branch, solo-review, and environment-promotion behavior. Backend test issue [#25](https://github.com/ecillie/FBO_Manager/issues/25) and CI issue [#26](https://github.com/ecillie/FBO_Manager/issues/26) implement the backend and pipeline requirements.

Testing follows risk, not a target number of tests. Fast unit and component tests explain most behavior; PostgreSQL 18 integration and concurrency tests prove rules that depend on transactions, locks, indexes, constraints, triggers, and views; a small critical-path end-to-end suite proves that assembled deployable units work together.

## 2. Verification layers

| Layer | Scope and tools | Required coverage / execution |
| --- | --- | --- |
| Backend unit | Pure domain objects, policies, normalization, state machines, application orchestration with ports faked; JUnit 5 and assertion/test-double libraries supplied by Spring Boot | Every PR; no Spring context or database. Branch cases include valid, invalid, boundary, and compensating behavior. |
| Architecture/module | Spring Modulith `ApplicationModules.verify()` plus ArchUnit dependency/layer rules from [ADR 0002](decisions/0002-backend-application-architecture.md) | Every PR; fails cycles, internal-package access, controller-to-repository coupling, domain framework leakage, or forbidden module dependency. |
| PostgreSQL integration | Repository adapters, migrations, constraints, indexes, triggers, views, transactions, query shape; Testcontainers with pinned PostgreSQL 18 | Every backend PR. No H2/SQLite substitute for accepted database behavior. |
| API/security/contract | Full HTTP serialization, envelopes, validation, auth/CSRF/capabilities, idempotency, status/error mapping, OpenAPI conformance; Spring Boot test server and real PostgreSQL | Every API/backend PR; compare implementation and `contracts/openapi/v1.yaml`. |
| Concurrency | Two or more real database connections/HTTP clients synchronized at contested decision points | Every backend PR for core race cases; repeat enough to detect nondeterminism, with deterministic barriers rather than sleeps. |
| Frontend unit/component | Formatting and state helpers; React Testing Library/Vitest for routes, forms, accessibility, capability rendering, loading/error/conflict/unknown-outcome states; MSW generated/validated against OpenAPI examples | Every frontend PR in browser-like DOM; test observable behavior rather than component internals. |
| Browser end-to-end | Built `fbo-web`, built `fbo-api`, PostgreSQL 18, deterministic test OIDC adapter, and Playwright against a real supported browser | Critical smoke paths on every PR after lower layers; complete critical workflow suite on `Release-x.x.x` candidates. No provider production credentials. |
| Performance/reliability | Representative PostgreSQL dataset, 50 simulated authenticated users, dependency failure, graceful drain, and query-plan checks | Scheduled and before a release when affected; baseline evidence retained with artifact/environment metadata. |
| Manual exploratory/accessibility/security | Human review of usability, operational recovery, keyboard/screen-reader behavior, and threat-model changes | Local full stack built from the release branch; supplements but never replaces automated rules. |

An end-to-end test does not replace a focused unit or PostgreSQL test. A mocked repository cannot prove a partial unique index, transaction rollback, or row lock. A snapshot alone cannot prove accessible names, keyboard behavior, or correct API errors.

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

All state transitions also test terminal-state immutability, missing timestamps, invalid backward/skipped transitions, current-state conflict, and retained history. Every regression fix begins with a test that fails for the reported behavior at the lowest layer that can prove it.

## 4. Reproducible test data and isolation

- Builders and scenario fixtures use named defaults, explicit controlled overrides, a fixed/injectable `Clock`, deterministic UUID/random seeds, and unique test identifiers. Tests never depend on wall-clock timing, execution order, or another test's IDs.
- Unit/component tests own their state in process. PostgreSQL integration classes use a fresh database/schema or transaction rollback only when rollback cannot mask commit, trigger, connection, or concurrency behavior. Concurrency/API/E2E tests use committed fixture setup and explicit cleanup or a disposable database.
- CI provisions PostgreSQL 18 from a repository-pinned image digest. Tests apply real Flyway migrations from empty state; they do not build schema through ORM auto-DDL or use the historical test fixture as a parallel runtime path.
- Reference seeds are rerun to prove idempotence. Fixture data is separate from reusable application reference seed data.
- Parallel tests use independent databases/schemas and ports allocated by the test framework. Synchronize concurrency contenders with latches/advisory test barriers and bounded timeouts, never arbitrary sleeps.
- Non-production tests use synthetic people, contacts, aircraft, and identity subjects. Production data, tokens, backup contents, and secrets are prohibited in local/CI fixtures and snapshots.
- Test failure output may include synthetic payloads and query fingerprints but follows the same secret/token redaction rule as production logs.

### 4.1 Migration verification

CI performs all of these checks:

1. Migrate an empty PostgreSQL 18 database to head and verify the schema objects, constraints, indexes, triggers, views, privileges, and seed rows expected from the accepted database design.
2. Rerun approved reference-data seed logic and prove no duplicates or destructive resets.
3. For every release candidate, restore or construct the latest supported prior-release schema/data fixture, apply new migrations, and run integrity plus application smoke tests.
4. Verify released migration checksums are unchanged and a second concurrent migration runner is serialized by the advisory lock.
5. Exercise failure of a migration in a test database and prove the API does not start against a partially unsupported version. Repair with a new migration or recreated ephemeral database, never by editing released history.

Major PostgreSQL upgrades use a separate compatibility plan that tests dump/restore or `pg_upgrade`, extensions, drivers, Flyway, queries, and performance before changing the pinned major.

## 5. Coverage and test-quality gates

Coverage is a backstop, not proof of correctness. CI enforces:

- at least 90% line and 85% branch coverage for backend domain and application packages combined;
- at least 80% line and 75% branch coverage for backend code overall, excluding generated code, records with no behavior, and configuration explicitly reviewed in the build;
- at least 80% line and 75% branch coverage for frontend source containing behavior, excluding generated OpenAPI types and static entry wiring; and
- 100% enumerated tests for accepted state-transition edges, seeded role/capability rows, required audit families, and the explicit concurrency cases in issue #25.

The gate applies to the repository totals after the baseline implementation and may ratchet upward. New/changed critical code is expected to meet the critical threshold even if the initial repository baseline is lower. Exclusions are committed, narrow, and reviewed; no pull request lowers a threshold merely to pass.

Flaky tests are defects. CI retries infrastructure setup only when the test itself did not begin; it does not automatically rerun a failed assertion to turn the check green. A temporarily quarantined test needs an owner, linked issue, expiry no longer than seven days, and equivalent risk control before merge.

## 6. Pull-request and branch controls

Code moves `feature -> Dev -> Release-x.x.x -> Prod`, the same flow as the owner's other repositories. Nothing deploys. [CI and releases](../ci-cd.md) holds the workflow table and operating steps.

| Branch | Allowed work | Role |
| --- | --- | --- |
| `<issue-number>-<short-description>` | One implementation slice, started from current `Dev`. Its PR targets `Dev` explicitly because `Prod` is the GitHub default. | `Merge to Dev` squash merges it once its checks pass and deletes the branch. |
| `Dev` | Integration of completed feature PRs. | Source of every release branch. |
| `Release-x.x.x` | Cut from `Dev` by the `Release` workflow, which opens its PR into `Prod`. Takes no new work; a needed fix lands on `Dev` and the release is cut again. | Candidate for one version. |
| `hotfix/x.x.x` | Cut from `Prod` by the `Release` workflow for an urgent fix. Its first push opens a PR into `Prod`. | Patch release; merged back into `Dev` automatically. |
| `Prod` | Release and hotfix PRs only, merged by a person with a merge commit. | Release record. Each merge tags `vX.X.X` and publishes a GitHub Release. |

Releases are not back-merged into `Dev`; hotfixes are, and a conflicting back-merge opens a `Prod` into `Dev` PR. `Prod` has a ruleset that blocks deletion, force pushes, and updates without the admin bypass. Issue #26 adds protection and required checks for `Dev`.

### 6.1 Issue lifecycle on a non-default integration branch

GitHub applies pull-request closing keywords only when the change reaches the default branch. Since the default is `Prod`, `Closes #N` on a PR into `Dev` does not close issue `N`. After the merge into `Dev`, the developer records the PR on the issue, closes it as completed, and marks the project item Done.

Do not leave an implementation issue open until the next release solely because of this GitHub behavior. Conversely, do not close an issue merely because its branch merged when its acceptance criteria or required evidence remain incomplete.

### 6.2 Required pull-request checks

| Gate | Required behavior |
| --- | --- |
| Source hygiene | Repository formatting, frontend/backend lint, Java compiler warnings/static analysis, TypeScript strict typecheck, generated-file consistency, and documentation/link/Mermaid checks. |
| Reproducible dependencies | Maven Wrapper and pinned plugin/dependency rules; package-manager frozen lockfile. CI fails uncommitted lockfile or generated OpenAPI client drift. |
| Architecture and tests | Backend unit/module/architecture, PostgreSQL integration, API/security/contract, concurrency, frontend unit/component/accessibility, and critical browser smoke suites. |
| Database/API | Empty and prior-version migration checks, seed rerun, OpenAPI lint, implementation conformance, examples, generated-client build, and breaking-change comparison against the pull-request base (`Dev` for ordinary tickets; `Prod` for release compatibility). |
| Security/supply chain | Secret scan over history/diff, dependency vulnerability review, static security analysis, license allowlist, and least-privilege workflow check. |
| Build | Production frontend and backend packages build from the reviewed commit. CI does not run with secrets in an untrusted fork context. |

All required checks must pass on the current head. While the project has one developer, there is no review gate on `Dev`: a feature PR merges itself once its checks pass, so the checks carry the review. The release PR into `Prod` is the human checkpoint, where the developer reviews the release diff for scope, tests, migrations, security, and documentation before merging. Security, database, identity, and fuel-ledger changes carry explicit risk notes into that release review.

When a second qualified contributor joins, branch protection changes to require at least one approval from someone other than the author, dismisses approval on material new commits, and uses `CODEOWNERS` for the named sensitive paths. Conversations must be resolved in both phases. Administrators do not bypass required checks for convenience.

## 7. Supply-chain controls

- Dependabot or an equivalent bot proposes Maven, npm, GitHub Action, and pinned service-image updates. Lockfiles/wrappers are committed; floating `latest` dependencies/actions/images are prohibited.
- Pin third-party CI actions to immutable commit SHAs. Workflows default to read-only repository contents and grant job-specific permissions. Fork pull requests receive no secrets. The release workflows use a short-lived GitHub App token rather than a personal access token.
- Run a maintained secret scanner, Java/JavaScript dependency vulnerability scanner, and static application security analysis. A release has no unresolved critical vulnerability and no known exploited/high vulnerability without a time-bound, owner-approved exception and compensating control.
- License checks allow approved permissive licenses and fail unknown, denied/copyleft obligations pending review. Dependency source/provenance and license are reviewed before adding a package.
- Never print secrets; mask protected output and test log redaction. A detected committed secret is revoked/rotated even if the commit is later removed.

Tool choices may change as long as the control and failure semantics stay equivalent. Issue #26 documents exact workflow names, required status-check identifiers, scanner versions, severity policy, and exception owners.

## 8. Releases

A release is a `vX.X.X` tag and a GitHub Release on `Prod` with generated notes. No images are built, signed, or published, and no environment receives the release. The MVP release is `1.0.0`; later versions bump the patch by default.

## 9. Release flow

```mermaid
flowchart LR
    ticket["Feature branch<br/>issue-number + description"] --> devPr["PR into Dev<br/>checks"]
    devPr --> dev["Merge to Dev<br/>squash, automatic"]
    dev --> cut["Release workflow<br/>cut Release-x.x.x"]
    cut --> relPr["PR into Prod<br/>checks + release review"]
    relPr --> prod["Merge commit to Prod<br/>by a person"]
    prod --> tag["Publish release<br/>tag vX.X.X + GitHub Release"]
    hotfix["Release workflow<br/>cut hotfix/x.x.x from Prod"] --> hotPr["Push fix<br/>PR into Prod opens"]
    hotPr --> prod
    prod --> back["Hotfix back-merge<br/>Prod into Dev"]
```

Before merging a release PR, the developer confirms that all checks pass on the release branch, the migration set is forward-only and applies cleanly to an empty database and to the previous release's schema, and the critical browser and API flows pass against the local full stack built from the release branch.

Schema evolution stays expand/migrate/contract so the code at any release tag works against the schema of the previous tag. Released migrations are never edited and there are no down migrations; a mistake is fixed by a new forward migration.

## 10. Architecture and documentation change rules

A code pull request updates architecture documentation in the same change when it alters any of these:

- system/container/component boundary or permitted dependency direction;
- identity provider/session/token/CSRF model, role capability, audit semantics, trust boundary, data classification, or secret path;
- API major conventions, data representation, idempotency, error model, transaction boundary, lock order, or current-state freshness;
- database source-of-truth rule, schema invariant, state machine, authoritative/derived field, migration ownership, or retention;
- runtime/PostgreSQL major, configuration or secret boundary, port, or resource/health contract;
- telemetry/audit separation, SLO/alert, RPO/RTO, backup/restore responsibility, or data-access policy; or
- required test/review/security gate, branch or release flow, or migration forward-fix rule.

Update the relevant detailed guide, ADR status/consequences or create a superseding ADR, primary `docs/architecture.md` summary, Mermaid source, ADR index, and implementation traceability as applicable. A patch implementation that stays within an accepted decision needs no new ADR. CI link and Mermaid checks prevent stale references; reviewers verify semantic consistency.

## 11. Intentional MVP compromises

- No hosted environment of any kind: no Development, NonProd, or production deployment, and no preview environments. CI and the local full stack are the only places the system runs.
- Availability, recovery-point, recovery-time, backup, and alerting targets from the deferred ADRs are not verified.
- Critical browser smoke runs on every PR; the broader E2E, performance, and fault suites run on schedule and on `Release-x.x.x` branches according to risk because they are slower.
- Feature PRs merge into `Dev` without human review while the project has one developer; the release PR into `Prod` is the review point.
- Coverage thresholds focus on behavior-bearing code and enumerated critical cases rather than pursuing 100% across generated/configuration code.

These compromises are acceptable only while the MVP scale and quality targets remain valid. Evidence of missed targets triggers a new issue and, when a major choice changes, a superseding ADR.
