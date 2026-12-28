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
| `oci_cli_test.clj` | New `test-an-interrupted-caller-cancels-the-body-and-hands-its-result-to-abandon` and its helpers `interrupted-caller` and `interrupted-as-the-body-returns`. |

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. `test-an-interrupted-caller-cancels-the-body-and-hands-its-result-to-abandon`
   (new): a caller thread is interrupted while the body runs
   `process/run-runtime-timed` on a 10 s `/bin/sleep`. The caller gets an
   InterruptedException with its flag set, the command returns exit 130
   well before 10 s, and that result reaches `abandon!`. A body that
   ignores the interrupt and returns an ok result later has that result
   handed to `abandon!`. A third block covers Overview item 2: 50 times,
   the body interrupts the caller, waits until the caller has taken the
   interrupt, and returns. Each time the result reaches exactly one of
   the caller and `abandon!`, and a caller that got the
   InterruptedException has its flag set.
2. `oci-cli-test` and `oci-cli-security-gate-test`.
3. Mutants, each run and restored in one JVM: the cancel dropped; the
   state change dropped; the flag not set again; the hand-off to
   `abandon!` dropped when the body returned first.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

`oci-cli-test` 81 and `oci-cli-security-gate-test` 37 ran 118 tests and
545 assertions, with 0 failures and 0 errors. The new test takes 62 ms,
warm best of three (274, 203 and 62 ms on a loaded host). In a separate
run of 50 races, the body changed the state first 49 times, the branch
of Overview item 2, and once the caller's wait returned the body's
result with no InterruptedException. The caller changed the state first
in none; the first two blocks cover that branch. Each mutant failed the
new test and was restored: the cancel dropped, 3 failures; the state
change dropped, 52; the flag not set again, 52; the hand-off dropped,
48.

## Deployment Plan

No configuration change.

## Related Issues/PRs

None.

## Checklist

1. [x] No new Clojure file; the changed ones keep their Apache header.
2. [x] No new user-facing text.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] Results recorded above.
