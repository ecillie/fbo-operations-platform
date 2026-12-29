#!/usr/bin/env bash
# Prints "false" when HEAD leaves everything the browser tests build and run as it was at the
# given base commit, so e2e-checks.yml can skip its steps. Markdown does not count.
# Prints "true" otherwise, including whenever it cannot tell.
# Test: .github/scripts/e2e-changed.test.sh
set -uo pipefail

base="${1:-}"

if [[ -z "${base}" ]]; then
  echo "No base commit to compare with." >&2
  echo true
  exit 0
fi

# CI checks out a single commit, so the base usually has to be fetched.
if ! git cat-file -e "${base}^{commit}" 2>/dev/null; then
  git fetch --quiet --no-tags --depth=1 origin "${base}" >&2
fi

# Exit 0 means no difference; 1 means a difference; anything else means git could not compare.
# A file moved out of these paths still counts: its old path is gone.
if git diff --quiet "${base}" HEAD -- \
  ':(top)frontend' \
  ':(top)backend' \
  ':(top)contracts' \
  ':(top).github/workflows/e2e-checks.yml' \
  ':(top).github/scripts/e2e-changed.sh' \
  ':(top).github/scripts/e2e-changed.test.sh' \
  ':(top,exclude,glob)**/*.md'; then
  echo false
else
  echo true
fi
