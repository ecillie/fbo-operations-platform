# FBO Manager

An operations app for one fixed-base operator (FBO) at one airport: aircraft
visits and parking, service requests, task dispatch to workers and vehicles,
and an append-only fuel ledger. It is not deployable yet; it runs locally and
in CI.

The backend is Java 25, Spring Boot 4.1 and Spring Modulith on PostgreSQL 18,
built with the committed Maven Wrapper. The React frontend has the application
shell, eleven sections and shared primitives. Parking, Visits and Administration
have real screens; the other sections are placeholders. See its
[quick start](frontend/README.md#quick-start), which needs Node.js 24. The
backend needs JDK 25 and Docker with the Compose plugin.

## Start the backend

From `backend/`:

```bash
cp .env.example .env
```

Replace both password placeholders in `.env` with local-only passwords: one for
the database owner, which runs migrations, and one for the `fbo_runtime` role the
application runs as. Then start PostgreSQL, run the one-shot migration and start
the API:

```bash
docker compose --env-file .env up --detach --wait postgres
set -a; source .env; set +a
SPRING_PROFILES_ACTIVE=migrate ./mvnw spring-boot:run
./mvnw spring-boot:run
```

The API listens on `127.0.0.1:8080` and health on the private management port:

```bash
curl --fail http://127.0.0.1:8081/actuator/health/readiness
```

See the [backend guide](backend/README.md) for configuration, migrations,
module boundaries and common failures.

## Run the checks

From `backend/`:

```bash
./mvnw spotless:apply
./mvnw clean verify
```

`verify` runs the format check, every test (the PostgreSQL ones start a
container through Testcontainers), Spring Modulith's module-boundary check and
the package build. CI runs the same command plus a migration run and a health
smoke test.

The frontend has its own [commands](frontend/README.md#commands) and CI
workflow.

## Branches and releases

Code moves `feature -> Dev -> Release-x.x.x -> Prod`, as in our other
repositories. Nothing deploys: a merge into `Prod` only creates a `vX.X.X` tag
and a GitHub Release.

- Start feature branches from `Dev`, name them `<issue-number>-<short-description>`,
  and open the PR with `gh pr create --base Dev`. A passing PR merges itself.
- Every change on `Dev` flows into the current `Release-x.x.x` branch. A person
  merges its PR into `Prod`; then the **Release** workflow cuts the next one.
- `Closes #N` on a PR into `Dev` does not close the issue, because `Prod` is the
  default branch. Close it by hand after the merge.

See [CI and release promotion](docs/ci-promotion.md) for the workflows, hotfixes
and setup.

## Repository map

| Location | Purpose |
| --- | --- |
| `backend/src/main/java/com/ecillie/fbomanager/` | Spring Modulith modules: `shared`, `persistence`, `web` and one per capability |
| `backend/src/main/resources/db/migration/` | Flyway migrations, the only schema source |
| `backend/src/test/` | Unit, HTTP and PostgreSQL integration tests |
| `frontend/` | React and TypeScript app (shell, eleven sections, shared primitives) and its design guide |
| `docs/` | Guides listed below |
| `.github/workflows/` | CI and release automation |

Further references: [architecture](docs/architecture.md),
[API contract](docs/api-contract.md), [database](docs/database.md),
[security](docs/security.md), and [testing](docs/testing.md). Work is planned
in GitHub issues: epic #48 holds the MVP gates and order.
