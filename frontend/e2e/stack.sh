#!/usr/bin/env bash
# Starts the stack the browser tests run against: compose services, the built API and the built
# web preview on http://localhost:5173.
#
# EVERY RUN DELETES THE LOCAL DEVELOPMENT DATABASE of the fbo-manager-backend compose project.
#
# Needs Docker, JDK 25, Node 24 with Corepack and installed frontend dependencies. Settings come
# from the environment, then backend/.env, or backend/.env.example when there is no .env.
# Stays in the foreground. On exit it stops the API and the preview; the containers keep running.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
backend="$root/backend"
frontend="$root/frontend"
project=fbo-manager-backend
web_port=5173
keycloak_port=8180

fail() {
    echo "stack.sh: $*" >&2
    exit 1
}

api_pid=
web_pid=
bootstrap_file=

cleanup() {
    local pid
    for pid in $web_pid $api_pid; do
        kill "$pid" 2>/dev/null || true
    done
    for pid in $web_pid $api_pid; do
        wait "$pid" 2>/dev/null || true
    done
    if [ -n "$bootstrap_file" ]; then
        rm -f "$bootstrap_file"
    fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

env_file="$backend/.env"
[ -f "$env_file" ] || env_file="$backend/.env.example"

caller_database_url="${FBO_DATABASE_URL:-}"
caller_migration_url="${FBO_MIGRATION_DATABASE_URL:-}"
# Sourcing overwrites, so the caller's variables are put back on top of the file's.
caller_env="$(export -p)"
set -a
# shellcheck disable=SC1090
source "$env_file"
set +a
eval "$caller_env"
unset SPRING_PROFILES_ACTIVE FBO_ADMIN_BOOTSTRAP_ENABLED

export FBO_DATABASE_PORT="${FBO_DATABASE_PORT:-5432}"
api_port="${FBO_API_PORT:-8080}"
management_port="${FBO_MANAGEMENT_PORT:-8081}"

# A URL in the file can lag behind the port, and whatever listens there is another database.
database_url="jdbc:postgresql://localhost:$FBO_DATABASE_PORT/${FBO_DATABASE_NAME:-fbo_manager}"
export FBO_DATABASE_URL="${caller_database_url:-$database_url}"
export FBO_MIGRATION_DATABASE_URL="${caller_migration_url:-$database_url}"
for url in "$FBO_DATABASE_URL" "$FBO_MIGRATION_DATABASE_URL"; do
    case "$url" in
        *//localhost:"$FBO_DATABASE_PORT"/* | *//127.0.0.1:"$FBO_DATABASE_PORT"/*) ;;
        *) fail "a database URL in the environment does not point at localhost:$FBO_DATABASE_PORT" ;;
    esac
done

listening() {
    (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null || (exec 3<>"/dev/tcp/::1/$1") 2>/dev/null
}

# This project's own containers are replaced below, so the ports they publish count as free.
own_ports="$(docker ps --filter "label=com.docker.compose.project=$project" --format '{{.Ports}}')"
for port in "$FBO_DATABASE_PORT" "$keycloak_port" "$api_port" "$management_port" "$web_port"; do
    case "$own_ports" in
        *":$port->"*) continue ;;
    esac
    if listening "$port"; then
        fail "port $port is already in use; nothing was stopped or changed"
    fi
done

# Both builds come before the database is deleted, so a broken build costs no data.
(cd "$backend" && ./mvnw --batch-mode --quiet -DskipTests package)
(cd "$frontend" && corepack pnpm build)

# The explicit project name keeps COMPOSE_PROJECT_NAME from aiming `down --volumes` elsewhere.
compose() {
    docker compose --project-name "$project" --file "$backend/compose.yaml" \
        --env-file "$env_file" "$@"
}
compose down --volumes
compose up --detach --wait postgres keycloak

java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
jar="$backend/target/fbo-manager-0.0.1-SNAPSHOT.jar"

SPRING_PROFILES_ACTIVE=migrate "$java" -jar "$jar"

# The subject is that of fbo-test-user in keycloak/fbo-local-realm.json. mktemp creates mode 600.
bootstrap_file="$(mktemp)"
cat >"$bootstrap_file" <<JSON
{
  "issuer": "$FBO_OIDC_ISSUER",
  "subject": "00000000-0000-4000-8000-000000000001",
  "firstName": "Synthetic",
  "lastName": "Administrator",
  "email": "fbo-test-user@example.test",
  "phone": "555-0100"
}
JSON
FBO_ADMIN_BOOTSTRAP_ENABLED=true FBO_ADMIN_BOOTSTRAP_FILE="$bootstrap_file" \
    SPRING_PROFILES_ACTIVE=admin-bootstrap "$java" -jar "$jar"
rm -f "$bootstrap_file"

"$java" -jar "$jar" &
api_pid=$!

# Vite runs without a pnpm wrapper, so that the PID stopped on exit is the server's own.
cd "$frontend"
FBO_DEV_API_TARGET="http://127.0.0.1:$api_port" \
    node node_modules/vite/bin/vite.js preview --port "$web_port" --strictPort &
web_pid=$!

running() {
    kill -0 "$api_pid" 2>/dev/null || fail "the API exited"
    kill -0 "$web_pid" 2>/dev/null || fail "the web preview exited"
}

deadline=$((SECONDS + 120))
until curl --fail --silent --output /dev/null \
    "http://127.0.0.1:$management_port/actuator/health/readiness" &&
    curl --fail --silent --output /dev/null "http://localhost:$web_port/"; do
    running
    [ "$SECONDS" -lt "$deadline" ] || fail "the stack did not answer within 120 seconds"
    sleep 1
done
running
echo "stack.sh: ready at http://localhost:$web_port"

while true; do
    running
    sleep 1
done
