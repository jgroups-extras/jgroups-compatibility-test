#!/usr/bin/env bash
# Writes the result of each pair in a workflow run as a shields endpoint file, which the README badges read.
# Only a successful pair is passing. A pair that did not run gets no file and keeps its last result.
# Usage: pair-badges.sh <owner/repo> <run id> <output directory>
set -euo pipefail

# Set when a run is re-run with debug logging
if [[ "${RUNNER_DEBUG:-}" == 1 ]]; then
  set -x
fi

REPOSITORY="$1"
RUN_ID="$2"
OUTPUT="$3"

# Prints each job of the run as "<name><tab><conclusion>", the latest attempt of each job, also after a re-run.
# A job that has not finished has no conclusion
list_jobs() {
  gh api --paginate "repos/$REPOSITORY/actions/runs/$RUN_ID/jobs?per_page=100" \
    --jq '.jobs[] | [.name, .conclusion // ""] | @tsv'
}

# Writes one endpoint file.
# Usage: write_badge <file> <message> <color>
write_badge() {
  jq -n --arg message "$2" --arg color "$3" '{schemaVersion: 1, label: "", message: $message, color: $color}' > "$1"
}

PAIR_PATTERN='^Pair \((.+), (.+)\) / Run$'

mkdir -p "$OUTPUT"

# Not inside $(...) or a pipe into the loop, where a failed call would not stop the script
JOBS=$(mktemp)
list_jobs > "$JOBS"

while IFS=$'\t' read -r name conclusion; do
  if [[ ! "$name" =~ $PAIR_PATTERN ]]; then
    continue
  fi
  from="${BASH_REMATCH[1]}"
  to="${BASH_REMATCH[2]}"
  # Named like the pair's log artifact, without the / and : of a source
  file="$OUTPUT/$(printf '%s' "$from-to-$to" | tr -c 'A-Za-z0-9._-' '_').json"

  case "$conclusion" in
    success)
      write_badge "$file" passing brightgreen
      ;;
    skipped | '')
      echo "Pair ($from, $to) did not run, its badge keeps its last result"
      continue
      ;;
    *)
      write_badge "$file" failing red
      ;;
  esac
  echo "Pair ($from, $to): $conclusion -> $file"
done < "$JOBS"
