<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): a governed stale-references check reads the capsule's checkout

## Overview

A step of the governed-mode fix (N11 §6.1), stacked on #3279 (`feat/governed-implement-capsule-reads`). The
`:stale-references` gate, a default gate of implement, runs git and reads files in the host worktree. In a
governed run the host worktree holds the base, not the checkout the agent edits, so the guard refuses the gate.

This PR:

1. Makes the gate's git commands run where `git-change/run` runs them: through the executor in the capsule's
   checkout for a governed run, on the host otherwise.
2. Makes it read a changed file's content in a governed run through the confined capsule read of #3275
   (`git-change/capsule-file-text`).
3. Lets a governed run's phases carry the gate.

Implement stays refused: the guard does not list it yet, and its default `:format` gate still reads the host
worktree's tool configs. A local run is unchanged.

## Layer

Domain: one gate's repository access, and the guard's list. Depends on #3279 (open).

## Motivation

The Known Limits 10 of #3265 lists the phases and gates that read the host worktree. This PR fixes its item 7,
the `:stale-references` gate.

## Changes in Detail

1. `stale-references.repo`:
   1. `checkout` takes the keys of the context that say where `git-change/run` runs: the worktree path, the
      execute function, the executor, the environment and the capsule workdir. It leaves out `:execution/git-env`,
      so a host git inherits this process's environment, as before. Every function here takes it in place of a
      worktree path.
   2. `git` is `git-change/run` over `["git" args...]`, in place of `git -C <worktree>` on the host.
   3. `after-content`: in a governed run (an execute function), `git-change/capsule-file-text`, which reads only
      a regular file that resolves inside the checkout. Otherwise the same host read as before, under the
      worktree path.
   4. `before-content`, `worktree-changed-paths`, `referencing-files` and `first-hit` run their git through `git`.
      `change-base` resolves the base with `git-change/resolve-base` in the checkout, where it used a host
      context.
2. `stale-references.check/check-stale-references` builds the checkout once and passes it on. It skips, with the
   no-worktree warning, only when there is no checkout (`git-change/checkout?`): a governed run's capsule counts
   without a host worktree path.
3. `governed-host-reads/capsule-safe-gates` adds `:stale-references` with its trace. Its tests move the gate off
   the refused lists, and use `:format` for the gate that refuses its phase.

## Behavior Changes

1. A governed run's phase may carry `:stale-references`. Its git runs in the capsule's checkout, and its files are
   read there, so it judges the agent's change against the base.
2. A governed read of a changed file's content reads nothing when the path is a link out of the checkout, names
   `..`, is absolute, or has a line break. The file then counts as having no content after the change, so every
   name it produced counts as removed, as for a deleted file. A local run reads a name with a line break.
3. A local run runs the same git commands as before, in the same directory, with the process's environment.
   `git-change/run` passes the worktree as the process's directory, where `git -C` named it. The one difference:
   an empty worktree path, with which `git -C ""` ran in the process's directory, now fails to start, and the
   gate passes with its git-unavailable warning.

## Known Limits

1. Implement stays refused, by the guard's phase list and by its `:format` gate. `gate/format.clj` uses 8 layers,
   over SL003's budget of 3. The pre-commit stratum lint refuses a commit that changes it, so it needs a
   mechanical split first. The next PRs split it, then make a governed format check build its tool registry
   without the host worktree's `.miniforge/tools`, and lift implement.
2. Each git command and file read is one executor round trip, as for the other capsule gates.
3. Not validated on a real runtime: the tests run the capsule as a local shell (`git-fixtures/capsule-ctx`).
4. As before, `git` uses none of `git-change/git-argv`'s safe defaults, so the capsule checkout's own git config
   can steer these commands, inside the capsule.
5. An exception the execute function throws as `ex-info` is not caught by `git-change/run` and fails the gate
   with a check error, as for the other capsule gates.

## Testing Plan

### New and changed tests

1. `gate.stale-references-test`, `test-a-governed-check-reads-the-capsule-checkout`:
   1. A rename only in the capsule's checkout is judged there, while the host path does not exist; every command
      names the run's executor and environment. The same context without a host worktree path is judged the same
      way. A host run of the same context skips with a warning.
   2. A governed `after-content` reads a file in the checkout. A link out of the checkout, a `..` path to the
      file and its absolute path read nil.
2. The other tests of `repo` pass a checkout map in place of a worktree path.
3. `workflow.governed-host-reads-test` and `governed-guard-registry-test`: `:stale-references` leaves the refused
   lists.

### Counts

1. Under babashka, `stale-references-test`, `governed-host-reads-test` and `git-change-test`: 37 tests, 171
   assertions, 0 failures.
2. 8 mutants, all killed: the governed read unconfined, or the host read for every run; git on the host in a
   governed run; the checkout without the execute function, the executor or the environment; the check skipping
   without a host worktree path; on the JVM, the guard without `:stale-references`
   (`every-registered-gate-is-reviewed-test` and the guard test fail).
3. On the JVM, those namespaces plus `governed-guard-registry-test`, `implement-retry-integration-test` (a local
   run the gate denies) and `capsule-checkout-test`: 51 tests, 333 assertions, 0 failures.
4. The gate and workflow bricks under babashka fail the same tests as on #3279's head.
5. After merging #3279 (with main): item 1's namespaces under babashka, 37 tests, 171 assertions, 0 failures.
   On the JVM, #3279's set (every `release*-test` of phase-software-factory, `capsule-checkout-test`, every gate
   test namespace, `file-context-test`, `explore-test`, `implement-test`, `review-artifact-resolution-test`,
   `verify-test`, the two guard tests, `curator-test` and `implementer-test`) plus
   `implement-retry-integration-test`, 48 namespaces: 613 tests, 2818 assertions, 0 failures.

## Size

`bb pr-budget`: 166/600, against #3279's head.

## Deployment Plan

No config change. Governed mode is opt-in (`--execution-mode governed`); a local run is unchanged.

## Related Issues/PRs

1. #3265: runs a governed run's agent CLI in its capsule; this fixes item 7 of its Known Limits 10.
2. #3275: the confined capsule read this reuses.
3. #3279: implement's own host reads.
4. Next: split `gate/format.clj`; then the governed format check, and the guard allows implement.

## Checklist

1. [x] Each capsule command goes through the executor's own execute function; no branch on runtime kind.
2. [x] The gate reads the capsule the way the other capsule gates do (`git-change/run`,
   `git-change/capsule-file-text`).
3. [x] Tests ship with the code; each new check has a mutant (Counts 2).
4. [x] The gate's trace is in `governed-host-reads`.
