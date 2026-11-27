#!/usr/bin/env bash
# Prints the JGroups releases the suite supports (5.5.0 and later), oldest first, without the .Final qualifier.
set -euo pipefail

# Set when a run is re-run with debug logging
if [[ "${RUNNER_DEBUG:-}" == 1 ]]; then
  set -x
fi

git ls-remote --tags --refs https://github.com/belaban/JGroups.git 'jgroups-*.Final' \
  | sed -nE 's/.*jgroups-([0-9]+\.[0-9]+\.[0-9]+)\.Final$/\1/p' \
  | sort -V -u \
  | awk -F. '$1 > 5 || ($1 == 5 && $2 >= 5)'
