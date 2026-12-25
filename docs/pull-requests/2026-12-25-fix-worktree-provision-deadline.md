<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): end worktree provisioning by the run's deadline

## Overview

A governed run provisions a host worktree before it acquires its
capsule (`workflow.governed-environment/acquire!`). The runner gives
both the same env-config, which in PR #3328 carries the run's deadline as
`:deadline-ms`. The worktree executor ignored it, so provisioning ran to
its end however late it was. This PR makes the worktree executor end
provisioning by `:deadline-ms` when env-config has it:

1. The JVM-wide `worktree-lock` is now a `ReentrantLock`, not a
   monitor. With a deadline, the wait for it is `tryLock` with the time
   left. A cancel interrupts that wait and returns `:exec-interrupted`.
   Without a deadline the wait is `lock`: untimed and not interruptible,
   as the monitor was.
2. Each `git worktree add` gets the time left as its timeout. Past the
   deadline it does not run.
3. The submodule initialization gets the configured 120 s or the time
   left, whichever is less.
4. Cleanup is not bounded: the removal and prune after a failed add, and
   the submodule rollback. Before the prune it now runs
   `git worktree unlock` on the path. An add killed before git can clean
   up leaves the worktree's entry locked, and prune skips a locked entry.
5. A deadline that passes before or during provisioning returns the
   `:timeout` error with the catalog text `:worktree/deadline-passed`.

Without `:deadline-ms` nothing changes. On main no caller passes it to a
worktree executor.

## Motivation

Copilot found this on PR #3328 (thread 5054056496). That PR gives a
governed run a deadline and its capsule the same deadline. Provisioning
the host worktree came first and ignored it, through three waits:

1. `provision/create-worktree` and `create-empty-worktree` each took
   `worktree-lock` with `locking`. Every worktree creation in the
   process takes it, including the parallel tasks of a DAG run, so the
   wait grows with the number of tasks ahead.
2. `git worktree add` ran with no timeout, up to three times (branch,
   retry after cleanup, then detached HEAD).
3. Submodule initialization had its own 120 s timeout.

The run still ended with its timeout once provisioning finished,
because the capsule gate in PR #3332 refuses a launch after the deadline.
Until provisioning finished, though, the run held its run-owner lock
past its deadline. N11 §2.2 requires the capsule to enforce the task's
timeout. The worktree is provisioned as part of acquiring that capsule.

This was split from PR #3328 so that PR stays within its budget. This is the lower stratum, the dag-executor, and it stands
alone. PR #3328 already passes `:deadline-ms` for governed runs.

## Changes in Detail

| File | Change |
|------|--------|
| `worktree/deadline.clj` (new) | `ms-left`, `past?`, `add-git` (a `git worktree add` bounded by the time left, at least 1 ms), `submodule-timeout-ms` (the configured timeout cut to the time left, at least 1 ms, because the process runner reads 0 as no bound), and `lock-by!` (`lock`, or `tryLock` with the time left). |
| `worktree/provision.clj` | `worktree-lock` is a `ReentrantLock`. `create-worktree` takes a fifth argument, `deadline-ms`, and is the only place that takes the lock. It unlocks in a `finally` on the same thread, once per lock taken. `create-empty-worktree` no longer takes the lock itself. It is private, and `create-worktree`, its only caller, holds the lock while it runs. Its three `git worktree add` calls go through `add-git`. Its last error is `:timeout` when the deadline has passed. The cleanup after a failed add runs `git worktree unlock` on the path before `worktree prune`, ignoring its exit, which is non-zero when nothing is locked. |
| `worktree/executor.clj` | `acquire-environment!` passes env-config's `:deadline-ms` to `create-worktree`. |
| `config/dag-executor/runtime/messages/en-US.edn` | `:worktree/deadline-passed`, `:worktree/lock-interrupted`. |
| `worktree_test.clj` | The existing `create-worktree` calls pass `nil` for the new argument. Six new tests, listed below. |
| `projects/miniforge/test/.../dag_executor/worktree_locked_entry_test.clj` (new) | A locked entry whose directory is gone is recovered by the next `create-worktree`. A project test: it runs real git and takes over 100 ms. |

Why only one site takes the lock: a monitor and a `ReentrantLock` do
not exclude each other, so the two sites had to change together. The
inner site was a reentrant second hold of the same lock, taken while
the outer one was held, so removing it changes nothing.

`deadline.clj` is a separate namespace so that `provision.clj` stays
within three layers. With the helpers inside it, it had five.

### Known limits

A `git worktree add` still running at the deadline is killed: the
process runner kills its process tree with SIGKILL, children first,
then git itself, without waiting. What that leaves depends on whether
git cleans up after its killed child before the kill reaches it. These
cases were run against this branch's code, in a temporary repository
with git 2.54.0. The checkout was made slow with a smudge filter that
sleeps 6 s, and each deadline was 1.5 s ahead. Cases 1, 2 and 4 ran
before the unlock below was added to the cleanup; case 3 ran before and
after.

1. The kill alone (`add-git` called on its own). The add exited 124.
   Only the new branch was left: git had removed the new worktree's
   directory and its `.git/worktrees/<name>` entry itself. The next
   `create-worktree` with the same name, without a deadline, succeeded.
2. The kill inside `create-worktree`. It returned `:timeout` after
   1.6 s. The cleanup that follows a failed add (`rm -rf`,
   `worktree prune`, `branch -D`, all unbounded) then deleted the
   branch, and nothing was left. The next `create-worktree` with the
   same name succeeded.
3. Git killed before it cleans up. This was produced by killing only
   the `git worktree add` process, so its checkout child ran to its
   end. Left behind: the worktree directory, the branch, and the
   `.git/worktrees/<name>` entry with git's `locked` file. Before the
   unlock was added to the cleanup, the next `create-worktree` with the
   same name was not recovered. Prune skipped the locked entry, the
   branch stayed, and the last add, the detached one, failed with git's
   "is a missing but locked worktree", so the result was
   `:worktree-create-failed`. With the unlock, the same case recovers:
   the next `create-worktree` succeeded, its worktree is on the task
   branch, and the new entry has no `locked` file.
   `worktree-locked-entry-test` checks this without timing. Main never
   kills an add, so without the unlock this PR would have added the
   failure.
4. A stale `refs/heads/<name>.lock`, made by hand, not by a kill. The
   next `create-worktree` succeeded, but on the detached-HEAD fallback,
   with no branch made, and the lock file stayed.

A task's worktree name is `task-` and the first 8 characters of its
task id, so a later attempt of the same task reuses the name. No
`index.lock` was left in any of these cases.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. New tests in `worktree_test.clj`:
   1. A deadline that has passed returns `:timeout` and runs no git
      command.
   2. Another thread holds the lock. A deadline 50 ms ahead ends the
      wait with `:timeout` within a second, and no git command runs.
   3. Two worktrees are created at once, one with a deadline and one
      without. A recorder on the stubbed `run-git` shows that their
      `git worktree add` commands never overlap.
   4. A thread that already holds the lock can still create a worktree
      with a deadline, and afterwards holds the lock exactly once.
   5. With a deadline 60 s ahead, `git worktree add` and the submodule
      update get a timeout of at most 60 s, not the configured 120 s.
   6. `acquire-environment!` passes env-config's `:deadline-ms` on.
2. New project test `worktree-locked-entry-test`, on a real repository.
   It makes the task's worktree, locks it with `git worktree lock`, and
   deletes its directory, as an add killed before git's cleanup leaves
   it. The next `create-worktree` must succeed on the `-b` path, with
   the worktree on the task branch, and leave no `locked` file.
3. Every dag-executor test namespace that touches worktrees, 17 of them.
4. Mutants. Each replaces one function, and each must be caught:
   1. `lock-by!` that waits with no deadline.
   2. `add-git` that ignores the deadline.
   3. `submodule-timeout-ms` that ignores it.
   4. `past?` that is never true.
5. Source mutants, each an edit to the source that is then restored:
   1. `create-worktree` back on a monitor (`locking`) while another
      worktree holds the lock: a one-site conversion.
   2. The untimed path taking no lock, and unlocking only a lock it
      holds.
   3. The executor passing `nil` for the deadline.
   4. The cleanup without the unlock.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the 17 namespaces and the project test ran 267 tests and 996
assertions, with 0 failures and 0 errors. All four mutants were caught. Three failed
assertions; `add-git` failed with an error, because the bounds test
found no timeout to compare. The source mutants were caught as follows:

1. The monitor conversion failed 3 assertions, in the passed-deadline
   test and the lock-wait test. A monitor does not exclude a holder of
   the `ReentrantLock`, so git ran.
2. The untimed path without the lock failed the serialization test.
3. The executor passing `nil` failed the deadline test for
   `acquire-environment!`.
4. The cleanup without the unlock failed the project test: 2 failed
   assertions and 1 error.

The lock-wait test takes 60 ms and the serialization test 59 ms. The
other new component tests take under 1 ms. The project test took
560 ms.

## Deployment Plan

None. Behaviour changes only for an env-config that carries
`:deadline-ms`. PR #3328 adds the first caller. The two PRs merge in
either order.

## Related Issues/PRs

1. PR #3328 (`fix/governed-pipeline-timeout`): the governed run's
   deadline, and the env-config `:deadline-ms` this PR reads. Its
   thread 5054056496 reported the gap.
2. PR #3332 (`fix/oci-capsule-time-limit`): the OCI capsule stops by the
   same deadline.
3. N11 §2.2 (Capsule Boundaries, Time).

## Checklist

- [x] Apache 2.0 header on the new source
- [x] Timeout reported as data: the `:timeout` error code and catalog
      text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New tests each take under 100 ms
- [x] Behaviour without `:deadline-ms` unchanged
