#!/usr/bin/env bash
# Tests e2e-changed.sh against throwaway repositories.
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/e2e-changed.sh"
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
mkdir -p backend frontend/src docs
echo base >backend/App.java
echo base >frontend/src/app.ts
echo base >docs/testing.md
commit base
base="$(git rev-parse HEAD)"

change docs/testing.md
expect "a docs-only change skips the job" false "${base}"

change frontend/README.md
expect "Markdown in the frontend skips the job" false "${base}"

change backend/README.md
expect "Markdown in the backend skips the job" false "${base}"

change contracts/README.md
expect "Markdown beside the contract skips the job" false "${base}"

change .github/workflows/checks.yml
expect "another workflow skips the job" false "${base}"

change frontend/src/app.ts
expect "a frontend change runs the job" true "${base}"

change backend/App.java
expect "a backend change runs the job" true "${base}"

change contracts/openapi/v1.yaml
expect "a contract change runs the job" true "${base}"

change .github/workflows/e2e-checks.yml
expect "a change to the workflow runs the job" true "${base}"

change .github/scripts/e2e-changed.sh
expect "a change to the script runs the job" true "${base}"

change .github/scripts/e2e-changed.test.sh
expect "a change to the script's test runs the job" true "${base}"

git checkout --quiet -B change "${base}"
echo changed >>docs/testing.md
echo changed >>backend/App.java
commit "docs and code"
expect "a code change beside a docs change runs the job" true "${base}"

git checkout --quiet -B change "${base}"
git mv frontend/src/app.ts docs/app.ts
commit "move out of the frontend"
expect "a file moved out of the frontend runs the job" true "${base}"

change docs/testing.md
expect "no base commit runs the job" true ""
expect "an unknown base commit runs the job" true 0000000000000000000000000000000000000000

# A shallow clone, as in CI, lacks the base commit until the script fetches it.
git clone --quiet --depth=1 --branch change "file://${work}/origin" "${work}/clone"
cd "${work}/clone"
expect "a base commit missing from a shallow clone is fetched" false "${base}"

cd "${work}"
expect "a directory that is not a repository runs the job" true "${base}"

if [[ "${failures}" -ne 0 ]]; then
  echo "${failures} test(s) failed."
  exit 1
fi
