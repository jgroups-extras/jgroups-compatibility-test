#!/usr/bin/env bash
# Prepares the pairs of a workflow run. It is the only step of a run that downloads anything, so the pair jobs can
# run Maven offline: dozens of jobs resolving from Maven Central at once get throttled (429).
#
# Usage: prepare-pairs.sh <pairs.json>
#   pairs.json is a JSON array of {name, from, to, key}. An empty from or to means the pom default, an empty name
#   means "<from> -> <to>". A side is a release (5.5.8, 5.5.8.Final) or a source (owner/repo:ref).
#
# Resolves the harness build (plugins, dependencies, surefire provider), fetches every release once and builds every
# source once into target/jgroups/<source>/. Writes to $GITHUB_OUTPUT:
#   pairs      the pair names, the matrix of the pair jobs
#   specs      name -> {from, to, fromCommit, toCommit, key}, with from and to as the harness takes them
#   cache-key  the key the local Maven repository should be saved under
#   jars       true when sources were built into target/jgroups
set -euo pipefail

MVN=(mvn --batch-mode --no-transfer-progress)
RELEASE='^[0-9]+\.[0-9]+\.[0-9]+(\.[A-Za-z0-9-]+)?$'
SOURCE='^([A-Za-z0-9-]+/[A-Za-z0-9._-]+):([A-Za-z0-9._/-]+)$'
BUILDS="target/jgroups"
RESOLVED="$RUNNER_TEMP/resolved.jsonl"

PAIRS=$(cat "$1")

if [[ $(jq 'length' <<< "$PAIRS") -eq 0 ]]; then
  echo "Nothing to prepare"
  {
    echo "pairs=[]"
    echo "specs={}"
    echo "cache-key="
    echo "jars=false"
  } >> "$GITHUB_OUTPUT"
  exit 0
fi

# The pom defaults, read only when a pair leaves a side empty
pom_property() {
  "${MVN[@]}" --quiet help:evaluate -Dexpression="$1" -DforceStdout
}

FROM_DEFAULT=""
TO_DEFAULT=""
if jq -e 'any(.[]; (.from // "") == "")' <<< "$PAIRS" > /dev/null; then
  FROM_DEFAULT=$(pom_property jgroups.cluster.from)
fi
if jq -e 'any(.[]; (.to // "") == "")' <<< "$PAIRS" > /dev/null; then
  TO_DEFAULT=$(pom_property jgroups.cluster.to)
fi

PAIRS=$(jq -c --arg from "$FROM_DEFAULT" --arg to "$TO_DEFAULT" '
  map(.from = (if (.from // "") == "" then $from else .from end)
      | .to = (if (.to // "") == "" then $to else .to end)
      | .name = (if (.name // "") == "" then "\(.from) -> \(.to)" else .name end)
      | .key = (.key // ""))' <<< "$PAIRS")

# Compiles the harness and resolves every plugin, including the surefire provider, which is only resolved when
# surefire runs. No test matches, so no node starts.
"${MVN[@]}" test -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false

RELEASES=()
: > "$RESOLVED"
for spec in $(jq -r '[.[] | .from, .to] | unique | .[]' <<< "$PAIRS"); do
  if [[ "$spec" =~ $RELEASE ]]; then
    # Same rule as JGroupsVersion: a version without a qualifier means the .Final release
    version="$spec"
    if [[ "$spec" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
      version="$spec.Final"
    fi

    "${MVN[@]}" dependency:get -Dartifact="org.jgroups:jgroups:$version" -Dtransitive=false
    RELEASES+=("$version")
    jq -nc --arg spec "$spec" '{spec: $spec, value: $spec, commit: ""}' >> "$RESOLVED"
  elif [[ "$spec" =~ $SOURCE ]]; then
    repository="${BASH_REMATCH[1]}"
    ref="${BASH_REMATCH[2]}"
    name=$(tr -c 'A-Za-z0-9._-' '_' <<< "$spec" | sed 's/_$//')
    source="$RUNNER_TEMP/jgroups-source/$name"

    # A fetch by ref takes a branch, a tag or a commit SHA
    git init --quiet "$source"
    git -C "$source" fetch --quiet --depth 1 "https://github.com/$repository.git" "$ref"
    git -C "$source" checkout --quiet FETCH_HEAD

    # package, never install: two sources can share a snapshot version, and one would replace the other
    "${MVN[@]}" -f "$source/pom.xml" package -Dmaven.test.skip=true

    jars=("$source"/target/jgroups-*.jar)
    if [[ ${#jars[@]} -ne 1 || ! -f "${jars[0]}" ]]; then
      echo "::error::Expected one jar in $source/target, found: ${jars[*]}"
      exit 1
    fi

    # The harness names the version after the jar's file name, so the directory keeps the sources apart
    mkdir -p "$BUILDS/$name"
    cp "${jars[0]}" "$BUILDS/$name/"
    jq -nc --arg spec "$spec" --arg value "$BUILDS/$name/$(basename "${jars[0]}")" \
          --arg commit "$(git -C "$source" rev-parse HEAD)" \
          '{spec: $spec, value: $value, commit: $commit}' >> "$RESOLVED"
  else
    echo "::error::'$spec' is neither a release (5.5.8) nor a source (owner/repo:ref)"
    exit 1
  fi
done

SPECS=$(jq -c --slurpfile resolved "$RESOLVED" '
  ($resolved | map({key: .spec, value: .}) | from_entries) as $r
  | map({key: .name,
         value: {from: $r[.from].value, to: $r[.to].value,
                 fromCommit: $r[.from].commit, toCommit: $r[.to].commit, key: .key}})
  | from_entries' <<< "$PAIRS")

# Same pom and same releases: the same repository content, whatever the sources built
RELEASES_HASH=$(printf '%s\n' "${RELEASES[@]}" | sort -u | sha256sum | cut -c1-16)

JARS=false
if [[ -d "$BUILDS" ]]; then
  JARS=true
fi

{
  echo "pairs=$(jq -c 'map(.name)' <<< "$PAIRS")"
  echo "specs=$SPECS"
  echo "cache-key=maven-$POM_HASH-$RELEASES_HASH"
  echo "jars=$JARS"
} >> "$GITHUB_OUTPUT"
