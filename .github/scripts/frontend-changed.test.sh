#!/usr/bin/env bash
# Tests frontend-changed.sh against throwaway repositories.
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/frontend-changed.sh"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=test@example.invalid
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=test@example.invalid

failures=0

expect() {
  local name="$1" want="$2" got
  shift 2
  got="$(bash "${script}" "$@" 2>/dev/null)" || got="exit status $?"
  if [[ "${got}" == "${want}" ]]; then
    echo "ok: ${name}"
  else
    echo "FAIL: ${name}: expected ${want}, got ${got}"
    failures=$((failures + 1))
  fi
}

commit() {
  git add --all
  git commit --quiet --message "$1"
}

# Starts a branch from the base commit and changes one file on it.
change() {
  git checkout --quiet -B change "${base}"
  mkdir -p "$(dirname "$1")"
  echo changed >>"$1"
  commit "change $1"
}

git init --quiet "${work}/origin"
cd "${work}/origin"
mkdir -p backend frontend/src
echo base >backend/App.java
echo base >frontend/src/app.ts
commit base
base="$(git rev-parse HEAD)"

change backend/App.java
expect "a backend-only change skips the checks" false "${base}"

change frontend/src/app.ts
expect "a frontend change runs the checks" true "${base}"

change contracts/openapi/v1.yaml
expect "a contract-only change runs the checks" true "${base}"

change .github/workflows/frontend-checks.yml
expect "a change to the workflow runs the checks" true "${base}"

change .github/scripts/frontend-changed.sh
expect "a change to the script runs the checks" true "${base}"

git checkout --quiet -B change "${base}"
git mv frontend/src/app.ts backend/app.ts
commit "move out of the frontend"
expect "a file moved out of the frontend runs the checks" true "${base}"

change backend/App.java
expect "no base commit runs the checks" true ""
expect "an unknown base commit runs the checks" true 0000000000000000000000000000000000000000

# A shallow clone, as in CI, lacks the base commit until the script fetches it.
git clone --quiet --depth=1 --branch change "file://${work}/origin" "${work}/clone"
cd "${work}/clone"
expect "a base commit missing from a shallow clone is fetched" false "${base}"

cd "${work}"
expect "a directory that is not a repository runs the checks" true "${base}"

if [[ "${failures}" -ne 0 ]]; then
  echo "${failures} test(s) failed."
  exit 1
fi
