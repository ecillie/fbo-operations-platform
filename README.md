# FBO_Manager
FBO_Manager is a full-stack airport operations platform that helps FBOs manage aircraft arrivals, departures, service requests, customer details, and daily ramp activity through one centralized and user-friendly system.

## Branches and releases

Code moves `feature -> Dev -> Release-x.x.x -> Prod`, the same flow as our other repositories. Nothing deploys: the project is not deployable yet, and a merge into `Prod` only produces a `vX.X.X` tag and a GitHub Release.

- Feature branches use `<issue-number>-<short-description>`, start from `Dev`, and open their PR with `gh pr create --base Dev`. A passing PR is squash merged automatically.
- The **Release** workflow cuts `Release-x.x.x` from `Dev` and opens its PR into `Prod`, which a person merges. It can also cut `hotfix/x.x.x` from `Prod`; hotfixes are merged back into `Dev` automatically.
- `Prod` is the default branch, so `Closes #N` on a PR into `Dev` does not close the issue. Close it by hand after the merge.

See [CI and releases](docs/ci-cd.md) for the workflows and setup, and [ADR 0009](docs/architecture/decisions/0009-release-branches-without-deployment.md) for the decision.

## Project documentation

- [Backend local development guide](backend/README.md)
- [MVP delivery plan](docs/mvp-delivery-plan.md)
- [CI and releases](docs/ci-cd.md)
- [MVP architecture](docs/architecture.md)
- [MVP scope, actors, and workflows](docs/architecture/mvp-scope-and-workflows.md)
- [MVP quality attributes](docs/architecture/quality-attributes.md)
- [API contracts and operational data flows](docs/architecture/api-contracts-and-data-flows.md)
- [Security architecture and threat model](docs/architecture/security.md)
- [Environments and deployment topology](docs/architecture/deployment.md) (deferred)
- [Observability, reliability, audit, and recovery](docs/architecture/operations-and-recovery.md) (partly deferred)
- [Testing, CI/CD, and release strategy](docs/architecture/testing-and-release.md)
- [Architecture decision index](docs/architecture/decisions/README.md)
- [Architecture-to-implementation traceability](docs/architecture/implementation-traceability.md)
- [Frontend application architecture](docs/architecture/decisions/0001-frontend-application-architecture.md)
- [Backend application architecture](docs/architecture/decisions/0002-backend-application-architecture.md)
- [API contract architecture decision](docs/architecture/decisions/0003-api-contracts-and-operational-data-flows.md)
- [Security architecture decision](docs/architecture/decisions/0004-delegated-identity-and-capability-authorization.md)
- [Deployment architecture decision](docs/architecture/decisions/0005-portable-single-region-container-deployment.md) (deferred)
- [Operations and recovery architecture decision](docs/architecture/decisions/0006-managed-telemetry-and-tested-backup-recovery.md) (deferred)
- [Testing and release architecture decision](docs/architecture/decisions/0007-layered-verification-and-immutable-promotion.md)
- [Branch and environment promotion architecture decision](docs/architecture/decisions/0008-environment-aligned-branch-promotion.md) (superseded)
- [Release branches without deployment decision](docs/architecture/decisions/0009-release-branches-without-deployment.md)
- [Database design](docs/database-design.md)
- [Database ER diagram](docs/database-er-diagram.md)
- [Database schema baseline](db/README.md)
