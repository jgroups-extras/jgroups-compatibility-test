#!/usr/bin/env bash
# Prints the JGroups releases the suite supports, oldest first, one per line, without the .Final qualifier.
# With --before <version>, prints only the releases older than it, e.g. --before 5.5.9.Final-SNAPSHOT.
set -euo pipefail

FLOOR="5.5.0"
REPOSITORY="https://github.com/belaban/JGroups.git"

BEFORE=""
if [[ $# -eq 2 && "$1" == "--before" ]]; then
  BEFORE=$(grep -Eo '^[0-9]+\.[0-9]+\.[0-9]+' <<< "$2")
elif [[ $# -ne 0 ]]; then
  echo "Usage: $0 [--before <version>]" >&2
  exit 1
fi

# Whether the first x.y.z is lower than the second
lower() {
  [[ "$1" != "$2" && "$(printf '%s\n%s\n' "$1" "$2" | sort -V | head -n 1)" == "$1" ]]
}

# Release tags (jgroups-5.5.8.Final) on GitHub. Maven Central throttles plain clients on shared CI runners
git ls-remote --tags --refs "$REPOSITORY" 'jgroups-*.Final' \
  | grep -Eo 'jgroups-[0-9]+\.[0-9]+\.[0-9]+\.Final$' \
  | sed -E 's/^jgroups-//; s/\.Final$//' \
  | sort -V -u \
  | while read -r version; do
      if lower "$version" "$FLOOR"; then
        continue
      fi
      if [[ -n "$BEFORE" ]] && ! lower "$version" "$BEFORE"; then
        continue
      fi
      echo "$version"
    done
