<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(dag-executor): the capture-limit SIGKILL test runs as a project test

## Overview

`oci-cli-test` had one test that takes about one second:
`runtime-runner-kills-a-term-ignoring-child-past-the-capture-limit-test`.
It starts a writer that ignores SIGTERM, and the runner stops it with the
SIGKILL that follows a one-second grace period. This PR moves it to
`projects/miniforge/test`, as
`oci-capture-limit-integration-test/test-a-term-ignoring-writer-is-killed-past-the-capture-limit`.
Its assertions are unchanged.

## Motivation

`frameworks/polylith.mdc` places a test of 100 ms or more under
`projects/<name>/test`. The pre-commit hook runs component tests, so this
test added a second to every commit that ran `oci-cli-test`.

## Changes in Detail

| File | Change |
|------|--------|
| `components/dag-executor/test/.../runtime/oci_cli_test.clj` | The test is removed, with the three defs only it used: `term-ignoring-writer-args`, `shell-runtime`, `kill-escalation-slack-ms`. `small-capture-bytes`, `stop-deadline-ms` and `small-capture-drain` move to the support namespace; its other capture-limit test (29 ms, so it stays) refers them from there. |
| `components/dag-executor/test/.../runtime/oci_cli_test_support.clj` | Gains those three helpers, public, so both tests share them. |
| `projects/miniforge/test/ai/miniforge/dag_executor/oci_capture_limit_integration_test.clj` | New. The test and the three defs only it used. It refers the support namespace's drain and deadline; the `:integration` alias has the component's test directory on its classpath, as the Kubernetes project tests' fixtures need. It calls the public `oci-cli.process/run-runtime-timed`, not `private-fn`. |

The test name follows `testing/standards.mdc`: `test-<behavior>`, with a
"given … → …" `testing` string. It carries `:integration true`, as the
other tests in that directory do.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`, `GIT_CONFIG_NOSYSTEM=1` and
`GIT_CONFIG_GLOBAL=/dev/null`, through the shared JVM scheduler with every
CPU visible to the JVM.

1. `oci-cli-test`, `oci-cli-fake-runtime-test` (it also uses the
   support namespace) and the new project test; then the project test
   alone on the project's `:integration` classpath, as
   `bb test:integration` runs it.
2. Time the test warm, best of three, in its old place (main's
   `oci-cli-test`) and its new one.
3. clj-kondo on the changed Clojure files.

### Results

1. `oci-cli-test` (79 tests), `oci-cli-fake-runtime-test` (9) and the
   project test (1): 89 tests, 325 assertions, 0 failures, 0 errors. On
   the `:integration` classpath the project test passes, in 1015 ms.
2. Warm best of three: 1015 ms in `oci-cli-test` (runs 1018, 1024,
   1015 ms) and 1016 ms as the project test (runs 1019, 1016, 1024 ms).
   The time moves out of the component suite; the test itself does not
   change.
3. clj-kondo on the three changed Clojure files: 0 errors, 0 warnings.

## Deployment Plan

Test-only change. `bb test:integration` and CI's full suite run the
project test.

## Related Issues/PRs

None.

## Checklist

1. [x] Apache header on the new Clojure file and this doc.
2. [x] The test of 100 ms or more is under `projects/miniforge/test`.
3. [x] Results recorded above.
