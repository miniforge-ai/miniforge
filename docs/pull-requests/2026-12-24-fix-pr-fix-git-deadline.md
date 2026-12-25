<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the fix path's local git calls run with a deadline

## Overview

PR 4i of 27 that replace PR #2263. Stacked on PR 4f (`fix/pr-fix-bounded-git`, #3303), which has `release/run-bounded`
kill its child on an interrupt and return the interrupt as data; until PR 4f merges, this PR's base is PR 4f's branch,
so its diff shows only its own part. `run-bounded` gets `:env`, `:in` and `:out` options and an interface export, and
the fix loop's own local git calls (in `fix-head`, `fix-objects`, `fix-stage` and `policy-eval.git-dir`) now run under
a deadline through it (`bounded-git/run`): 60 seconds as shipped in `config/pr-lifecycle/bounded-git.edn`. The push's
config listing and `get-url` calls already have PR 4f's 30-second deadline, and the gates' git gets one in PR 4h
(Known Limits 3). The agent session that writes the fix runs its own `git status` and `git diff`
(`agent/file_artifacts`, through `clojure.java.shell`); those are outside this PR. A FIFO in place of the repository's
config, a file it includes, the index or an object file then ends the step that reads it, instead of holding the fix
loop with no end. An interrupt fails the step with the thread's flag left set, so the fix path's next git call starts
no git. When the interrupt stops the apply step, the loop tries to take the fix back; a path whose check fails is left
as the fix wrote it. Once the commit step has started, nothing is taken back (Known Limits 7). The next PR, 4h
(`fix/pr-fix-bounded-gates`), bounds the gates' git and pr-lifecycle's gh calls.

## Motivation

1. PR 4c's Known Limits: of the fix path's local git calls, only the push's config listing had a deadline. A FIFO as
   the config blocked the fix loop before it reached the push.
2. PR 4g's Known Limits 6: the object reads (`git cat-file --batch`, one per object) had no deadline. An interrupt
   there was also lost: the read returned nil with the flag cleared, so a cancelled fix loop read on.
3. These calls were first part of PR 4f, which came to 757 lines once interrupts became data; they are this PR, with
   the `run-bounded` options and export that only they use.

## Changes in Detail

1. `release-executor`:
   1. `shell/run-bounded`'s new options: `:env`, the environment the child starts from, used as given, a Clojure map
      or a `java.util.Map` (default: this process's without the repository-binding variables); `:in`, stdin text or
      bytes (default: empty); `:out :bytes`. Its docstrings now say stdin is empty by default.
   2. The interface exports `release/run-bounded` and `release/interrupted-exit-code`; the shell namespace's docstring
      names the fix path's calls.
2. `bounded-git` (new namespace) holds `run`, which runs git through `release/run-bounded` from the caller's
   environment, under `bounded-git-config/timeout-ms`, and returns its result as it is: a timeout as exit 124 with
   `:timed-out?`, an interrupt as exit -1 (`release/interrupted-exit-code`) with `:interrupted?` and the flag set. It
   catches nothing; it throws only when git cannot start.
3. `bounded-git-config` (new namespace) reads the deadline, per `foundations/config-as-data` (dewey 007):
   `:pr-lifecycle/local-git-timeout-ms` in `config/pr-lifecycle/bounded-git.edn` (new, 60000), checked against
   `BoundedGitConfig` (a whole number of milliseconds, at least 1) when the namespace loads. A missing key falls back
   to `default-timeout-ms`, 60 seconds. A bad value throws at load, as subprocess's capture and termination configs
   do, so it stops startup instead of reaching a git call; the rule asks for a bad config to fail fast at startup.
   `bounded-git/run` reads `bounded-git-config/timeout-ms` at each call. It is a namespace of its own because
   stratum lint allows three layers per file, and the loader needs three.
4. Through `bounded-git/run`: `fix-head/git-out`; `fix-objects/batch-output`, with the id on stdin and stdout as bytes;
   `fix-stage`'s `index-paths`, `git-exit`, `git-result` and `stage-file!`; and `policy-eval.git-dir`'s `metadata` and
   `tracked-exactly?`. A timeout or an interrupt reads as the failure each already handled. `git-exit`'s docstring
   names the two exits git never returns, 124 and -1.
5. These calls' environments now also carry `GIT_TERMINAL_PROMPT=0` and `GH_PROMPT_DISABLED=1`, and their stdin is
   empty: `fix-stage`'s `process/shell` calls inherited this process's stdin.
6. `fix-loop/take-back-fix!` runs each path check through `resource-cleanup/holding-interrupt` (PR 4f0), which clears
   the interrupt flag for the call and sets it again afterwards. With the flag left set, an
   interrupt during the apply step would make every check start no git, so each path would be refused and the files
   the fix had written would stay. Earlier rounds of this PR had a private copy, `bounded-git/uninterrupted`, which
   behaved the same; it is removed. event-stream's `critical/restore-interrupt!` does a different job: it sets the
   flag again when a caught throwable has an `InterruptedException` among its causes, and clears nothing.

## Testing Plan

1. `release-executor.shell-test/options-test` (brick): `:env` is the child's environment (an unset `HOME` stays unset),
   also when it is a `java.util.Map`; `:in` is its stdin, and `:out :bytes` keeps a 0xFF byte.
2. `bounded-git-test` (brick):
   1. `an-interrupted-thread-starts-no-git-test`: `run` on an interrupted thread starts no git and returns exit -1,
      empty stdout and `:interrupted?`, the flag still set; a checked object read (`read-object`) then reads nothing,
      the flag still set.
   2. `an-interrupted-caller-s-object-read-starts-no-cat-file-test`: `batch-output` on an interrupted thread, in a
      directory that does not exist. Its git call comes back `:interrupted?`, saying `git cat-file --batch` was not
      started, not the IOException a start there throws, so no `cat-file` was tried; the flag is still set.
   3. `run-uses-the-configured-deadline-test`: with `bounded-git-config/timeout-ms` at 4321, `run` passes 4321 to
      `release/run-bounded` (stubbed).
3. `bounded-git-config-test` (brick):
   1. `the-configured-deadline-is-used-test`: a value in the config is the deadline, and the loaded deadline is the
      shipped file's value.
   2. `the-deadline-is-read-when-the-namespace-loads-test`: with `config/load-config-resource` returning 777, the
      namespace loaded again has a deadline of 777; loaded once more from the shipped file, it has the file's value.
   3. `a-missing-key-falls-back-and-a-bad-value-throws-test`: no key gives `default-timeout-ms`; 0, -1, 1.5,
      `"60000"` and nil each throw.
4. `bounded-git-integration-test` (project):
   1. `a-fifo-config-ends-each-step-at-its-deadline-test`: the worktree's `.git/config` replaced by a FIFO no process
      writes, with both deadlines at 500 ms (`bounded-git-config/timeout-ms` and release-executor's
      `config-list-timeout-ms`). `git-dir/metadata`, `fix-head/git-out`, `fix-head/remote-tip` (its error
      names the `get-url` call), `fix-objects/read-commit` and `fix-stage/stage-files!` each fail, all within 20
      seconds. Each step fails at its first git call, so the later calls of staging and the commit are not reached.
      The test does not check that each failure is a timeout; under babashka with git 2.54 each of those calls
      returned exit 124 with `:timed-out?` after its deadline.
   2. `staging-and-the-commit-run-no-git-outside-bounded-git-test`: with `process/shell` and `process/sh` made to
      throw, `stage-files!`, `commit-tree!`, `move-head!` and `git-dir/tracked-exactly?` still succeed, and HEAD holds
      the change. That covers the calls the FIFO test does not reach (mutants I5 to I8). It does not catch a call moved
      to `clojure.java.shell` or to a direct `process/process`.
   3. `a-take-back-on-an-interrupted-thread-puts-files-back-test`: a file the fix wrote is put back by
      `take-back-fix!` on an interrupted thread, and the flag is set afterwards (I3, I4).
5. Under babashka, 130 namespaces from the components this stack touches: nearly all of `pr-lifecycle`'s, `gate`'s and
   `release-executor`'s test namespaces, and a selection from `dag-executor`, `cli`, `phase-software-factory` and
   `workflow`; 4 of them are test support namespaces. 1670 tests, 7414 passing; the merge of main's 21 newer commits
   changed some of those namespaces' tests. `fix-loop-head-test` loads under babashka only with one stand-in's
   `java.nio.file.AccessDeniedException`, which babashka lacks, replaced by `java.io.IOException`. The new tests each
   take under 10 ms under babashka, so they stay in the brick. The 3 failures and 3 errors fail the same way on main
   under babashka: `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a `StackOverflowError`
   there, and four `gate.format-test` `repair-format-*` tests, one of which fails two assertions. On the JVM, the 8
   brick test namespaces of the changed code and its callers (release-executor's `shell-test`, and pr-lifecycle's
   `bounded-git-test`, `bounded-git-config-test`, `fix-head-test`, `fix-loop-test`, `fix-loop-head-test`,
   `fix-loop-stage-test` and `policy-eval-responder-test`): 117 tests, 494 assertions; and through
   `-M:test:integration`, the new project namespace and the three that push or read a fix's objects: 24 tests, 106
   assertions. No failures or errors.
6. Mutation check, each mutant loaded over the real namespace, then the test that should catch it run, under babashka:
   all 72 killed. PR 4e's 55 mutants outside `release-executor` run again (its other 8 run in PR 4f), and 17 are new:
   `run-bounded` ignoring `:env` (R1), `:in` (R2) or `:out` (R3), or taking `:env` only as a Clojure map (I9);
   `batch-output` sending no id (I1) or reading text (I2); `resource-cleanup/holding-interrupt` (PR 4f0's, which
   `take-back-fix!` calls) leaving the flag set (I3) or not setting it again (I4); and `git-result` (I5), `git-exit`
   (I6), `stage-file!` (I7) or `tracked-exactly?` (I8) put back on `process/shell`. I8 is caught by an error, not a
   failed assertion: the test's stand-in throws `ex-info` with map data, which `try+`'s `catch Exception` does not
   catch. I9 is caught by an error too: the ClassCastException it brings back. The other five are the config's:
   `configured-timeout-ms` letting the fallback win over the config (C1), `run` passing the fallback instead of the
   loaded deadline (C2), the loaded deadline ignoring the file (C4), and the schema taking 0 and negatives (C3) or
   anything (C5).
7. Not run: `bounded-git/run` without its deadline, and the first git call of a step put back on `process/shell`. Under
   either, the FIFO test waits the 5-minute default per call, or with no end.

## Deployment Plan

No migration. `config/pr-lifecycle/bounded-git.edn` ships the 60-second deadline; a value there that is not a whole
number of milliseconds of at least 1 stops startup.

## Security Considerations

A FIFO the repository's config, index or object files have become can no longer hold the fix path's own git calls: each
read ends at its deadline, git and what it started are killed, and the step fails, so the fix is refused. The gates' git
and one gh-path `git config` call can still be held until PR 4h (Known Limits 3), and a FIFO at a path the fix writes
still holds the JVM's own write (Known Limits 8). The kills are PR 4f's, which reach only the child's own process tree.
The threat boundary is PR 4c's: a process the session left running that survived the process-group kill, runs as the
same user, and writes the repository (the worktree, the git dir, objects included, and the repository's config). Out of
scope: a process that also races the push itself, and one that changes the user's global or system git config,
credentials or the remote.

## Known Limits

1. Each git call has its own deadline, and a step can make several. With a FIFO as the config, the apply step's path
   checks (`fix-loop/fix-file-bytes` and `apply-fix-to-worktree`, through `policy-eval.fs`) call `git-dir/metadata`
   about three times per file, a minute each as shipped, so a fix of N files waits about 3N minutes before it is
   refused.
2. A FIFO a process writes on each open can give each git call a different config. A deadline does not see that; the
   config snapshot of PRs 7 and 8 does.
3. The gates' git (`gate.git-change/run`, `clojure.java.shell`) and pr-lifecycle's gh calls (`github/run-gh-command`,
   which also runs `github-review-threads/repository-coordinates`' `git config --get remote.origin.url` after the
   push) still have no deadline. PR 4h (`fix/pr-fix-bounded-gates`) runs them with one.
4. A git killed at its deadline or on an interrupt gets SIGKILL, so it cannot remove a lock file it holds:
   `<git dir>/index.lock.lock` while it stages into the fix's index lock or, in the commit step, refreshes it
   (`update-index -q --refresh`) or writes its tree (`write-tree`), or `refs/heads/<branch>.lock` during
   `update-ref`. A stale `index.lock.lock` fails every later fix's staging; a stale ref lock makes the user's own git
   refuse to move the branch ("File exists"). Either stays until the file is removed; `fix-stage/discard-index!`
   removes only `index.lock`. Before this PR such a call waited with no end, or, after an interrupt, ran on and
   removed its locks.
5. With `commit.gpgSign` set, `git commit-tree` runs the signing program; one that waits longer than the deadline (a
   minute as shipped) for a passphrase or a key touch now fails the commit.
6. `git-dir/metadata` and `policy-eval.fs/safe-worktree-path` also run outside the fix loop (`workflow/release.clj`,
   `responder-fix`, and the CLI's `hook-eval`). Those callers get the deadline and the interrupt handling too.
7. An interrupt during a step is reported as that step's failure. No result field says the loop was interrupted; the
   thread's flag does. `run-fix-loop` takes a fix back (`take-back-fix!`) only when the apply step or the first gates
   refuse it, and the take-back is an attempt: a path whose check fails is left as the fix wrote it (item 9). Each
   path, run under babashka on this branch with the session, the remote tip and the push stubbed:
   1. During the apply step's path checks: a path refusal (`:fix-path-traversal`). The fix is taken back, and the
      loop ends at the next attempt's head check as `:fix-head-unreadable`, or as `:max-attempts-exceeded` on its
      last attempt.
   2. During the commit step (`commit-fix`): a commit failure. Nothing is taken back. The files stay as the fix wrote
      them, uncommitted, and the next attempt's head check ends the loop as `:fix-head-unreadable`.
   3. During `fix-head/unpushable-commits`: `:fix-head-moved`, whose message (`:fix/commit-moved`) says the commit is
      not one commit on the base, though the read was stopped. During `fix-head/commit-files`:
      `:fix-commit-rejected`. In both, the commit and its files are left in place, and `:unpushed-commit` names the
      commit.
8. A FIFO at a path the fix writes holds `apply-fix-to-worktree`'s write (`spit`), which is the JVM's and has no
   deadline. So do the JVM's own reads: `fix-stage/stage-files!` copying the index into the lock (`io/copy`), with the
   lock held, when a FIFO replaces the index after `diff-index` read it; and `fix-file-bytes` reading a path that
   became a FIFO after its `isRegularFile` check. That is so on main.
9. An interrupt that arrives while one of a take-back's path checks runs git stops that check, so that path is left as
   the fix wrote it, uncommitted. The checks of the other paths still run.
10. `bounded-git/run` throws when git cannot start (PR 4f's Known Limits 8), so its callers wrap it in a catch-all
    that reads that as nil.

## Related Issues/PRs

Part of a stack of 27 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
The code comes from PR #2263's last head, with review fixes added. This is PR 4i, stacked on PR 4f (#3303); PR 4h,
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
    base (#3300, merged).
14. PR 4f0, `fix/event-sink-interrupted-write`: an event published on an interrupted thread keeps its file
    (#3349).
15. PR 4f, `fix/pr-fix-bounded-git`: run-bounded kills its child on an interrupt and returns the interrupt as data
    (#3303).
16. PR 4i, `fix/pr-fix-git-deadline`: the fix path's local git calls run with a deadline (this PR).
17. PR 4h, `fix/pr-fix-bounded-gates`: the gates' git and pr-lifecycle's gh calls run with a deadline.
18. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
19. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
20. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
21. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
22. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
23. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
24. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
25. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
26. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
27. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] The interrupt and FIFO tests pass; the mutants listed above as not run are named with the reason.
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
