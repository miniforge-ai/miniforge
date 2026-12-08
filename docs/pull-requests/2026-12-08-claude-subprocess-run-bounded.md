<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(subprocess): run one command to its end under a deadline

## Layer

Foundations (infrastructure utility). First of two stacked PRs for dogfood
finding 56.

## Overview

Adds `subprocess/run-bounded`. It runs one command to its end under a
deadline over the whole call. Both output streams are drained under a byte
limit. When the call ends any way other than a clean exit, the whole
process tree is stopped. The ending is returned as data:

- `{:outcome :exited :exit n :out s :err s}`
- `{:outcome :timed-out | :overflowed | :interrupted :out s :err s}`
- `{:outcome :not-started}` when the program or directory does not exist

It composes the two pieces the component already has: `drain-stream`
(bounded capture) and `stop-tree!` (stopping a child and its descendants).

## Motivation

Dogfood finding 56: task worktrees commit hook-free on purpose, so the
repository's pre-commit stratum-lint never runs on agent commits. In run 15
an over-budget namespace (SL003) passed the implement gates and four verify
rounds, and only the reviewer caught it. The follow-up PR adds a `:repo-lint`
gate that runs a linter the repository declares. On the host, that gate
needs to run a command that may hang or flood its output without holding
the phase or growing the heap. `run-bounded` is that primitive.

It lives in `subprocess` because the component already owns bounded capture
and process-tree termination. Other bounded runners (verify's test run, the
Kubernetes process boundary, the worktree executor) do the same composition
by hand. Moving them onto this function is follow-up work, not part of this
PR.

## Changes in Detail

1. `subprocess/run.clj` (new):
   - `started` starts the argv in `:dir`, or in this process's directory
     when `:dir` is nil. It closes stdin at once, so a command that reads
     input sees end-of-file instead of waiting out the deadline. An
     `IOException` at start (no such program or directory) is
     `:not-started`.
   - `ending` waits for the process and both drains against one deadline.
   - `outcome` stops the tree and cancels the drains for every ending but
     `:exited`. It sets the interrupt flag again on `:interrupted`.
   - `run-bounded` computes the deadline before starting anything, so a call
     without `:timeout-ms` throws before there is a process to leave
     running.
2. `subprocess/interface.clj`: `run-bounded` pass-through and docstring.

## Testing Plan

`run_test.clj` runs real child processes:

- exit 3 with text on both streams reaches `:exited` with both texts.
- `cat` ends on the closed stdin.
- `sleep 600` with a 300 ms deadline is `:timed-out` well within 10 s.
- `yes` with a 64-byte limit is `:overflowed`, with the head kept.
- A missing program and a missing directory are each `:not-started`.
- No `:dir` runs in the JVM's directory.
- No `:timeout-ms` throws, and the `touch` command never ran.

The last two cases failed before the fix. The first returned `:not-started`.
The second started the process before throwing, which left an orphaned
`sleep 30` during the probe.

`clj-kondo` and stratum-lint are clean on the changed files.

## Deployment Plan

No caller in this PR. It ships with the next PR, which adds the
`:repo-lint` gate.

## Related Issues/PRs

- Dogfood finding 56 (run 15 of `work/n08-privacy-retention.spec.edn`).
- Next: `feat(gate): :repo-lint runs the repository's declared linters in the
  implement gates`.

## Checklist

- [x] Tests with code
- [x] Apache header
- [x] Layer budget (stratum-lint clean)
- [x] Under commit and PR budgets
