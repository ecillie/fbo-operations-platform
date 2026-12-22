# ADR 0009: Release branches and tags without deployment

- **Status:** Accepted
- **Date:** 2026-12-22
- **Decision owner:** FBO Manager project owner
- **Supersedes:** [ADR 0008](0008-environment-aligned-branch-promotion.md)
- **Defers:** [ADR 0005](0005-portable-single-region-container-deployment.md) and [ADR 0006](0006-managed-telemetry-and-tested-backup-recovery.md); amends the artifact and promotion portions of [ADR 0007](0007-layered-verification-and-immutable-promotion.md)

> **Amended 2026-12-22:** the owner chose the hockey-analytics cascade after all. Every change on `Dev` now flows automatically into the current `Release-x.x.x` branch, instead of a release branch being a frozen snapshot that is recut to pick up fixes. The rest of the decision is unchanged.

## Context

ADR 0008 tied each long-lived branch to a hosted environment: `FBODev` deployed to Development, `Release-1.0.0` to NonProd, and `FBOProd` to production, with signed images promoted by digest between them. That design needed cloud accounts, infrastructure code, a container registry, signing identity, managed PostgreSQL, telemetry, and backups before Gate 2 could finish.

The project is not meant to be deployable right now. The work is the application itself, run locally and in CI. Building and paying for hosted environments now would put infrastructure work on the critical path with no user of the result.

The owner's other repositories already share one release flow: feature branches merge into `dev` once checks pass, a workflow cuts `Release-x.x.x` from `dev` and opens a PR into `Prod`, a person merges that PR, and the merge produces a tag and a GitHub Release. Hotfixes branch from `Prod` and are merged back into `dev`. Nothing deploys. Using the same flow here removes a project-specific process.

## Decision

### No deployment in the MVP

The MVP builds no hosted environment. There is no infrastructure-as-code (Terraform or similar), cloud account, container registry, image signing, managed database, managed telemetry, backup service, DNS/TLS, or production go-live work. The application runs locally (Docker Compose PostgreSQL 18 plus the backend and frontend dev servers) and in GitHub Actions. Issues #50 and #62–#67 are closed as not planned.

Application-level contracts that make a later deployment possible stay in force because they are ordinary code quality: configuration through environment variables, a private management port with liveness/readiness probes, graceful shutdown, Flyway as a separate run mode rather than at startup, forward-only migrations, structured and redacted logs, and audit events stored in PostgreSQL.

### Branches and releases

- `Dev` is the integration branch. Feature branches start from `Dev`, are named `<issue-number>-<short-description>`, and open their PR into `Dev`. The `Merge to Dev` workflow squash merges the PR once its checks pass and deletes the branch.
- `Prod` is the GitHub default branch and the release record. It receives only release and hotfix PRs, merged by a person with a merge commit.
- The `Release` workflow, run by hand, cuts `Release-x.x.x` from `Dev` and opens its PR into `Prod`, or cuts `hotfix/x.x.x` from `Prod`. The first push to a hotfix branch opens its PR into `Prod`.
- The current release branch is the highest `Release-x.x.x` without a `vX.X.X` tag. Every push to `Dev` opens a `Dev` into release-branch PR (`Promote Dev`), which `Merge to release` merges with a merge commit once checks pass, so the release PR into `Prod` always holds everything on `Dev`. Only `Dev` may target a release branch. After a release merges, `Dev` changes wait until the next release branch is cut.
- Merging a release or hotfix PR into `Prod` tags `vX.X.X` and publishes a GitHub Release with generated notes. The MVP release is `1.0.0`.
- Hotfixes are merged back into `Dev` automatically; a conflict opens a `Prod` into `Dev` PR. Releases are not back-merged.

This repository names release branches `Release-x.x.x` (the style hockey-analytics uses) rather than `release/x.x.x`; the first is `Release-0.0.1`. `FBODev` and `FBOProd` were renamed to `Dev` and `Prod`. The operating details are in [CI and releases](../../ci-cd.md).

### Review with one developer

There is no review gate on `Dev`: required checks are the gate, and a passing PR merges itself. The release PR into `Prod` is the human checkpoint. When a second qualified contributor joins, required approvals and path ownership are added to `Dev` and `Prod`.

## Consequences

### Benefits

- No infrastructure spend or provider decisions block feature work.
- The flow matches the owner's other repositories, so the same habits and workflow files apply.
- Releases are cheap: one manual run and one merge produce a tagged, documented version.
- A fix for a pending release lands on `Dev` like any other change and reaches the release without recutting the branch.
- Hotfix fixes cannot silently miss `Dev`, because the back-merge is automatic.

### Costs and risks

- The architecture's availability, recovery-point, recovery-time, alerting, and backup targets are not verified by anything until deployment work returns.
- Nothing proves the application runs outside a developer machine and the CI runner. Container packaging, network paths, and secret injection stay untested.
- Feature PRs merge without a human look. Weak or missing checks let defects into `Dev` directly, so issue #26's remaining gates matter more.
- Nothing can be held back from a pending release once it is on `Dev`: everything on `Dev` goes into the current release.
- The workflows depend on a GitHub App token. Without its variable and secret, automated merges and releases fail.

## Rejected alternatives

| Alternative | Reason not selected |
| --- | --- |
| Keep ADR 0008's environment-aligned branches and build the environments | It requires the deployment work this decision removes. |
| Keep ADR 0008's branches but skip deployment | The branch roles, signed-digest promotion, and forward-port rules only make sense with environments behind them, and they differ from the other repositories. |
| Frozen release branches (cut from `Dev` once, recut to pick up a fix) | The first draft of this ADR. A fix landing on `Dev` silently missed the pending release until someone recut it, which the owner did not want. |
| Tag releases directly on `Dev` with no `Prod` branch | It loses the separate release record and the hotfix path the other repositories use. |

## Compliance and revision

`.github/workflows/` holds `checks.yml`, `merge-to-dev.yml`, `promote-dev.yml`, `merge-to-release.yml`, `release.yml`, `open-hotfix-pr.yml`, `publish-release.yml`, and `hotfix-backmerge.yml`. Issue #26 adds the remaining CI gates and branch protection.

Bringing back hosted environments, infrastructure code, or deployment requires a new ADR that supersedes this one and reopens or replaces the closed platform issues. ADRs 0005 and 0006 are the starting point for that work.
