# FBO Manager MVP Delivery Plan

## 1. Purpose and status

This document is the contributor-facing plan for delivering the single-airport FBO Manager MVP. It connects the accepted [architecture](architecture.md), [database design](database-design.md), [API/data-flow contract](architecture/api-contracts-and-data-flows.md), and GitHub [MVP milestone](https://github.com/ecillie/FBO_Manager/milestone/1) to an executable issue order.

GitHub issues are the source of truth for work state and acceptance criteria. This document is the source of truth for dependency order, integration gates, the solo-development execution policy, and release readiness. When they disagree, update both in the same planning change.

The plan assumes one developer and deliberately does not assign fixed sprints. Work is pulled continuously in dependency order with a work-in-progress limit of one implementation slice or pull request. The gates below are checkpoints, not parallel workstreams or calendar commitments.

## 2. MVP outcome and boundary

The MVP is complete when one FBO can configure one airport, authenticate named staff, manage customer/aircraft and operational reference data, execute aircraft turnaround and service workflows, dispatch workers and vehicles, maintain the append-only fuel ledger, monitor current ramp state, all running locally and in CI. The MVP is not deployed; see the boundary below.

The controlling quality targets are:

- correct atomic outcomes for parking, visit, task/shift, idempotency, audit, and fuel operations;
- normal read p95 below 500 ms and normal operational write p95 below 1 second at the representative load profile, measured against the local full stack;
- visible dashboard state refreshed within 15 seconds through the accepted polling design;
- delegated OIDC identity (exercised against a local or test identity provider), active-worker capability authorization, protected backend-owned sessions, and auditable sensitive actions; and
- WCAG 2.2 AA browser-workflow expectations for the supported responsive baseline.

The MVP excludes deployment of any kind: hosted Development/NonProd/production environments, infrastructure-as-code such as Terraform, cloud accounts, container registries and image signing, managed PostgreSQL, managed telemetry and alerting, backups and restore exercises, DNS/TLS, and pilot go-live. [ADR 0009](architecture/decisions/0009-release-branches-without-deployment.md) records this; the platform epic #50 and issues #62–#67 are closed as not planned. The availability, recovery-point, and recovery-time targets in the architecture stay as design for later and are not MVP targets.

The MVP also excludes multi-airport tenancy, native/offline clients, analytics infrastructure, billing, external aviation/business integrations, multi-zone availability, and point-in-time recovery. Those are not hidden backlog items; they require separately approved Release One work.

## 3. Epic map

| Tracking area | Epic | Outcome |
| --- | --- | --- |
| Overall delivery | [#48: FBO Manager MVP delivery](https://github.com/ecillie/FBO_Manager/issues/48) | Coordinates gates and declares the integrated MVP complete. |
| Architecture | [#5: Define the FBO Manager MVP architecture](https://github.com/ecillie/FBO_Manager/issues/5) | Approves and maintains the constraints implemented across the delivery areas. |
| Backend | [#6: Backend MVP](https://github.com/ecillie/FBO_Manager/issues/6) | Delivers PostgreSQL-backed authenticated APIs, contract, tests, telemetry, CI, and operating documentation. |
| Frontend | [#49: Frontend MVP](https://github.com/ecillie/FBO_Manager/issues/49) | Delivers the accessible authenticated browser workflows against generated API types. |

Architecture issues #28–#37 are complete and epic #5 is closed. Deployment is out of scope (ADR 0009), so no provider or launch approvals are needed for the MVP.

## 4. Delivery model

Work is organized around integration gates rather than layers completed in isolation. Each gate must produce a runnable, testable increment. Only one implementation slice is active at a time; it is tested, documented, reviewed, merged, and verified before the next slice starts. Epics and cross-capability issues may remain open as trackers, but they do not represent simultaneous coding lanes.

Backend issues [#7](https://github.com/ecillie/FBO_Manager/issues/7) and [#8](https://github.com/ecillie/FBO_Manager/issues/8) are cross-capability completion trackers: establish their patterns early, then satisfy their remaining model/repository/service criteria through vertical feature issues #14–#23. They should not become two giant horizontal pull requests. The same incremental rule applies to contract, CI, audit, and test trackers #24–#26, #51, and #61.

```mermaid
flowchart TB
    architecture["Architecture approval<br/>#5"] --> foundation["Runnable foundation<br/>#10-#12, #26, #52-#54"]
    foundation --> secured["Secured administration slice<br/>#14, #24, #13, #51, #55, #56"]
    secured --> ramp["Aircraft and ramp slice<br/>#15-#17, #56-#57"]
    ramp --> operations["Workforce, fleet, service, and dispatch slices<br/>#18-#19, #21-#22, #58, #60"]
    operations --> fuel["Fuel slice<br/>#20, #59"]
    fuel --> dashboard["Composed operations dashboard<br/>#23, #57-#60"]
    dashboard --> verification["Release-candidate verification<br/>#25, #26, #27, #61"]
    verification --> release["Release 1.0.0<br/>Release-1.0.0 merged to Prod, tag v1.0.0"]
```

The arrows show the default solo execution order. Rows and issue groups below organize acceptance outcomes; they are not assignments to different people.

### Branch and release flow

Code moves `feature -> Dev -> Release-x.x.x -> Prod`, the same flow as the owner's other repositories. No branch deploys anywhere. [CI and releases](ci-cd.md) covers the workflows and setup.

| Branch | Purpose |
| --- | --- |
| `<issue-number>-<short-description>` | One short-lived implementation slice created from `Dev`; its pull request explicitly targets `Dev`. `Merge to Dev` squash merges it once checks pass. |
| `Dev` | Integration branch for completed ticket work and the source of every release. |
| `Release-x.x.x` | Cut from `Dev` by the `Release` workflow, which opens its PR into `Prod`. Takes no new work. |
| `hotfix/x.x.x` | Cut from `Prod` by the `Release` workflow; merged back into `Dev` automatically after it reaches `Prod`. |
| `Prod` | Default branch and release record. A person merges release and hotfix PRs; each merge tags `vX.X.X` and publishes a GitHub Release. |

The MVP release is `1.0.0`: run `Release` with version `1.0.0`. A fix needed by an open release PR lands on `Dev` first, and the release is cut again.

GitHub closing keywords do not close an issue when its pull request merges to non-default `Dev`. After verifying the merge, manually close the implementation issue with PR evidence and mark its project item Done. Issue closure still means the Definition of Done is satisfied; it is not delayed until the next release.

### Gate 0 — Architecture approved

**Issues:** #5 and completed #28–#37.

**Exit:** The consolidated decisions are stakeholder-approved; identity, session, data, test, and release boundaries are not open design questions. Deployment is deferred by ADR 0009.

### Gate 1 — Runnable foundation

| Outcome area | Issues | Required outcome |
| --- | --- | --- |
| Backend | [#10](https://github.com/ecillie/FBO_Manager/issues/10), [#11](https://github.com/ecillie/FBO_Manager/issues/11), [#12](https://github.com/ecillie/FBO_Manager/issues/12), initial [#7](https://github.com/ecillie/FBO_Manager/issues/7)/[#8](https://github.com/ecillie/FBO_Manager/issues/8) patterns | Spring application starts; PostgreSQL 18 migrates from empty state; shared API/error/idempotency conventions and module boundaries work. |
| Frontend | [#52](https://github.com/ecillie/FBO_Manager/issues/52), [#53](https://github.com/ecillie/FBO_Manager/issues/53), initial [#54](https://github.com/ecillie/FBO_Manager/issues/54) | React application builds; shell, routing, accessibility patterns, and generated-client pipeline exist. |
| Quality/delivery | [#26](https://github.com/ecillie/FBO_Manager/issues/26) | Frozen installs, lint/type/build/test/migration checks run on every PR; the `Dev`/`release`/`Prod` workflows work end to end. |

**Exit demonstration:** A contributor can start PostgreSQL, migrate it, run backend and frontend from documented commands, call a versioned health/reference endpoint through the typed client, and reproduce the result in CI.

### Gate 2 — Secured vertical slice

| Outcome area | Issues | Required outcome |
| --- | --- | --- |
| Backend/security | [#13](https://github.com/ecillie/FBO_Manager/issues/13), first slice of [#14](https://github.com/ecillie/FBO_Manager/issues/14), [#24](https://github.com/ecillie/FBO_Manager/issues/24), base [#51](https://github.com/ecillie/FBO_Manager/issues/51) | OIDC subject maps to an active worker; session/capabilities/CSRF work; one administration path is documented in OpenAPI and audited. |
| Frontend | Complete [#54](https://github.com/ecillie/FBO_Manager/issues/54), [#55](https://github.com/ecillie/FBO_Manager/issues/55), first slice of [#56](https://github.com/ecillie/FBO_Manager/issues/56) | Named user signs in, sees capability-aware navigation, reads/updates permitted airport/reference data, and handles expiry/forbidden/logout safely. |

**Exit demonstration:** On the local full stack, with a local or test identity provider, a named user signs in, performs an authorized airport/reference update through the browser, sees the committed result after refresh, and produces correlated request and audit evidence. A viewer receives `403` and cannot expose tokens or grant authority. CI reproduces the same flow.

### Gate 3 — Operational feature complete

Backend features should be implemented in dependency order. Once a capability contract is stable, its browser workflow should follow before moving deeply into the next operational area. This keeps integration feedback close to the code that caused it without requiring simultaneous backend and frontend work.

| Capability | Backend issues | Frontend issue | Dependencies and notes |
| --- | --- | --- | --- |
| Airport/reference | [#14](https://github.com/ecillie/FBO_Manager/issues/14) | [#56](https://github.com/ecillie/FBO_Manager/issues/56) | Establish controlled catalogs and singleton timezone first. |
| Customer/aircraft | [#15](https://github.com/ecillie/FBO_Manager/issues/15) | [#56](https://github.com/ecillie/FBO_Manager/issues/56) | Depends on reference catalogs; required before visit creation. |
| Parking | [#16](https://github.com/ecillie/FBO_Manager/issues/16) | [#57](https://github.com/ecillie/FBO_Manager/issues/57) | Depends on reference catalogs; defines hierarchy/preferences/availability before arrival. |
| Aircraft visits | [#17](https://github.com/ecillie/FBO_Manager/issues/17) | [#57](https://github.com/ecillie/FBO_Manager/issues/57) | Depends on aircraft and parking; proves the first concurrency-sensitive workflow. |
| Service requests | [#18](https://github.com/ecillie/FBO_Manager/issues/18) | [#58](https://github.com/ecillie/FBO_Manager/issues/58) | Depends on active visits and service/fuel reference data. |
| Fleet/fuel trucks | [#19](https://github.com/ecillie/FBO_Manager/issues/19) | [#59](https://github.com/ecillie/FBO_Manager/issues/59) | Depends on vehicle and fuel references; implement before dispatch and fuel transactions. |
| Workforce/shifts | [#21](https://github.com/ecillie/FBO_Manager/issues/21) | [#60](https://github.com/ecillie/FBO_Manager/issues/60) | Depends on roles/security; implement before dispatch and fuel transactions. |
| Task dispatch | [#22](https://github.com/ecillie/FBO_Manager/issues/22) | [#58](https://github.com/ecillie/FBO_Manager/issues/58) and [#60](https://github.com/ecillie/FBO_Manager/issues/60) | Depends on visits/services, vehicles, and workers/shifts. |
| Fuel inventory | [#20](https://github.com/ecillie/FBO_Manager/issues/20) | [#59](https://github.com/ecillie/FBO_Manager/issues/59) | Depends on fuel references, fuel trucks, workers, and service evidence; preserve atomic paired entries and idempotency. |
| Operations dashboard | [#23](https://github.com/ecillie/FBO_Manager/issues/23) | [#57](https://github.com/ecillie/FBO_Manager/issues/57) plus summaries in #58–#60 | Integrates all operational modules only after their read models are stable. |

[Audit and telemetry #51](https://github.com/ecillie/FBO_Manager/issues/51) evolves with every feature rather than being bolted on after feature completion. Each feature PR supplies its required audit events, workflow metrics, correlation, and redaction tests.

**Exit demonstration:** Administration, aircraft turnaround, service/task dispatch, fuel transfer/dispense/reconciliation, workforce scheduling, and current-state dashboard flows run end to end on the local full stack and in CI, including conflicts, unknown outcomes, authorization boundaries, and history retention.

### Gate 4 — Release 1.0.0

| Area | Issues | Exit requirement |
| --- | --- | --- |
| Backend completeness | [#24](https://github.com/ecillie/FBO_Manager/issues/24), [#25](https://github.com/ecillie/FBO_Manager/issues/25), [#26](https://github.com/ecillie/FBO_Manager/issues/26), [#27](https://github.com/ecillie/FBO_Manager/issues/27), [#51](https://github.com/ecillie/FBO_Manager/issues/51) | Contract, unit/integration/API/security/concurrency tests, CI gates, audit/telemetry code, and local operating documentation are complete. |
| Frontend completeness | [#61](https://github.com/ecillie/FBO_Manager/issues/61) and epic [#49](https://github.com/ecillie/FBO_Manager/issues/49) | Component, accessibility, contract-facing, and critical Playwright flows pass against the built frontend and backend. |

**Exit demonstration:** `Release-1.0.0`, cut from `Dev`, passes every check; its critical browser and API flows pass on the local full stack; migrations apply cleanly from empty state; and the release PR is reviewed and merged into `Prod`, producing tag `v1.0.0` and its GitHub Release. Closing this gate permits closing epics #49 and #6, and finally #48 when their checklists agree.

## 5. Critical path and context-switch policy

The most dependency-sensitive path is:

1. backend bootstrap, migrations, API conventions, and initial CI (#10–#12, #26);
2. frontend scaffold, shell, and generated-client foundation (#52–#54), using the first stable OpenAPI operation from #14/#24;
3. backend authentication/audit plus frontend session and administration workflow (#13, #51, #55, #56);
4. the Gate 2 demonstration on the local full stack;
5. customer/aircraft, parking, and visit APIs followed by their administration/ramp UI (#15–#17, #56–#57);
6. fleet, workforce, service, and dispatch prerequisites and browser workflows (#19, #21, #18, #22, #60, #58);
7. fuel transactions and UI (#20, #59), then the composed dashboard (#23 and the affected UI summaries);
8. suite completion, CI gates, and operating docs (#25, #26, #27, #61); and
9. release 1.0.0 (`Release-1.0.0` merged into `Prod`, tag `v1.0.0`).

Use the following work-in-progress rules:

- keep one implementation slice and one pull request active at a time;
- deliver tests, audit/telemetry behavior, contract changes, generated types, documentation, and migration handling in the same slice that needs them;
- let epics and cross-capability issues remain open only as checklists; create a child issue before coding when a tracker contains more than one reviewable slice;
- after each ticket merge, synchronize with `Dev`, verify the relevant gate demonstration, update the issue/epic checklists, and then select the next dependency-ready slice;
- if an external dependency blocks progress, record the exact blocker and resume condition, leave the branch at a clean reviewed checkpoint, and switch to one non-overlapping ready slice from the same gate; and
- never carry simultaneous unfinished changes to a migration, generated OpenAPI artifact, global frontend route shell, or shared capability/audit vocabulary.

## 6. Recommended starting queue

The first solo pull queue is:

1. [#10 backend bootstrap](https://github.com/ecillie/FBO_Manager/issues/10);
2. [#11 migrations/data access](https://github.com/ecillie/FBO_Manager/issues/11);
3. [#12 API conventions](https://github.com/ecillie/FBO_Manager/issues/12);
4. the foundation slice of [#26 CI gates](https://github.com/ecillie/FBO_Manager/issues/26);
5. the first read-only airport/reference operation from [#14](https://github.com/ecillie/FBO_Manager/issues/14) and its contract slice in [#24](https://github.com/ecillie/FBO_Manager/issues/24);
6. [#52 frontend scaffold](https://github.com/ecillie/FBO_Manager/issues/52);
7. [#53 frontend shell](https://github.com/ecillie/FBO_Manager/issues/53);
8. [#54 frontend API infrastructure](https://github.com/ecillie/FBO_Manager/issues/54);
9. [#13 backend security](https://github.com/ecillie/FBO_Manager/issues/13) and the base audit/telemetry slice from [#51](https://github.com/ecillie/FBO_Manager/issues/51), as consecutive pull requests;
10. [#55 frontend access](https://github.com/ecillie/FBO_Manager/issues/55) followed by the first administration slice from [#56](https://github.com/ecillie/FBO_Manager/issues/56);
11. complete the Gate 2 secured administration demonstration before pulling the first Gate 3 slice.

Tracker issues such as #14, #24, #26, #51, and #56 may stay open across multiple slices, but only the current slice is in implementation. This ordering reduces the risk of building UI against unstable contract/security conventions or features against migration and transaction patterns that later change.

## 7. Issue readiness and completion policy

### Definition of ready

An issue is ready to start when:

- its required predecessor behavior is merged or available behind a stable reviewed contract;
- acceptance criteria describe observable outcomes rather than only implementation activity;
- architecture, schema, API, capability, audit, migration, accessibility, and telemetry impacts are identified where applicable;
- test data and the lowest verification layer capable of proving each critical behavior are understood;
- any product/airport-specific decision is named rather than silently assumed; and
- the issue is small enough for one coherent review. If not, split it by vertical behavior while keeping the parent tracker.

### Definition of done

An implementation issue is done only when:

- code, migrations, generated artifacts, and configuration are merged into `Dev` through the ticket pull request after its checks pass;
- relevant unit, architecture, PostgreSQL, API/contract, authorization, concurrency, component, accessibility, browser, and operational tests pass;
- OpenAPI/types/examples and frontend invalidation/error behavior remain synchronized;
- required capability, actor, audit, idempotency, redaction, metric, and alert behavior is implemented;
- documentation and runbooks are updated with verified commands and safe examples;
- no secret, production data, raw token, or unsafe diagnostic output is introduced;
- migrations are forward-only and compatible with the schema of the previous release; and
- the issue checklist and parent epic accurately reflect the merged evidence.

Passing a local happy path is not completion for a concurrency-, security-, inventory-, or recovery-sensitive issue.

## 8. Planning and review cadence

No sprint ceremony is required. Use a lightweight solo cadence:

- after each merge, pull the highest dependency-ready implementation slice from the current gate;
- once per week, review blocked dependencies, issue/PR age, milestone risk, and whether Gate exit evidence is accumulating;
- demonstrate the current vertical slice whenever a workflow becomes end-to-end, not only at phase end;
- keep only one implementation pull request in flight;
- split an issue when review reveals independently releasable behavior, not merely to fit an arbitrary point estimate; and
- update this document and epic checklists when dependency order or MVP scope changes.

If scheduling becomes necessary, estimate only after Gate 1 establishes actual solo cycle time. Calendar estimates made before the repositories and CI are runnable would be speculation.

## 9. Risks and planning responses

| Risk | Planning response |
| --- | --- |
| Backend-first delivery leaves frontend integration late | Gate 2 requires a real browser/security/contract vertical slice before further backend feature depth. |
| Broad layer tickets #7/#8 become giant PRs | Treat them as cross-capability trackers; deliver models, repositories, and services inside vertical feature issues. |
| OpenAPI/client drift blocks frontend | Make #24/#54 early, commit generated types, validate examples, and run breaking-change checks in CI. |
| Security/audit is bolted on after features | Establish #13/#51 in Gate 2; every feature includes capability, actor, audit, redaction, and metric behavior. |
| Fuel/dispatch races appear only near release | Add synchronized PostgreSQL concurrency tests with #17/#20/#21/#22 and track suite completion in #25. |
| Deployment work creeps back into the MVP | ADR 0009 and closed issues #50/#62–#67 mark it out of scope. Bringing it back needs a new ADR, not a new issue. |
| Feature PRs merge into `Dev` with no human review | Keep #26's checks strict; review the full release diff on the release PR into `Prod`. |
| A specific airport decision changes the generic MVP | Keep one-airport architecture stable; put hostname, contact, and local role assignments in environment/business configuration. |
| Stakeholder feedback expands scope before release | Evaluate against the documented MVP boundary; defer new integrations, analytics, native/offline, HA, and PITR to Release One unless they block a correct, usable release. |

## 10. Plan maintenance

The developer maintains epic [#48](https://github.com/ecillie/FBO_Manager/issues/48), this document, and the backend/frontend tracking epics [#6](https://github.com/ecillie/FBO_Manager/issues/6) and [#49](https://github.com/ecillie/FBO_Manager/issues/49). A change to scope, a major architecture boundary, or a Gate exit target requires stakeholder review and the relevant ADR/architecture update. Reordering ready slices within a gate is acceptable when it does not change a documented dependency or acceptance target.

Issue closure is evidence-based: child issues close from merged implementation, epics close when their checklists and definition of done are true, and the MVP milestone closes after Gate 4 and epic #48 are complete.
