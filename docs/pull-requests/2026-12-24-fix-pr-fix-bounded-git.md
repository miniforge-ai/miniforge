<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the fix path's local git calls run with a deadline

## Overview

PR 4f of 25 that replace PR #2263. Stacked on PR 4e (`fix/pr-fix-push-lease`, #3300), which leases the fix's push on
base; until PR 4e merges, this PR's base is PR 4e's branch, so its diff shows only its own part. Each local git call
on the fix path now runs under a deadline: 60 seconds (`bounded-git/run`, through `release/run-bounded`), or 30 for
the remote tip's `get-url` calls. A FIFO in
place of the repository's config, a file it includes, the index or an object file then ends the step that reads it,
instead of holding the fix loop with no end. `release-executor.shell/run-bounded` kills the process and its
descendants when the calling thread is interrupted, and starts nothing on a thread already interrupted. The fix path
gets an interrupt back as a failed call with the thread's flag set, so its next git call starts no git. The next PR,
4h (`fix/pr-fix-bounded-gates`), does the same for the gates' git and pr-lifecycle's gh calls.

## Motivation

1. PR 4c's Known Limits: of the fix path's local git calls, only the push's config listing had a deadline. A FIFO as
   the config blocked the fix loop before it reached the push.
2. The same Known Limits: an interrupt during `shell/run-bounded` returned at once but left its git running, and
   nothing killed it afterwards, so a listing blocked on a FIFO stayed blocked.
3. PR 4g's Known Limits 6: the object reads (`git cat-file --batch`, one per object) had no deadline. An interrupt
   there was also lost: the read returned nil with the flag cleared, so a cancelled fix loop read on.

## Changes in Detail

1. `release-executor.shell/run-bounded`:
   1. An interrupt while it waits kills the process, its descendants and every process seen as one while it ran
      (`destroy-all!`), and closes the output pipes (`release-readers!`), as the deadline does. It then throws
      InterruptedException naming the command (`:shell/interrupted`), with the thread's flag clear, as the JDK's own
      blocking calls leave it and as main's callers expect. Of the release path's callers, `raw-push!`, `create-pr!`,
      `config-hooks-failure`, `remote-branch-sha!` and `bounded-exec!` catch it and set the flag again; seven others
      do not (Known Limits 7).
   2. A thread already interrupted gets the exception before anything starts, with its own message
      (`:shell/interrupted-before-start`).
   3. `signalable?`: each kill first checks that the target's pid is above 1 and is not this JVM's. A child's
      descendants are neither, so no kill changes; the check is a guard.
   4. New options: `:env`, the environment the child starts from, used as given (default: this process's without the
      repository-binding variables); `:in`, stdin text or bytes (default: empty); `:out :bytes`.
   5. The interface exposes it as `release/run-bounded`.
   6. Messages name a git command by its subcommand, past git's global options and the values of those that take
      one, such as `-c`, `-C` and `--git-dir` (`command-label`): `git cat-file --batch`, where the first three words
      gave `git --no-replace-objects -c` on the fix path. A `-c` value, which can hold a credential, no longer
      appears. A word that is not a string no longer makes it throw.
2. `release-executor.git`:
   1. `bounded-exec!`: `exec!` under a deadline, through `shell/run-bounded`.
   2. `remote-branch-sha!` runs its two `git remote get-url` calls with it, under `config-list-timeout-ms` (30
      seconds). The first that times out or is interrupted is the result, not the message that origin pushes somewhere
      other than its fetch URL (`:push/probe-destination-differs`), and the second does not run after it. An
      interrupt of its `ls-remote` sets the flag again.
   3. Docstrings: `config-hooks-failure` says an interrupt now kills the listing; the namespace's, the deadline's and
      the interface's `remote-branch-sha!` name the bounded `get-url` calls.
3. `pr-lifecycle`:
   1. `bounded-git` (new namespace): `timeout-ms` (60 seconds) and `run`, which runs git through
      `release/run-bounded` from the caller's environment. On an interrupt it returns `{:exit -1 :out "" :err
      <message> :interrupted? true}` (`interrupted-exit`) with the flag set again, so no InterruptedException leaves
      it, the caller's step fails as on any other non-zero exit, and the next call starts no git. It still throws
      when git cannot start. `uninterrupted` calls a function with the flag clear and sets it again afterwards.
   2. Through `bounded-git/run`: `fix-head/git-out`; `fix-objects/batch-output`, with the id on stdin and stdout as
      bytes; `fix-stage`'s `index-paths`, `git-exit`, `git-result` and `stage-file!`; and `policy-eval.git-dir`'s
      `metadata` and `tracked-exactly?`. A timeout reads as the failure each already handled.
   3. These calls' environments now also carry `GIT_TERMINAL_PROMPT=0` and `GH_PROMPT_DISABLED=1`, and their stdin is
      empty: `fix-stage`'s `process/shell` calls inherited this process's stdin.
   4. `fix-loop/take-back-fix!` runs each path check through `bounded-git/uninterrupted`, which clears the
      interrupt flag for the call and sets it again afterwards. With the flag left set, an interrupt during the
      apply step would make every check start no git, so each path would be refused and the files the fix had
      written would stay.
   5. `fix-loop/push-fix`'s docstring: git and its descendants are killed before the store is deleted, after a
      deadline or an interrupt. That settles PR 4g's Known Limits 7, the store deleted while an interrupted push's git
      might still run.

## Testing Plan

1. `shell-test` (brick):
   1. `options-test`: `:env` is the child's environment (an unset `HOME` stays unset), `:in` its stdin, and `:out
      :bytes` keeps a 0xFF byte.
   2. `signalable-test`: false for this JVM's handle and for pid 1's, when this process can see pid 1 (a pid
      namespace or hidepid can hide it); true for a child the test started. These handles go only to `signalable?`;
      nothing is signalled.
   3. `interrupted-thread-starts-nothing-test`: on an interrupted thread, a program that does not exist gets
      InterruptedException, not the IOException a start would throw, saying the program was not started; the flag is
      clear. A git argv with `--no-replace-objects`, `-c` and `-C` before `cat-file` is named `git cat-file --batch`.
   4. `reparented-helper-is-killed-test`, a test on main that this PR changes, no longer kills the pid it read from its
      file as cleanup. The helper is dead by then, so the pid may name another process; a helper that survived ends with
      its sleep. `kill-if-alive` is gone.
2. `interrupt-integration-test` (project):
   1. `an-interrupt-kills-the-command-and-its-children-test`: `run-bounded` on a real `sh` that starts a `sleep`. The
      test reads both pids from files the shell writes and checks, before anything is killed, that the shell's
      parent is this process and the sleep's parent is the shell. It then interrupts the waiting thread: both
      processes are gone within 3 seconds, the exception names the command, and the flag is clear.
   2. `remote-branch-sha-keeps-an-interrupt-test`: an interrupt during a `get-url` call, and one during the
      `ls-remote`, each fail the lookup with its message and leave the flag set (mutants F10, F11).
3. `bounded-git-test` (brick):
   1. `an-interrupted-thread-starts-no-git-test`: `run` on an interrupted thread starts no git and returns
      `:interrupted?` with the flag set again; a checked object read (`read-object`) then reads nothing, the flag
      still set.
   2. `an-interrupted-caller-s-object-read-starts-no-cat-file-test`: `batch-output` on an interrupted thread, in a
      directory that does not exist. Its git call comes back `:interrupted?`, saying `git cat-file --batch` was not
      started, not the IOException a start there throws, so no `cat-file` was tried; the flag is still set.
4. `git-test/remote-branch-sha-stops-at-a-stopped-get-url-test` (brick): a `get-url` call stopped at its deadline is
   the lookup's result, and neither the second `get-url` nor the `ls-remote` runs.
5. `bounded-git-integration-test` (project):
   1. `a-fifo-config-ends-each-step-at-its-deadline-test`: the worktree's `.git/config` replaced by a FIFO no process
      writes, with both deadlines at 500 ms. `git-dir/metadata`, `fix-head/git-out`, `fix-head/remote-tip` (its error
      names the `get-url` call), `fix-objects/read-commit` and `fix-stage/stage-files!` each fail, all within 20
      seconds. Each step fails at its first git call, so the later calls of staging and the commit are not reached.
   2. `staging-and-the-commit-run-no-git-outside-bounded-git-test`: with `process/shell` and `process/sh` made to throw,
      `stage-files!`, `commit-tree!`, `move-head!` and `git-dir/tracked-exactly?` still succeed, and HEAD holds the
      change. That covers the calls the FIFO test does not reach (mutants F19 to F22).
   3. `a-take-back-on-an-interrupted-thread-puts-files-back-test`: a file the fix wrote is put back by
      `take-back-fix!` on an interrupted thread, and the flag is set afterwards (F17, F18).
6. Under babashka, 129 namespaces from the components this stack touches: nearly all of `pr-lifecycle`'s, `gate`'s and
   `release-executor`'s test namespaces, and a selection from `dag-executor`, `cli`, `phase-software-factory` and
   `workflow`; 4 of them are test support namespaces. 1687 tests, 7348 passing. The 3 failures and 3 errors fail the
   same way on main under babashka: `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a
   `StackOverflowError` there, and four `gate.format-test` `repair-format-*` tests, one of which fails two assertions.
   On the JVM, the 9 brick test namespaces of the changed code and its callers (release-executor's `shell-test`,
   `git-test` and `git-env-test`, and pr-lifecycle's `bounded-git-test`, `fix-head-test`, `fix-loop-test`,
   `fix-loop-head-test`, `fix-loop-stage-test` and `policy-eval-responder-test`): 140 tests, 687 assertions; and
   through `-M:test:integration`, the two new project namespaces and the five that push or read a fix's objects: 32
   tests, 172 assertions. No failures or errors.
7. Mutation check, each mutant loaded over the real namespace, then the test that should catch it run, under
   babashka: all 86 killed. PR 4e's 63 run again, and 23 are new: `bounded-git/run` returning an interrupt without
   setting the flag (F1, and F2 against the object-read test) or rethrowing it (F12); `batch-output` sending no id
   (F3) or reading text (F4); `run-bounded` ignoring `:env` (F5), `:in` (F6) or `:out` (F7), starting a process on an
   interrupted thread (F8), or reporting that as a kill (F16); `remote-branch-sha!` reporting a timed-out `get-url` as
   a destination mismatch (F9), or running the second `get-url` after the first stopped (F15); `bounded-exec!` (F10)
   or the `ls-remote` (F11) not setting the flag again; a git command labelled by its global options (F13), by a `-c`
   value (F14) or by `--git-dir`'s value (F23); `uninterrupted` leaving the flag set (F17) or not setting it
   again (F18); and `git-result` (F19), `git-exit` (F20), `stage-file!` (F21) or `tracked-exactly?` (F22) put back on
   `process/shell`.
8. Not run, because they change code that guards or sends signals, and such mutants do not run on the development
   host: `signalable?` always true, or taking pid 1; `destroy-all!` without either guard; the interrupt branch without
   `destroy-all!` or `release-readers!`; `wait-recording-descendants` without its InterruptedException catch. No test
   would catch the interrupt branch without `release-readers!`: no helper holds the pipes after the interrupt test's
   kill. Also not run: `bounded-git/run` without its deadline, and the first git call of a step put back on
   `process/shell`. Under either, the FIFO test waits the 5-minute default per call, or with no end.

## Deployment Plan

No migration.

## Security Considerations

A FIFO the repository's config, index or object files have become can no longer hold the fix path's own git calls: each
read ends at its deadline, git and what it started are killed, and the step fails, so the fix is refused. The gates' git
and one gh-path `git config` call can still be held until PR 4h (Known Limits 3), and a FIFO at a path the fix writes
still holds the JVM's own write (Known Limits 10). The kills reach only the child's own process tree, and `signalable?`
keeps pid 1 and this JVM out of it whatever a handle says. The threat boundary is PR 4c's: a process the session left
running that survived the process-group kill, runs as the same user, and writes the repository (the worktree, the git
dir, objects included, and the repository's config). Out of scope: a process that also races the push itself, and one
that changes the user's global or system git config, credentials or the remote.

## Known Limits

1. Each git call has its own deadline, and a step can make several. With a FIFO as the config, the apply step's path
   checks (`fix-loop/fix-file-bytes` and `apply-fix-to-worktree`, through `policy-eval.fs`) call `git-dir/metadata`
   about three times per file, a minute each, so a fix of N files waits about 3N minutes before it is refused.
2. A FIFO a process writes on each open can give each git call a different config. A deadline does not see that; the
   config snapshot of PRs 7 and 8 does.
3. The gates' git (`gate.git-change/run`, `clojure.java.shell`) and pr-lifecycle's gh calls (`github/run-gh-command`,
   which also runs `github-review-threads/repository-coordinates`' `git config --get remote.origin.url` after the
   push) still have no deadline. PR 4h (`fix/pr-fix-bounded-gates`) runs them with one.
4. `release/exec!` and the token fallback's config reads in `with-https-token-fallback!` are unchanged. The fix loop
   passes no token, so the fallback does not run on the fix path.
5. A process that left the child's tree before it was first recorded (every 100 ms) is not killed on an interrupt,
   as at the deadline. One that was recorded and then left, such as a gpg-agent or credential-cache daemon started
   during the call, is killed with the tree.
6. A timed-out local call's message (`:shell/timed-out`) names a stalled connection or a credential prompt as likely
   causes; those fit the remote calls it was written for.
7. Seven release-path callers of `shell/run-bounded` turn an interrupt into a failure without setting the flag again:
   `check-gh-auth!`, `create-branch!`, `fetch-branch!`, `raw-force-push!`, `gh-edit-pr-body!`, `reuse-existing-pr!`
   and `find-pr!`. Main's code behaves the same way, and none of them is on the fix path. `run-bounded` throws on an
   interrupt, as on main, so the interface exports a function that throws; `bounded-git/run` turns it into data for
   the fix path. A separate PR, `fix/release-run-bounded-interrupt-data`, has `run-bounded` return an interrupt as
   data with the flag set, which covers the seven, and removes the per-caller InterruptedException catches that then
   go dead. It fixes a gap already on main and is not part of this stack.
8. A git killed at its deadline or on an interrupt gets SIGKILL, so it cannot remove a lock file it holds:
   `<git dir>/index.lock.lock` while it stages into the fix's index lock, or `refs/heads/<branch>.lock` during
   `update-ref`. A stale `index.lock.lock` fails every later fix's staging; a stale ref lock makes the user's own git
   refuse to move the branch ("File exists"). Either stays until the file is removed; `fix-stage/discard-index!`
   removes only `index.lock`. Before this PR such a call waited with no end, or, after an interrupt, ran on and
   removed its locks.
9. With `commit.gpgSign` set, `git commit-tree` runs the signing program; one that waits more than a minute for a
   passphrase or a key touch now fails the commit.
10. A FIFO at a path the fix writes holds `apply-fix-to-worktree`'s write (`spit`), which is the JVM's and has no
    deadline. That is so on main.
11. An interrupt while `run-bounded` waits for the output readers after a kill (`release-readers!`, at most 2
    seconds), at the deadline or after a first interrupt, throws from that wait, after the kill; a timeout's result
    is then lost.
12. `git-dir/metadata` and `policy-eval.fs/safe-worktree-path` also run outside the fix loop (`workflow/release.clj`,
    `responder-fix`, and the CLI's `hook-eval`). Those callers get the deadline and the interrupt handling too.

13. An interrupt during a step is reported as that step's failure: during the apply step's path checks as a path
    refusal (`:fix-path-traversal`), and the loop then ends as `:fix-head-unreadable` or `:fix-head-moved`. No result
    field says the loop was interrupted; the thread's flag does.
14. An interrupt that arrives while one of a take-back's path checks runs git stops that check, so that path is left
    as the fix wrote it, uncommitted. The checks of the other paths still run.

## Related Issues/PRs

Part of a stack of 25 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
The code comes from PR #2263's last head, with review fixes added. This is PR 4f, stacked on PR 4e (#3300); PR 4h,
stacked on this one, bounds the gates' git and the gh calls.

1. PR 0, `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone (#2832,
   merged).
2. PR 1, `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link (#2824,
   merged).
3. PR 1b, `fix/pr-fix-cursor-launch-dir`: Cursor runs only where a session installed its allowlist; calls outside a
   session refuse it (#2837, merged).
4. PR 1c, `fix/pr-fix-tester-workdir`: the tester's agent CLI starts in the task worktree (#2932, merged).
5. PR 2, `fix/pr-fix-agent-role-files`: role files put back after a session; the caller's check after each session
   (#2828, merged).
6. PR 2b, `fix/pr-fix-session-check-once`: the session check runs once per session and any result stops the turn; no
   curator for it (#2842, merged).
7. PR 3, `fix/pr-fix-gates-and-head`: fix gates read the PR worktree; a session that moves HEAD is refused (#2830,
   merged).
8. PR 4, `fix/pr-fix-commit-tree`: the fix commit built with commit-tree, and HEAD moved to it by compare-and-swap
   (#3277, merged).
9. PR 4b, `fix/pr-fix-push-checked-id`: the fix commit checked, then pushed by its id (#3286, merged).
10. PR 4c, `fix/pr-fix-pinned-objects`: the fix's push and reads pin what a commit id names; the fix path's git
    refuses ext (#3288, merged).
11. PR 4d, `fix/pr-fix-verified-objects`: the fix's recheck reads only objects whose bytes hash to their id (#3295,
    merged).
12. PR 4g, `fix/pr-fix-push-checked-objects`: the fix's push sends only the objects the recheck hashed (#3298, merged).
13. PR 4e, `fix/pr-fix-push-lease`: the fix's push carries a lease on the base's id, so origin takes it only at the
    base (#3300).
14. PR 4f, `fix/pr-fix-bounded-git`: the fix path's local git calls run with a deadline, and an interrupt kills what
    they started (this PR).
15. PR 4h, `fix/pr-fix-bounded-gates`: the gates' git and pr-lifecycle's gh calls run with a deadline.
16. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
17. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
18. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
19. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
20. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
21. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
22. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
23. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
24. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
25. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] The interrupt and FIFO tests pass; the mutants listed above as not run are named with the reason.
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
