<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Record each environment call in the ledger before it reaches the provider

## Overview

For issue #2506. Exec, copy and persist calls on a leased environment now record an admission on
the lease's ledger entry before they reach the provider, and clear it once the provider answers.
A cancel that finds such a call still in flight after the provider's stop reports `uncertain`,
not `applied`. A verified release ends every admitted call.

API surface class 1: in-process EDN.

## Layer

Application (the lifecycle's leased calls and cancel), with the pure entry changes they apply.

Base branch: `main`. Depends on nothing open; PR #2607, which it builds on, is merged.

## Motivation

Issue #2506's agency rows ask that admission be persisted before provider dispatch, that a ledger
failure before dispatch leave the provider's call count at zero, and that a failure after
dispatch keep an unknown outcome with the call's identity. Until now `leased` read the entry,
checked it, and called the provider with nothing durable in between. A cancel that landed after
the check could report success while the admitted call still started or ran. The issue records
this window in a comment.

## Changes in Detail

1. `support/admitted!`: for exec, copy and persist, the operations that need a live grant, a
   new admission is written to `:entry/admissions` by compare-and-set after the grant check. It
   holds `:admission/id`, `:admission/operation`, `:admission/controller-id` and `:admission/at`.
   The lease, state and principal are checked inside the compare-and-set. It replaces the second
   entry read that PR #2602 added after the grant lookup; the compare-and-set is now the point a
   racing cancel or release is ordered against.
   1. When the ledger fails, the call is refused with its anomaly and reaches no provider.
   2. When the entry no longer admits the call, it is refused with that reason and the entry is
      left unchanged.
   3. The recorded admission is the decision. A check that fails only after it, as when the
      request expires during the write, does not refuse a call already admitted.
2. `support/cleared!`: once the provider answers, the admission is removed by compare-and-set.
   When the ledger cannot remove it, the entry keeps it: the call's id and operation, outcome
   unknown. A value the call returned is then replaced by the ledger's anomaly; the receipt keeps
   the provider steps and names the ledger's reason. A failed call keeps its failure, whether the
   provider returned it bare (exec, copy) or as the call's value (persist).
   1. A failure the provider marks `:call/may-still-run? true`, such as its client timing out
      after the command may have started, keeps the admission, marked `:admission/end-unseen?`,
      and returns the provider's failure: the remote work may still run. A persist carries the
      mark when any of its paths' reads does, even behind an earlier ordinary failure.
3. `cancel!`: calls admitted before the cancel that a cancelled entry refuses must have ended once
   the provider stopped. That covers exec and copy; persist is still admitted after a cancel. A
   read after the stop checks, and the cancel adds the step `:step/admitted-calls-ended`. The step
   is applied when none of those calls is still admitted, and uncertain when one is or the entry
   cannot be read. A retried cancel stops and checks again. A stop whose steps all applied ends
   the calls already marked end-unseen when the cancel was recorded, whatever their operation and
   even when no exec or copy is in flight, so those leave the entry before the check. A call marked only after that may
   have started after the stop and stays;
   an unconfirmed stop leaves every one, and the cancel stays uncertain.
4. A verified release removes every admission from the entry: the environment is gone, so no call
   runs in it.
5. The provider protocol's `exec!`, `write-file!` and `read-file` docstrings define the
   `:call/may-still-run?` mark. The interface docstrings for `exec!`, `write-file!`, `read-file`, `persist-artifacts!` and
   `cancel!` state this.
6. `receipt/step` builds a receipt step from its name and outcome. The step maps that `support`,
   `cleanup` and `reconcile` built by hand now use it, as does the new step.

## Review Findings

Copilot's first review raised two findings. Both reproduced: the new tests fail against the first
version.

1. A failed persist carries its failure as the call's value, not as a bare anomaly, so when the
   ledger could not clear its admission the caller got `ledger-unavailable` instead of the
   persist's `not-found`. Fixed: the clear checks the value too, as it did for exec and copy.
2. `admitted!` checked the entry a second time after the write. When the request expired during
   the write, that check refused a call whose admission was already recorded, so the call never
   ran or cleared, and every later cancel was uncertain. Fixed: a recorded admission admits the
   call.

A second review raised one more, reproduced the same way. When the Kubernetes provider's exec
times out or is interrupted, only the local `kubectl` process is known to have stopped; the
remote command may still run, yet its admission was cleared. Fixed: the provider contract now
marks such a failure `:call/may-still-run?`, the controller keeps that admission until a
confirmed stop or a verified release ends it, and the caller gets the provider's failure.

A third review raised two more, both reproduced:

1. A persist wraps its reads' failures in the call's value, and reports only the first, so a
   marked read was missed, even behind an earlier ordinary failure. Fixed: the persist result
   carries the mark when any path's failure does.
2. A confirmed stop cleared every mark present after it, including one recorded by a call
   admitted earlier that dispatched and timed out after the stop returned, so the cancel could
   report `applied` while that command ran. Fixed: the cancel snapshots the marked calls when it
   is recorded and clears only those.

A fourth review raised one more, reproduced: a marked persist survives a cancel, so when it was
the only call in flight the cancel had nothing to drain and skipped clearing marks, leaving that
admission after a confirmed stop. Fixed: a confirmed stop retires the snapshotted marked calls
whether or not any call needs the drain check; the drain step is still added only for calls the
cancel refuses.

## Design Notes

The rejected option was a cancel that waits for in-flight calls to end. That needs a sleep loop
and a timeout in the controller, and it would block on a call whose controller died. Reporting
`uncertain` and letting the caller retry keeps the answer true without a wait. An admission left
by a dead controller stays until a verified release, and until then a cancel is uncertain, which
is the actual state.

Readiness and the artifacts read record no admission: they change nothing in the environment.
Cancel and release record none either; admissions are ordered against them.

## Not in This PR

1. Append-only history of admissions and decisions, the issue's protected-history row. An
   admission lives on the mutable entry and is removed when its call ends; the receipt is the
   record of the call.
2. Reconciling an admission left by a dead controller, other than by a verified release.
3. The Kubernetes provider setting `:call/may-still-run?` on its exec, write and read
   timeouts, interruptions and output-limit stops. That provider lives in
   `components/agent-environment-kubernetes`; until it sets the mark, such a failure clears its
   admission as before.
4. Real-provider evidence. A takeover racing a queued old-generation call is refused by the
   compare-and-set as a stale lease, in fake-provider tests only.

## Testing Plan

1. `admissions_test`:
   1. With the ledger refusing writes, exec, write, read and persist are refused as
      `ledger-unavailable`, and the provider receives none of them.
   2. A cancel that lands just before the admission is written refuses the exec as
      `environment-cancelled`, with no provider exec call and no admission left.
   3. With the ledger refusing the clear, exec returns `ledger-unavailable`, its receipt is applied
      with that reason, and the entry shows the exec in flight. Then a cancel is uncertain, and a
      verified release removes the admission.
   4. A failed provider call whose admission the ledger cannot clear returns the provider's
      anomaly unchanged; a persist of a missing path returns its `not-found`.
   5. An exec whose request expires while its admission is written runs once and leaves no
      admission.
   6. A cancel while an exec runs is uncertain, with `:step/admitted-calls-ended` uncertain. Once
      the exec returns, nothing is in flight and a retried cancel is applied.
   7. An exec the provider marks `:call/may-still-run?` returns that failure and stays in flight;
      a cancel whose stop the provider cannot confirm is uncertain and leaves it; a confirmed stop
      is applied and ends it. A persist whose only read is marked, and one whose marked read sits
      behind an ordinary failure, stay in flight; with only that persist in flight, a confirmed
      stop is applied and ends it. A call marked only after the stop keeps the cancel uncertain.
   8. A cancel whose provider stop ends the running exec is applied, and uncertain when the entry
      cannot be read after the stop.
   9. A cancel while a persist runs is applied, and the finished persist leaves no admission.
2. `artifacts_test`: two tests that refused every ledger write now let the admission through, and
   its clear where needed, so they test what they did before.
3. Mutation check: with each of the 23 new checks removed in turn, at least one test fails.
4. The agent-environment suite passes: 148 tests with 572 assertions. clj-kondo and stratum-lint
   are clean.

Fake-provider evidence only. Receipts stay `:profile/unqualified`.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2506; parent tracker issue #2439. Builds on PR #2607 (merged).

## Checklist

- [x] Admissions recorded before dispatch and cleared after, cancel checks them, with tests and a
      mutation check
- [ ] CI green, Copilot threads resolved, squash-merged
