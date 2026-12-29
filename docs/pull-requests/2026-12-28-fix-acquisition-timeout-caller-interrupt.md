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
   again. A throw of the cancel or of `abandon!` is suppressed on it
   (`cleanup/after-failure!`).

The body's result is recorded in the wait's state as the body finishes.
When the caller finds the body finished, at the deadline or on an
interrupt, it reads the result from there and does not wait for the
body's thread again.

Before this change the wait threw with the flag cleared, the body ran
on, and a result it returned was not handed to `abandon!`.

## Changes in Detail

| File | Change |
|------|--------|
| `runtime/oci_cli/acquisition.clj` | `with-acquisition-timeout` catches InterruptedException around its wait and runs the cancel or `abandon!` as that exception's cleanup (`cleanup/after-failure!`). The state holds `{::ok result}` once the body finishes, in place of `:finished`, and the deadline branch and the handler read the result from it. The docstring says what an interrupt does. |
| `components/dag-executor/deps.edn` | Lists `ai.miniforge/resource-cleanup`, whose interface `acquisition.clj` now requires. `submodules.clj` already required it before this PR, so the missing entry predates it; the projects supplied the component. |
| `acquisition_interrupt_integration_test.clj` (new, project test) | `test-an-interrupted-caller-cancels-the-body-and-hands-its-result-to-abandon` and its helpers `interrupted-caller` and `interrupted-as-the-body-returns`; `test-a-body-that-has-finished-is-not-waited-for-again` and its helpers `held-after-finishing` and `timed-from-held`. |

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. `test-an-interrupted-caller-cancels-the-body-and-hands-its-result-to-abandon`
   (new, in the project test `acquisition-interrupt-integration-test`,
   since it starts a real process and runs 50 thread races): a caller
   thread is interrupted while the body runs
   `process/run-runtime-timed` on a 10 s `/bin/sleep`. The caller gets an
   InterruptedException with its flag set, the command returns exit 130
   well before 10 s, and that result reaches `abandon!`. A body that
   ignores the interrupt and returns an ok result later has that result
   handed to `abandon!`. A third block covers Overview item 2: 50 times,
   the body interrupts the caller, waits until the caller has taken the
   interrupt, and returns. Each time the result reaches exactly one of
   the caller and `abandon!`, and a caller that got the
   InterruptedException has its flag set.
2. `test-a-body-that-has-finished-is-not-waited-for-again` (new, same
   namespace): `held-after-finishing` holds the body's future from
   completing once the body has returned and its result is recorded,
   for at most three times the test's own wait. The future's timed
   deref waits for that first (`timed-from-held`), so the caller's
   deadline starts once the body is held. With the deadline
   passing then, the caller gets the result at once and `abandon!` is
   not called. With the caller interrupted then, it gets the
   InterruptedException with its flag set and the result goes to
   `abandon!` at once. With an `abandon!` that throws, the caller still
   gets the InterruptedException with its flag set, and that throw is
   among its suppressed.
3. `oci-cli-test` and `oci-cli-security-gate-test`.
4. Mutants, each run and restored in one JVM: the cancel dropped; the
   state change dropped; the flag not set again; the hand-off to
   `abandon!` dropped when the body returned first; the rethrow dropped;
   `after-failure!` replaced by the earlier handler; the handler or the
   deadline branch waiting on the future for the result; the result not
   recorded in the state.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

### Results

`acquisition-interrupt-integration-test` 1, `oci-cli-test` 80 and
`oci-cli-security-gate-test` 37 ran 118 tests and 545 assertions, with
0 failures and 0 errors. The new test took 18, 16 and 19 ms in three
warm runs; on a loaded host, before it moved out of `oci-cli-test`,
274, 203 and 62 ms. In a separate
run of 50 races, the body changed the state first 49 times, the branch
of Overview item 2, and once the caller's wait returned the body's
result with no InterruptedException. The caller changed the state first
in none; the first two blocks cover that branch. Each mutant failed the
new test in its project namespace and was restored: the cancel
dropped, 2 failures; the state change dropped, 52; the flag not set
again, 52; the hand-off dropped, 50.

CI's lint, with clj-kondo 2026.10.26, refused the first rethrow form,
`(throw (:throwable &throw-context))`, as a throw of nil. The catch now
rethrows with slingshot's `(throw+)`, which throws the caught
InterruptedException itself. The same 118 tests then ran, with 545
assertions, 0 failures and 0 errors. The four mutants were again caught,
and a fifth, the rethrow dropped so the catch returns nil, failed the
new test 54 times.

Copilot's review of bd15249de8 found that a wait for the body's future
was left outside the interrupt handler, and that a throw of `abandon!`
in the handler replaced the InterruptedException and left the flag
clear. The two commits after it fix those, each with its rows in
Testing item 2. On c47b2862aa the
same three namespaces ran 119 tests and 555 assertions, with 0
failures and 0 errors; the new test took 31 ms and the first 110 ms.
All nine mutants of Testing item 4 failed the project namespace and
were restored: the cancel dropped, 3 failures; the state change
dropped, 55; the flag not set again, 56; the hand-off dropped, 51; the
rethrow dropped, 60; the earlier handler, 3; the handler waiting on
the future, 9; the deadline branch waiting on it, 1; the result not
recorded, 53.

Copilot's review of 9a271c3c50 found that the 20 ms deadline of
Testing item 2's first row started when the body's future was
submitted, so a body thread that ran more than 20 ms late would fail
the row with no regression. `timed-from-held` now starts it once the
body is held. The same three namespaces ran 119 tests and 555
assertions, with 0 failures and 0 errors, and the nine mutants were
caught again. Two probes of the test itself: with the body's thread
delayed 100 ms the row passes, and with that delay and the earlier
helper the row fails, 1 failure.

### Size

The PR has 212 reportable lines. It had 125 before the review of
bd15249de8. The test moved out of
`oci-cli-test` in two commits, the project test added first and the
component copy removed second, since one move counts both and comes to
205.

## Deployment Plan

No configuration change.

## Related Issues/PRs

None.

## Checklist

1. [x] The new project test has the Apache header; the changed files keep theirs.
2. [x] No new user-facing text.
3. [x] stratum-lint passes on the changed files without warn mode.
4. [x] Results recorded above.
