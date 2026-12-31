# Repository instructions

## Feature branches and pull requests

- Every pull request from a feature branch must target `Dev`.
- Start feature branches from current `origin/Dev` and name them
  `<issue-number>-<short-description>`.
- Use `--base Dev` with `gh pr create`; `Prod` is the default branch.
- Never open a feature PR into `Release-x.x.x` or `Prod`. `Dev` promotes to the
  current release branch automatically, and a person merges the release PR
  into `Prod`. A fix for a pending release also goes to `Dev`.
- Hotfixes are the exception: they branch from `Prod` as `hotfix/x.x.x` through
  the Release workflow.
- After a PR merges into `Dev`, close its issue by hand; closing keywords only
  act on the default branch.

See [CI and release promotion](docs/ci-promotion.md) for the complete workflow.

## Backend

- Run Maven through `./mvnw` from `backend/`. Run `./mvnw spotless:apply`
  before committing; `./mvnw clean verify` must pass.
- Each package under `com.ecillie.fbomanager` is a closed Spring Modulith
  module. Public types live in the module's root package; everything else goes
  in its flat `internal/` package. Declare new cross-module dependencies in the
  module's `package-info.java`. See the
  [backend guide](backend/README.md#module-boundaries).
- Schema changes are new Flyway migrations. Never edit an applied `V*`
  migration.

## Frontend

- Run pnpm from `frontend/` on Node 24, through Corepack. Run `pnpm format`
  before committing; `pnpm typecheck`, `pnpm lint`, `pnpm format:check`,
  `pnpm test` and `pnpm build` must pass. See the
  [frontend guide](frontend/README.md#quick-start).
- A feature under `src/features/` never imports another feature; compose features
  in `src/app/`. See the [source boundaries](frontend/README.md#source-boundaries).
