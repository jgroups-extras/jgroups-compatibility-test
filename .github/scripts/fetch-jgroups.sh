#!/usr/bin/env bash
# Makes a JGroups version available to the harness and prints the value -Djgroups.cluster.from/to takes.
# A release goes into the local repository and prints as is.
# A source (owner/repo:ref, the ref a branch or a tag) is built into target/jgroups/<spec with / and : as _> and
# prints as the jar's path; one already there is not built again. It is never installed: both sides of a pair can be
# sources with the same snapshot version.
# Usage: fetch-jgroups.sh <spec>
set -euo pipefail

# Only the value goes to stdout.
# Everything else, Maven and git included, goes to stderr
exec 3>&1 1>&2

# Set when a run is re-run with debug logging
QUIET=--quiet
if [[ "${RUNNER_DEBUG:-}" == 1 ]]; then
  set -x
  QUIET=
fi

# What to build or download.
# It can be a version, e.g., `5.5.8`, or a repository as `belaban/jgroups:master`.
SPEC="$1"

if [[ "$SPEC" != */* ]]; then
  VERSION="$SPEC"
  if [[ "$SPEC" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    VERSION="$SPEC.Final"
  fi
  mvn --batch-mode --no-transfer-progress dependency:get -Dartifact="org.jgroups:jgroups:$VERSION" -Dtransitive=false
  echo "$SPEC" >&3
  exit 0
fi

BUILT="$PWD/target/jgroups/${SPEC//[\/:]/_}"
if ls "$BUILT"/jgroups-*.jar >&3 2> /dev/null; then
  exit 0
fi

SOURCE=$(mktemp -d)
git clone $QUIET --depth 1 --branch "${SPEC#*:}" "https://github.com/${SPEC%%:*}.git" "$SOURCE"
echo "Building $SPEC at $(git -C "$SOURCE" rev-parse HEAD)"

mvn --batch-mode --no-transfer-progress -f "$SOURCE/pom.xml" package -Dmaven.test.skip=true
mkdir -p "$BUILT"
cp "$SOURCE"/target/jgroups-*.jar "$BUILT/"
ls "$BUILT"/jgroups-*.jar >&3
