# CI and release promotion

Code moves `feature -> Dev -> Release-x.x.x -> Prod`. Feature PRs merge into
`Dev` automatically once checks pass, and every change on `Dev` then flows into
the current release branch automatically, as in hockey-analytics. `Prod` is
always merged by a person. Nothing deploys: a merge into `Prod` only produces a
tag and a GitHub Release.

The current release branch is the highest `Release-x.x.x` that has no `vX.X.X`
tag yet. Its PR into `Prod` always shows what the next release contains.

| Workflow | Does |
| --- | --- |
| `checks.yml` | Backend verify on JDK 25 against a PostgreSQL 18 service: Maven format check, tests and package, then a migration run and private health-probe smoke test. Runs on every PR into `Dev`, `Release-*`, `hotfix/*` and `Prod`, and can be run by hand. |
| `frontend-checks.yml` | Frontend verify on Node 24: frozen-lockfile install, API type drift check, typecheck, lint, format check, tests with coverage (fails below 80% lines or 75% branches) and build. Called by both merge workflows, runs itself on PRs into `hotfix/*` and `Prod`, and can be run by hand. |
| `e2e-checks.yml` | Browser tests: `pnpm e2e`, which builds the API and the app, starts PostgreSQL 18 and Keycloak from `backend/compose.yaml`, and runs every Playwright flow on Chromium, with a 15-minute limit. Uploads the Playwright report when it fails. Called by both merge workflows, runs itself on PRs into `hotfix/*` and `Prod`, and can be run by hand. |
| `merge-to-dev.yml` | Squash merges a PR into `Dev` after `checks.yml`, `frontend-checks.yml` and `e2e-checks.yml` pass, pinned to the checked commit, and deletes the branch. |
| `promote-dev.yml` | On every push to `Dev`, opens a `Dev` into `Release-x.x.x` PR for the current release branch, unless one is open or `Dev` has nothing new. |
| `merge-to-release.yml` | Merges that PR with a merge commit after `checks.yml`, `frontend-checks.yml` and `e2e-checks.yml` pass, then opens the release PR into `Prod` if it is missing. Fails any PR into a release branch whose source is not `Dev`. |
| `release.yml` | Run by hand. Cuts `Release-x.x.x` from `Dev` and opens the PR into `Prod`, or cuts `hotfix/x.x.x` from `Prod`. |
| `open-hotfix-pr.yml` | Opens the hotfix PR into `Prod` on the first push to a `hotfix/*` branch. |
| `publish-release.yml` | Tags `vx.x.x` and publishes a GitHub Release when a release or hotfix PR merges into `Prod`. |
| `hotfix-backmerge.yml` | Merges `Prod` into `Dev` after a hotfix. On a conflict it opens a `Prod` into `Dev` PR and fails the run. |

`frontend-checks.yml` has no path filter on its trigger. Its job always runs and
skips the install and check steps when the PR changes nothing under `frontend/`,
in the API contract (`contracts/openapi/v1.yaml`), in the workflow itself or in
its change-detection scripts (`.github/scripts/frontend-changed*.sh`). A skipped
job would also skip the merge job that waits for it. A manual run, or a base it
cannot compare with, runs every step.

`e2e-checks.yml` works the same way. It skips the browser test steps when the PR
changes nothing under `frontend/`, `backend/` or `contracts/`, in the workflow
itself or in its change-detection scripts (`.github/scripts/e2e-changed*.sh`).
Markdown files do not count.

The drift check runs `pnpm api:generate` and fails if anything under
`frontend/src/api/generated` differs from what is committed.

## Branch rules

- Feature branches start from `Dev`, are named
  `<issue-number>-<short-description>`, and open their PR into `Dev`. `Prod` is
  the GitHub default branch, so pass the base explicitly:
  `gh pr create --base Dev`. Do not merge them by hand.
- Merge release and hotfix PRs into `Prod` with a merge commit.
- Releases are not back-merged into `Dev`. Hotfixes are.
- Only `Dev` merges into a release branch. To fix something in the release,
  land the fix on `Dev` through a normal feature PR; it reaches the release
  branch and its `Prod` PR on its own.
- To hold changes back from a release, merge the release into `Prod` before
  they land on `Dev`, or keep them unmerged until then. Everything on `Dev`
  goes into the current release.

## Releasing

Run **Release** (`release.yml`) from the Actions tab and pick a type.

- **Release** (default): cuts `Release-x.x.x` from `Dev` and opens the PR into
  `Prod`. From then on `Dev` changes flow into it. Merge the `Prod` PR when the
  release is ready, then run the workflow again to cut the next release branch;
  until you do, `Dev` changes wait on `Dev`.
- **Hotfix**: cuts `hotfix/x.x.x` from `Prod` with no PR, because a branch with
  no commits cannot have one. Push the fix and the PR opens.

## Versions

Tags are `vX.X.X`. The current version is the latest tag, the patch goes up by
one, and the first release is `0.0.1` (branch `Release-0.0.1`). Give a version when running the workflow
to override it; the MVP release is cut with version `1.0.0`.

## Closing issues

GitHub applies closing keywords only when a PR reaches the default branch, so
`Closes #N` on a PR into `Dev` does not close the issue. After the PR merges
into `Dev`, close the issue by hand with a link to the PR and mark its project
item Done. Do not leave it open until the next release.

## GitHub App

The workflows use a GitHub App token so the PRs and branches they create
trigger other workflows. This repository uses the same App as the other
repositories, `aviation-gh-app`, which is installed on all of the owner's
repositories. Each workflow narrows its token to the permissions it needs
(Contents and Pull requests; the App also grants Workflows so releases and
back-merges can carry changes under `.github/workflows/`). The repository
variable `FBO_OPERATIONS_APP_CLIENT_ID` holds the App's client ID and the
secret `FBO_OPERATIONS_APP_PRIVATE_KEY` holds its private key. Without both,
every workflow except `checks.yml`, `frontend-checks.yml` and `e2e-checks.yml`
fails at its first step.

A manually run workflow only shows a Run button once its file is on the default
branch, `Prod`.

## Not set up yet

- Branch protection on `Dev`. `Prod` has a ruleset that blocks deletion, force
  pushes and updates by anyone without the admin bypass.
- Required status checks on any branch.
- The remaining CI gates in issue #26: OpenAPI lint and drift, secret,
  dependency, static-security and license scanning.
- Backend coverage measurement and thresholds.
