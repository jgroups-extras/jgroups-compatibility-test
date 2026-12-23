#!/usr/bin/env bash
# Writes the result of each pair in a workflow run as a shields endpoint file, which the README badges read.
# A pair runs one job per stack. It is passing when every stack job succeeded and failing when any of them failed or
# was cancelled. A pair that did not run on every stack gets no file and keeps its last result.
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

PAIR_PATTERN='^Pair \((.+), (.+)\) / Run \(.+\)$'

mkdir -p "$OUTPUT"

# Not inside $(...) or a pipe into the loop, where a failed call would not stop the script
JOBS=$(mktemp)
list_jobs > "$JOBS"

# The result of each pair over its stack jobs, which is passing, failing or skipped, keyed by "<from><tab><to>"
declare -A RESULTS=()

while IFS=$'\t' read -r name conclusion; do
  if [[ ! "$name" =~ $PAIR_PATTERN ]]; then
    continue
  fi
  pair="${BASH_REMATCH[1]}"$'\t'"${BASH_REMATCH[2]}"

  case "$conclusion" in
    success) result=passing ;;
    skipped | '') result=skipped ;;
    *) result=failing ;;
  esac

  # A failed stack fails the pair, a stack that did not run leaves it unknown, and only all passing passes it
  case "${RESULTS[$pair]:-passing}/$result" in
    failing/* | */failing) RESULTS[$pair]=failing ;;
    skipped/* | */skipped) RESULTS[$pair]=skipped ;;
    *) RESULTS[$pair]=passing ;;
  esac
done < "$JOBS"

for pair in "${!RESULTS[@]}"; do
  IFS=$'\t' read -r from to <<< "$pair"
  # Without the / and : of a source
  file="$OUTPUT/$(printf '%s' "$from-to-$to" | tr -c 'A-Za-z0-9._-' '_').json"

  case "${RESULTS[$pair]}" in
    passing)
      write_badge "$file" passing brightgreen
      ;;
    failing)
      write_badge "$file" failing red
      ;;
    skipped)
      echo "Pair ($from, $to) did not run on every stack, its badge keeps its last result"
      continue
      ;;
  esac
  echo "Pair ($from, $to): ${RESULTS[$pair]} -> $file"
done
