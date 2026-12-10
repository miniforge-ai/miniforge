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
4. `cluster/exec` takes a nonzero exit as the command's own only when kubectl's stderr ends with
   its closing line, `command terminated with exit code N`, for that same N, and strips that
   line from the command's stderr. Any other nonzero exit, from a dropped stream or a failure
   before the command started, becomes `exec-status-unknown`, which is marked too.
5. The cancel step: a script exit kubectl did not report is `uncertain`, no longer `failed`.

Copilot's first review found the case item 4 covers: kubectl can exit nonzero after its exec
stream drops, without the command's status, and that read as an ordinary exit.

## Design Notes

Whether to mark depends on where the call ended, not only on the reason. Before every call the
provider reads the namespace to check its UID. That read can time out with the same
`kubectl-timeout` reason, yet nothing was sent into the pod, so it must clear. The mark is
therefore applied after dispatch and never in `guarded`.

Left unmarked:

1. `kubectl-unavailable`: kubectl never started.
2. A scope refusal, `target-missing`, or a failed namespace read: refused before dispatch.
3. A command whose exit kubectl reported: zero, or nonzero with its closing line.

Observed on a kind cluster with kubectl v1.35.0: a command exiting 2 or 3 ends kubectl's stderr
with `command terminated with exit code 2` (or 3), directly after the command's own stderr even
without a newline between, and kubectl exits with that code; a missing pod or container exits 1
with `Error from server (...)` and no such line. kubectl's own errors cannot be told from a drop
by their text, so every nonzero exit without the line is treated as possibly still running. That
over-marks a failure before the command started, which keeps the call in flight until cancel or
release; the opposite error would let a running command be cleared. The line counts only when it
ends stderr, so a command printing it before a drop does not pass.

Known limit: client-go treats an exec error stream that closes empty as success, so a stream
closed cleanly mid-command could read as exit 0. Telling that apart needs a per-call completion
marker from the command itself, which an image without a shell cannot give; it is left open.

Cancel and release are not marked; the contract covers exec and the two file calls.

## Testing Plan

1. `provider_test`:
   1. each of the three unseen endings on the dispatched call marks exec, write and read (9
      cases);
   2. kubectl never starting marks none;
   3. the namespace check timing out before the call marks none, and no exec is sent;
   4. a refused path and a command's own nonzero exit mark none;
   5. a dropped stream, and kubectl's closing line printed by the command before a drop, mark all
      three calls as `exec-status-unknown`; a command's own exit 2 returns exit 2 with its
      stderr, kubectl's line removed;
   6. fixtures for a command's nonzero exit now carry kubectl's closing line, as real kubectl
      prints it.
2. Component suite: 40 tests, 166 assertions.
3. Mutations, each failing the tests named: no mark (9 failures); marking every failure (3, the
   never-started cases); also marking the guard's read (3, the before-dispatch cases); trusting
   any nonzero exit (15); accepting kubectl's line anywhere in stderr (6, the spoofed cases).
4. `bb test:kind` on a local kind cluster (kubectl v1.35.0): 7 tests, 47 assertions, including
   the file escape refusals that now rely on kubectl's closing line; no namespaces left.
5. clj-kondo and stratum-lint are clean; pre-commit passed.

## Deployment Plan

Nothing deploys. The component is opt-in.

## Related Issues/PRs

Issue #2507; PR #2615 (the contract); parent tracker issue #2439.

## Checklist

- [x] Mark only dispatched calls whose end kubectl did not see
- [x] Tests for each marked and unmarked ending, with mutations
- [x] Copilot round 1: only a reported exit is the command's own
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
