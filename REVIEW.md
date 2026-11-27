# Pull Request Reviewing Instructions

## What Important means here
Reserve Important for findings that make the suite miss a wire break, report one that is not there, or stop it
from running on a version it claims to run on. Style, naming and refactoring suggestions are Nit at most.

## JGroups compatibility concerns

- **Hiding a break.** A red result must never turn green by accident. Flag:
  - relaxed assertions, approximate counts where the test needs exact ones, and checks that only look at one node;
  - timeouts or exceptions that are swallowed, logged or retried until the test passes;
  - failures detected from log output instead of state and behaviour.
- **Node-side API.** Code that runs inside a node (`NodeAgent`, `operations`, the stack files in `stacks/`) must work
  on the oldest runnable release. The compiler only sees the pom's JGroups version, so check every JGroups class,
  method and protocol attribute used there against the oldest release. Stack attributes must not use time units
  or attributes added after that release.
- **One JGroups per node.** A node's classpath holds exactly one JGroups version. Flag changes that could put the
  harness's own JGroups dependency on a node, or resolve a version spec to a different jar than the one named.
- **Node lifecycle.** Every forked node is stopped when a test ends, also on failure. Flag leaked processes,
  port clashes between tests, and logs that mix runs.
- **Workflows.** Flag a source build installed into the local repository instead of passed as a jar, a pair job
  that downloads instead of running offline, a pair saved as tested when its suite never ran, and workflow inputs expanded with `${{ }}` inside `run:` instead of
  passed through `env:`.
- **General harness API.** New driver or builder methods must serve more than one scenario. A method added for a
  single test belongs in the test or in an operation.

## Documentation
Check whether the change affects AGENTS.md: build and run commands, workflows, version spec forms, version
ranges or conventions. If it does and the file was not updated, report it. This finding does not count toward the Nit cap.

## Cap the nits
Report at most five Nits per review. If you found more, say "plus N similar items" in the summary.
If everything you found is a Nit, lead the summary with "No blocking issues."

## Do not report
- Anything checkstyle already enforces (`etc/checkstyle.xml`).
- Older JGroups API used on purpose in node-side code because the newer API is missing on older releases.
- Fixed ports and sequential test classes. They are deliberate.
