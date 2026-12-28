# Project Context: JGroups Compatibility Test

A harness and a test suite that run mixed-version JGroups clusters to catch wire-compatibility breaks between
releases. Java 25, Maven, JUnit Jupiter.

## How it works
- Each node is a child JVM whose classpath holds the harness agent, the log4j jars and exactly one JGroups version.
- The test JVM controls each node over JMX through `NodeAgent`. Operations run inside the node, next to its stack.
- A test builds a cluster with a `from` and a `to` version, then moves nodes between them (upgrade, rollback) and
  checks the cluster from state and behaviour: views, digests, exact message counts. Never from log output.
- Node logs go to `target/compatibility/<test class>/node-*.log`. Each cluster build starts with an empty directory.

## Layout
- `src/main/java/org/jgroups/compatibility/operations` -- operations and protocols that run inside a node.
- `src/main/java/org/jgroups/compatibility/queries` -- queries the test JVM runs against a node's JMX, such as a
  protocol's counters.
- `src/main/resources/stacks` -- the stack files nodes run, such as `tcp.xml`.
- `src/test/resources/log4j2.xml` -- the only logging configuration, used by the test JVM and forwarded to the nodes.

## Build and test
`-Djgroups.cluster.from=<spec>` and `-Djgroups.cluster.to=<spec>` override the versions under test.
`-Djgroups.cluster.stack=<resource>` selects the stack nodes run, `stacks/tcp.xml` by default, or `stacks/tcp-new.xml`
for `NAKACK4`, `UNICAST4` and `FRAG4`.

A version spec is one of:
- a release, such as `5.5.8` (`.Final` is added when there is no qualifier);
- a snapshot or other qualified version present in the local Maven repository;
- a path to a JGroups jar, for example `target/jgroups-*.jar` from a JGroups checkout built with
  `mvn package -DskipTests`. This is how a branch is tested.

Releases are not downloaded. Fetch a missing one first with
`mvn dependency:get -Dartifact=org.jgroups:jgroups:<version>`.

Surefire runs two test classes at a time, one per fork. Each fork's nodes bind their own block of TCP and JMX
ports, which holds at most 10 nodes.

## Continuous integration
A source is built and passed as a jar path, never installed: both sides can share a snapshot version.
`run-pair.yml` runs each pair on every stack in its `STACKS`, one job each. A caller's matrix lists only pairs,
never stacks, and a new stack in `stacks/` is added to `STACKS` and to the choice in `manual.yml`.

## Versions
Every version under test, `from` and `to`, is 5.5.0 or later. Patch and minor releases from 5.5.0 on must stay
compatible with each other.

The harness compiles against the pom's JGroups version, so the compiler does not guard node-side code.
Everything that runs inside a node must only use API and protocol attributes present in 5.5.0.

## Conventions
- Never use `var`.
- camelCase identifiers and full names with no abbreviations (`compatibility`, never `compat`).
- Restrict visibility: package-private by default, public only when needed. Prefer `final` and `sealed` types.
- Keep the harness API general: interact with the node's protocol stack and push specialisation into operations
  or into the test. Do not add a driver method for a single scenario.
- Concurrency belongs in the test: run blocking calls on another thread and wait with Awaitility's `await()`.
  Harness code in `src/main` waits with `Util.waitUntil`, because Awaitility is a test dependency.
  Never sleep, and never block without a timeout.
- Tests assert with AssertJ's `assertThat`, never with JUnit's `Assertions`.
- A test that overrides a protocol property sets it for every stack it runs on. A property applies only to a stack
  with that protocol, and is silently ignored by the others.
- A test of behaviour that only some stacks have is annotated `@EnabledIfProtocol` with the protocols it needs, and is
  skipped on other stacks. Its cluster runs on `JGroupsConfiguration.asDefault(JGroupsConfiguration.DEFAULT_STACK)`,
  or on the stack the annotation names.
- A known break is an accepted difference between versions, and is a constant of `KnownBreak` with the release
  that made the change, a reason and an issue. A test that the break makes fail is annotated `@SkipOnKnownBreak`
  with it. Any other check that must accept the difference asks the constant's `applies()`. Never relax a check
  instead.
- A test class gets its cluster from a `static` `JGroupsClusterExtension` field, built by a lambda written in the test
  class, because `JGroupsClusterBuilder.build()` names the cluster and its log directory after its caller.
- Javadoc always in block form: the first sentence says what, the following `<p>` blocks say why and give the
  contract, never how. `@param`, `@return` and `@throws` on every method.

## Reviewing
When reviewing pull requests, read and follow REVIEW.md.

## Maintaining AI context files
When a change alters the layout, build commands, workflows, version ranges or conventions described here,
update AGENTS.md and REVIEW.md in the same change.
