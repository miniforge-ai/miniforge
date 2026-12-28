<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): an interrupted acquire wait cancels the body

## Overview

`acquisition/with-acquisition-timeout` runs an acquire body on a future
and waits for it until a deadline. At the deadline it cancels the body,
and a result the body returns later goes to `abandon!`, which releases
what the body acquired.

An interrupt of the calling thread during that wait now ends it the same
way:

1. When the body is still running, the body is cancelled
   (`future-cancel`), which stops the runtime command it waits on, and a
   result it returns later goes to `abandon!`.
2. When the body returned at that moment, its result goes to `abandon!`,
   since the caller does not receive it.
3. The caller gets the InterruptedException with its interrupt flag set
   again.

Before this change the wait threw with the flag cleared, the body ran
on, and a result it returned was not handed to `abandon!`.

## Changes in Detail

| File | Change |
|------|--------|
| `runtime/oci_cli/acquisition.clj` | `with-acquisition-timeout` catches InterruptedException around its wait; the docstring says what an interrupt does. |
| `oci_cli_test.clj` | New `test-an-interrupted-caller-cancels-the-body-and-hands-its-result-to-abandon` and its helper `interrupted-caller`. |

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. `test-an-interrupted-caller-cancels-the-body-and-hands-its-result-to-abandon`
   (new): a caller thread is interrupted while the body runs
   `process/run-runtime-timed` on a 10 s `/bin/sleep`. The caller gets an
   InterruptedException with its flag set, the command returns exit 130
   well before 10 s, and that result reaches `abandon!`. A body that
   ignores the interrupt and returns an ok result later has that result
   handed to `abandon!`.
2. `oci-cli-test` and `oci-cli-security-gate-test`.
3. Mutants, each run and restored in one JVM: the cancel dropped; the
   state change dropped; the flag not set again.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

`oci-cli-test` 81 and `oci-cli-security-gate-test` 37 ran 118 tests and
495 assertions, with 0 failures and 0 errors. The new test takes 5 ms,
warm best of three. Each of the three mutants failed the new test and
was restored.

## Deployment Plan

No configuration change.

## Related Issues/PRs

None.

## Checklist

1. [x] No new Clojure file; the changed ones keep their Apache header.
2. [x] No new user-facing text.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] Results recorded above.
