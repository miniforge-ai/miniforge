<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(dag-executor): wait for the acquire body to start before cancelling it

## Overview

Two `oci_cli_test` tests of `with-acquisition-timeout` assumed the acquire
body starts before the 50ms deadline. When it has not, the deadline's
`future-cancel` cancels a task no thread has started, the body never runs,
and the tests wait for an interrupt or a late result that cannot come. They
now cancel only once the body has started. A new test pins what happens
when the body never starts.

## Motivation

In the Linux dogfood loop's run of `n08-otel-trace-context`, on main at
4fba71ba8, one task's verify gate failed on
`with-acquisition-timeout-hands-a-late-result-to-abandon-test`, which the
task did not touch:

```text
expected: (= [late false] (deref abandoned 2000 :not-abandoned))
  actual: (not (= [{:ok? true, :data {:environment-id "late"}} false] :not-abandoned))
```

The run's other tasks were implementing and verifying in parallel. A failed
verify sends the task back to implement, and that round cannot fix the
test.

`with-acquisition-timeout` runs the body in a `future`, derefs it with the
deadline, and on timeout calls `future-cancel`, which cancels the
underlying `FutureTask` with interruption. A task cancelled before a thread
runs it never runs. So under load, with a 50ms deadline, the body can be
cancelled unrun: nothing was acquired, `abandon!` is correctly not called,
and the test's `abandoned` promise is never delivered.
`with-acquisition-timeout-cancels-the-future-on-timeout-test` has the same
race: its `cancelled?` flag is set only by a body that ran.

Reproduced outside the gate: 300 calls with a 1ms deadline gave one body
that never ran and was not abandoned; the other 299 ran and were abandoned.

## Changes in Detail

`components/dag-executor/test/.../runtime/oci_cli_test.clj` only;
production code is unchanged.

1. Layer 0 `body-start-wait-ms` (2000) and Layer 1 `cancel-once-started`:
   a `future-cancel` replacement that waits for a `started` promise, up to
   that bound, and then calls the real `future-cancel`.
2. Both tests deliver `started` first thing in the body and run
   `with-acquisition-timeout` under
   `(with-redefs [future-cancel (cancel-once-started started)] ...)`, as
   `with-acquisition-timeout-cleanup-survives-a-late-cancel-test` already
   redefines `future-cancel`. Their assertions are unchanged. Calling the
   new helper moves them from Layer 0 to Layer 2; the stratum autofix made
   that move.
3. New `with-acquisition-timeout-never-runs-a-body-cancelled-before-it-starts-test`:
   with `future-call` returning an unsubmitted `FutureTask` (a body no
   thread has started), the caller gets the `:timeout` error and the task is
   cancelled. Running the task afterwards does not run the body, and
   `abandon!` is not called.

## Testing Plan

1. With every future's body delayed 100ms past its 50ms deadline (a
   `future-call` redefinition in a REPL script, not committed), main's
   versions of both tests fail, the abandon test with the message above.
   With this change both pass.
2. `oci-cli-test`: 73 tests, 251 assertions, 0 failures.
   With `future-cancel` redefined to do nothing, the new test fails its
   cancelled, body-not-run and not-abandoned assertions.
3. `stratum-lint --fix` leaves the file unchanged and the plain pass
   reports nothing; clj-kondo reports no errors or warnings.

## Deployment Plan

Test-only change; nothing to deploy.

## Related Issues/PRs

Found by the Linux dogfood loop (`n08-otel-trace-context` run).

## Checklist

- [x] Both changed tests fail on main when the body starts after the deadline
- [x] Adversarial review and pinned-standards check
