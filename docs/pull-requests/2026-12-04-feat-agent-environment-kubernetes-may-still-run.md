<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-kubernetes): mark calls whose end kubectl did not see

## Overview

For issue #2507, following PR #2615. The Kubernetes provider now marks an exec, write-file or
read-file failure with `:call/may-still-run? true` in its anomaly data when kubectl started the
call but did not see the command end. The controller then keeps that call in flight until a
cancel whose stop steps all applied, or a verified release, instead of clearing it.

API surface class 1: in-process EDN.

## Layer

Adapters: the provider's call results. Base branch: `main`. Depends on PR #2615 (merged), which
added the mark to the provider protocol.

## Motivation

PR #2615 records each call in the ledger before dispatch and clears it after. A kubectl timeout,
an interrupted caller or an output overflow stops kubectl locally, but the command it sent into
the pod may still be running. Clearing the call then would let a cancel report the environment
stopped while that command runs.

## Changes in Detail

1. `cluster/unseen-endings`: the boundary reasons that end a started call without seeing it
   finish: `kubectl-timeout`, `kubectl-interrupted`, `output-limit-exceeded`.
2. `cluster/marked-if-unseen`: adds the mark to a runner anomaly with one of those reasons.
3. It is applied only to the result of the call sent into the pod: `exec-result` for `exec!`, and
   `files/failed` for `write-file!` and `read-file`.

## Design Notes

Whether to mark depends on where the call ended, not only on the reason. Before every call the
provider reads the namespace to check its UID. That read can time out with the same
`kubectl-timeout` reason, yet nothing was sent into the pod, so it must clear. The mark is
therefore applied after dispatch and never in `guarded`.

Left unmarked:

1. `kubectl-unavailable`: kubectl never started.
2. A scope refusal, `target-missing`, or a failed namespace read: refused before dispatch.
3. A command that exited, zero or not: kubectl saw its end.

Cancel and release are not marked; the contract covers exec and the two file calls.

## Testing Plan

1. `provider_test`:
   1. each of the three unseen endings on the dispatched call marks exec, write and read (9
      cases);
   2. kubectl never starting marks none;
   3. the namespace check timing out before the call marks none, and no exec is sent;
   4. a refused path and a nonzero exit mark none.
2. Component suite: 39 tests, 152 assertions.
3. Mutations, each failing the tests named: no mark (9 failures); marking every failure (3, the
   never-started cases); also marking the guard's read (3, the before-dispatch cases).
4. clj-kondo and stratum-lint are clean; pre-commit passed.

Scripted-runner evidence only; no cluster run is needed for a change to result data.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2507; PR #2615 (the contract); parent tracker issue #2439.

## Checklist

- [x] Mark only dispatched calls whose end kubectl did not see
- [x] Tests for each marked and unmarked ending, with mutations
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
