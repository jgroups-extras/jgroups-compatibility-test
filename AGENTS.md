# Project Context: JGroups Compatibility Test

A harness and a test suite that run mixed-version JGroups clusters to catch wire-compatibility breaks between
releases. Java 25, Maven, TestNG.

## How it works
- Each node is a child JVM whose classpath holds the harness agent, the log4j jars and exactly one JGroups version.
- The test JVM controls each node over JMX through `NodeAgent`. Operations run inside the node, next to its stack.
- A test builds a cluster with a `from` and a `to` version, then moves nodes between them (upgrade, rollback) and
  checks the cluster from state and behaviour: views, digests, exact message counts. Never from log output.
- Node logs go to `target/compatibility/<test class>/node-*.log`. Each cluster build starts with an empty directory.

## Layout
- `src/main/java/org/jgroups/compatibility` -- the harness: cluster builder and drivers, forked nodes, the node
  agent and version resolution.
- `src/main/java/org/jgroups/compatibility/operations` -- operations and protocols that run inside a node.
- `src/main/resources/stacks` -- the stack files nodes run, such as `default-tcp.xml`.
- `src/test/java/org/jgroups/compatibility` -- the tests.
- `src/test/resources/log4j2.xml` -- the only logging configuration, used by the test JVM and forwarded to the nodes.

## Build and test
- `mvn test` -- run every test with the default versions.
- `mvn test -Dtest=<TestClass>` -- run one test class.
- `-Djgroups.cluster.from=<spec>` and `-Djgroups.cluster.to=<spec>` override the versions under test.
  The defaults are `from` = 5.5.0, the oldest supported release, and `to` = the JGroups dependency in the pom.

A version spec is one of:
- a release, such as `5.5.8` (`.Final` is added when there is no qualifier);
- a snapshot or other qualified version present in the local Maven repository;
- a path to a JGroups jar, for example `target/jgroups-*.jar` from a JGroups checkout built with
  `mvn package -DskipTests`. This is how a branch is tested.

Releases are not downloaded. Fetch a missing one first with
`mvn dependency:get -Dartifact=org.jgroups:jgroups:<version>`.

Test classes run one at a time: nodes bind fixed TCP and JMX ports.

## Continuous integration
Each workflow has one `prepare` job (`.github/actions/prepare-pairs`), the only job that downloads: it fetches every
release, builds every `owner/repo:ref` once and saves the Maven repository. The pair jobs (`run-pair.yml`) run Maven
offline, because parallel jobs downloading from Maven Central get throttled.
- `ci.yml` -- every push to `main` and every PR: checkstyle and the default pair.
- `release-pairs.yml` -- every release pair i < j, only when `src/**`, `pom.xml` or `.github/**` change. A pair of
  releases only changes result when the tests change.
- `compatibility.yml` -- nightly: every release against `belaban/JGroups` `master` and `5.5.x` HEAD, plus `5.5.x`
  -> `master`. A pair is skipped until a side or the tests move. Run it by hand with `to` (a release or
  `owner/repo:ref`) and, optionally, `from`. An empty `from` tests every older release.

Built sources reach the harness as jar paths and are never installed: two builds can share a snapshot version.
A failed test shows as an annotation on the run page. A red job without a test report never ran the suite.

## Versions
- **Supported:** 5.5.0 and later. Patch and minor releases from 5.5.0 on must stay compatible with each other.
- **Runnable:** releases with `-Djgroups.version.check` (5.2.23+ and 5.3.1+). Older known breaks are run there to
  check that the harness still detects them.

The harness compiles against the pom's JGroups version, so the compiler does not guard node-side code.
Everything that runs inside a node (`NodeAgent`, `operations`, the stack file) must only use API and protocol
attributes present on the oldest runnable release.

## Conventions
- Never use `var`.
- camelCase identifiers and full names with no abbreviations (`compatibility`, never `compat`).
- Restrict visibility: package-private by default, public only when needed. Prefer `final` and `sealed` types.
- Keep the harness API general: interact with the node's protocol stack and push specialisation into operations
  or into the test. Do not add a driver method for a single scenario.
- Concurrency belongs in the test: run blocking calls on another thread and wait with `Util.waitUntil`.
  Never sleep, and never block without a timeout.
- Javadoc always in block form: the first sentence says what, the following `<p>` blocks say why and give the
  contract, never how. `@param`, `@return` and `@throws` on every method.
- Use `--` and `->` instead of em-dash and arrow symbols in code, comments and docs.

## Reviewing
When reviewing pull requests, read and follow REVIEW.md.

## Maintaining AI context files
When a change alters the layout, build commands, workflows, version ranges or conventions described here,
update AGENTS.md and REVIEW.md in the same change.
