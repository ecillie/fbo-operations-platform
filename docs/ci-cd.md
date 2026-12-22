# CI and releases

Code moves `feature -> Dev -> Release-x.x.x -> Prod`. Feature PRs merge into
`Dev` automatically once checks pass. Prod is always merged by a person.
Nothing deploys: a merge into `Prod` only produces a tag and a GitHub Release.
This is the same flow as aviation-analytics-platform, except that release
branches are named `Release-x.x.x` rather than `release/x.x.x`. The decision is
recorded in [ADR 0009](architecture/decisions/0009-release-branches-without-deployment.md).

| Workflow | Does |
| --- | --- |
| `checks.yml` | Backend verify on JDK 25 against a PostgreSQL 18 service: Maven format check, tests and package, then a migration run and private health-probe smoke test. Runs on every PR into `Dev`, `Release-*`, `hotfix/*` and `Prod`, and can be run by hand. |
| `merge-to-dev.yml` | Squash merges a PR into `Dev` after its checks pass, pinned to the checked commit, and deletes the branch. |
| `release.yml` | Run by hand. Cuts `Release-x.x.x` from `Dev` and opens the PR into `Prod`, or cuts `hotfix/x.x.x` from `Prod`. |
| `open-hotfix-pr.yml` | Opens the hotfix PR into `Prod` on the first push to a `hotfix/*` branch. |
| `publish-release.yml` | Tags `vx.x.x` and publishes a GitHub Release when a release or hotfix PR merges into `Prod`. |
| `hotfix-backmerge.yml` | Merges `Prod` into `Dev` after a hotfix. On a conflict it opens a `Prod` into `Dev` PR and fails the run. |

## Branch rules

- Feature branches start from `Dev`, are named
  `<issue-number>-<short-description>`, and open their PR into `Dev`. `Prod` is
  the GitHub default branch, so pass the base explicitly:
  `gh pr create --base Dev`. Do not merge them by hand.
- Merge release and hotfix PRs into `Prod` with a merge commit.
- Releases are not back-merged into `Dev`. Hotfixes are.
- A release branch takes no new work. If its PR needs a fix, land the fix on
  `Dev` through a normal feature PR, close the release PR, delete the release
  branch, and cut the release again.

## Releasing

Run **Release** (`release.yml`) from the Actions tab and pick a type.

- **Release** (default): cuts `Release-x.x.x` from `Dev` and opens the PR into
  `Prod`. Merge it once checks pass.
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
every workflow except `checks.yml` fails at its first step.

A manually run workflow only shows a Run button once its file is on the default
branch, `Prod`.

## Not set up yet

- Branch protection on `Dev`. `Prod` has a ruleset that blocks deletion, force
  pushes and updates by anyone without the admin bypass.
- Required status checks on any branch.
- The remaining CI gates in issue #26: OpenAPI lint and drift, secret,
  dependency, static-security and license scanning.
