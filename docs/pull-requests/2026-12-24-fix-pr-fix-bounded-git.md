<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release-executor): run-bounded kills its child on an interrupt and returns the interrupt as data

## Overview

PR 4f of 26 that replace PR #2263. Stacked on PR 4e (`fix/pr-fix-push-lease`, #3300, merged); this PR's base is main.
`release-executor.shell/run-bounded` kills the process and its descendants when the calling thread is interrupted, and
starts nothing on a thread already interrupted. Either way it returns the interrupt as data, with the thread's
interrupt flag set, instead of throwing. The release path's callers read that data: the five that caught
InterruptedException lose those catches, and the seven that had none now keep the interrupt. `remote-branch-sha!`'s
two `git remote get-url` calls run under a 30-second deadline. The fix path's own local git calls get their deadline in
the next PR, 4i (`fix/pr-fix-git-deadline`), and the gates' git and pr-lifecycle's gh calls in PR 4h
(`fix/pr-fix-bounded-gates`), stacked on 4i.

## Motivation

1. PR 4c's Known Limits: an interrupt during `shell/run-bounded` returned at once but left its git running, and nothing
   killed it afterwards, so a listing blocked on a FIFO stayed blocked.
2. Rule 005 (exceptions as data): `run-bounded` returned a timeout as data but threw on an interrupt. Five callers
   caught the exception and turned it into a failure; seven others let a catch-all take it, which cleared the flag, so
   the interrupt was lost.
3. PR 4c's Known Limits: of the local git calls that read config, only the push's listing had a deadline.
   `remote-branch-sha!`'s `get-url` calls, which the fix path's remote tip makes, had none.
4. This PR first also held the fix path's local git calls. With interrupts as data it came to 757 lines, over the
   600-line budget, so it keeps the release-executor half, and PR 4i takes the fix path's half.

## Changes in Detail

1. `release-executor.shell/run-bounded`:
   1. An interrupt while it waits kills the process, its descendants and every process seen as one while it ran
      (`destroy-all!`), and closes the output pipes (`release-readers!`), as the deadline does. It then returns
      `{:exit -1 :out "" :err <message> :interrupted? true :anomaly <anomaly>}`. The exit is `interrupted-exit-code`;
      the message names the command (`:shell/interrupted`); the anomaly is `:unavailable` with subtype
      `:anomalies.release-executor/interrupted`, as agent-environment-kubernetes reports its interrupts. The anomaly
      vocabulary has no `:interrupted` type. The flag is set last: the kill's and the readers' waits would end at once
      with it set.
   2. A thread already interrupted starts nothing and gets the same data, with its own message
      (`:shell/interrupted-before-start`); the flag stays set.
   3. `release-readers!`: an interrupt during its wait cancels the readers, sets the flag again and returns false,
      instead of throwing out of `run-bounded` and losing a timeout's result.
   4. `signalable?`: each kill first checks that the target's pid is above 1 and is not this JVM's. A child's
      descendants are neither, so no kill changes; the check is a guard.
   5. New options: `:env`, the environment the child starts from, used as given (default: this process's without the
      repository-binding variables); `:in`, stdin text or bytes (default: empty); `:out :bytes`.
   6. The interface exposes `release/run-bounded` and `release/interrupted-exit-code`, for PR 4i's fix path.
   7. Messages name a git command by its subcommand, past git's global options and the values of those that take
      one, such as `-c`, `-C` and `--git-dir` (`command-label`): `git cat-file --batch`, where the first three words
      gave `git --no-replace-objects -c`. A `-c` value, which can hold a credential, no longer appears. A word that is
      not a string no longer makes it throw.
2. `release-executor.git`:
   1. `timeout-data` is now `stop-data`, and carries `:interrupted?` as well as `:timed-out?` and the anomaly. Every
      caller that passes a `run-bounded` failure on uses it. `bounded-exec!`, which now calls it, moves to stratum 1,
      and `remote-branch-sha!`, which calls `bounded-exec!`, to stratum 2.
   2. `raw-push!`, `create-pr!`, `config-hooks-failure`, `bounded-exec!` and `remote-branch-sha!`'s `ls-remote` drop
      their InterruptedException catches, which no longer fire. Each keeps its outcome. `raw-push!` and `create-pr!`
      still mark the outcome unknown with `:interrupted?`; `config-hooks-failure` still answers
      `:push/config-interrupted` with no `:interrupted?` key; `bounded-exec!` still fails with `:interrupted?`.
   3. The seven callers that had no catch keep the interrupt with no change of their own, and their failures now say
      `:interrupted?`: `check-gh-auth!`, `create-branch!`, `fetch-branch!`, `raw-force-push!`, `gh-edit-pr-body!`,
      `reuse-existing-pr!` and `find-pr!`. `with-https-token-fallback!` therefore does not retry an interrupted force
      push. `check-gh-auth!` reports an interrupt with its own message, as it does a timeout, not as missing auth.
   4. `exec!` is unchanged: it runs `process/shell`, whose wait still throws, and keeps its catch.
   5. `bounded-exec!`: `exec!` under a deadline, through `shell/run-bounded`. `remote-branch-sha!` runs its two `git
      remote get-url` calls with it, under `config-list-timeout-ms` (30 seconds). The first that times out or is
      interrupted is the result, not the message that origin pushes somewhere other than its fetch URL
      (`:push/probe-destination-differs`), and the second does not run after it.
   6. Docstrings: `config-hooks-failure` says an interrupt now kills the listing; the namespace's, the deadline's and
      the interface's `remote-branch-sha!` name the bounded `get-url` calls.
3. Cleanup after an interrupt: with the flag now left set, a cleanup step that runs git through `run-bounded` would
   start nothing. Every caller was checked. On the release path none has such a step: `with-https-token-fallback!`
   changes neither origin nor `.git/config`, so it has nothing to restore, and it returns an interrupted push as it
   is. On the fix path (PR 4i), `take-back-fix!`'s path checks run git and go through `bounded-git/uninterrupted`;
   `push-fix`'s store deletion and `fix-stage`'s lock removal are file operations.

## Testing Plan

1. `shell-test` (brick):
   1. `options-test`: `:env` is the child's environment (an unset `HOME` stays unset), `:in` its stdin, and `:out
      :bytes` keeps a 0xFF byte.
   2. `signalable-test`: false for this JVM's handle and for pid 1's, when this process can see pid 1 (a pid namespace
      or hidepid can hide it); true for a child the test started. These handles go only to `signalable?`; nothing is
      signalled.
   3. `interrupted-thread-starts-nothing-test`: on an interrupted thread, a program that does not exist is not
      started: the result is `:interrupted?` with exit -1, empty stdout, a message saying the program was not started,
      and the `:unavailable` anomaly with its subtype, not the IOException a start would throw; the flag is still set.
      A git argv with `--git-dir`, `--no-replace-objects`, `-c` and `-C` before `cat-file` is named `git cat-file
      --batch`.
   4. `an-interrupt-ends-the-wait-for-the-readers-test`: on an interrupted thread, `release-readers!` returns false,
      sets the flag again and cancels the three readers. The readers are futures the test made; the child is `true`,
      already exited, and nothing is signalled.
   5. `reparented-helper-is-killed-test`, a test on main that this PR changes, no longer kills the pid it read from its
      file as cleanup. The helper is dead by then, so the pid may name another process; a helper that survived ends
      with its sleep. `kill-if-alive` is gone.
2. `git-test` (brick):
   1. `interrupted-host-calls-are-unknown-outcomes-test`: the stub returns `run-bounded`'s interrupt data with the flag
      set. The push and the PR create still say `:interrupted?`, no HTTPS retry follows, and the flag is kept. The case
      for an interrupt with no message went with the catch it tested.
   2. `check-gh-auth-timeout-test`: an interrupted `gh auth status` keeps `:interrupted?` and its own message.
   3. `a-caller-without-a-catch-keeps-an-interrupt-test`: `find-pr!` on an interrupted thread, through the real
      `run-bounded`, starts no gh and fails with `:interrupted?` and the not-started message; the flag is still set.
   4. `remote-branch-sha-stops-at-a-stopped-get-url-test`: a `get-url` call stopped at its deadline is the lookup's
      result, and neither the second `get-url` nor the `ls-remote` runs.
3. `interrupt-integration-test` (project):
   1. `an-interrupt-kills-the-command-and-its-children-test`: `run-bounded` on a real `sh` that starts a `sleep`. The
      test reads both pids from files the shell writes and checks, before anything is killed, that the shell's parent
      is this process and the sleep's parent is the shell. It then interrupts the waiting thread: both processes are
      gone within 3 seconds, the result is the interrupt data naming the command, and the flag is set.
   2. `an-interrupt-releases-the-readers-after-the-kill-test`: with `destroy-all!` and `release-readers!` stubbed to
      record their calls, an interrupt while `run-bounded` waits calls the kill, then the readers' release, and
      returns the interrupt data with the flag set. Nothing is signalled; the `sh` ends by itself after 2 seconds.
   3. `remote-branch-sha-keeps-an-interrupt-test`: the stub returns the interrupt data during a `get-url` call, and
      during the `ls-remote`; each fails the lookup with its message and leaves the flag set.
4. `push-config-integration-test` (project), changed: a listing interrupted (the stub returns the interrupt data)
   stops the push with `:push/config-interrupted`, no `:interrupted?` key, no push started and the flag still set.
5. Under babashka, 128 namespaces from the components this stack touches: nearly all of `pr-lifecycle`'s, `gate`'s and
   `release-executor`'s test namespaces, and a selection from `dag-executor`, `cli`, `phase-software-factory` and
   `workflow`; 4 of them are test support namespaces. 1687 tests, 7359 passing. The 3 failures and 3 errors fail the
   same way on main under babashka: `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a
   `StackOverflowError` there, and four `gate.format-test` `repair-format-*` tests, one of which fails two assertions.
   On the JVM, the 8 brick test namespaces of the changed code and its callers (release-executor's `shell-test`,
   `git-test` and `git-env-test`, and pr-lifecycle's `fix-head-test`, `fix-loop-test`, `fix-loop-head-test`,
   `fix-loop-stage-test` and `policy-eval-responder-test`): 140 tests, 687 assertions; and through
   `-M:test:integration`, the interrupt and config-listing project namespaces and the four that push or read a fix's
   objects: 30 tests, 167 assertions. No failures or errors.
6. Mutation check, each mutant loaded over the real namespace, then the test that should catch it run, under
   babashka: all 28 killed. PR 4e's 8 mutants of `release-executor.git` run again (G1, G3, G4, G5, G10, E1 to E3), and
   20 are new. `run-bounded` ignoring `:env` (R1), `:in` (R2) or `:out` (R3); starting a process on an interrupted
   thread (R4), or reporting that as a kill (R5); after an interrupt while waiting, returning with the flag clear (R6),
   with the before-start message (R7), or without releasing the readers (R8); the anomaly without its subtype (R9);
   the readers' wait dropping an interrupt (R10) or leaving the readers running (R11); a git command labelled by its
   global options (R12), by a `-c` value (R13) or by `--git-dir`'s value (R14); a stopped call's failure without
   `:interrupted?` (R15); the config listing's interrupt read as an unreadable config (R16); `bounded-exec!` dropping a
   stopped call's data (R17); `remote-branch-sha!` reporting a stopped `get-url` as a destination mismatch (R18), or
   running the second `get-url` after the first stopped (R19); an interrupted gh auth check reported as missing auth
   (R20). R6, R7 and R8 change the interrupt branch, and run only against the test that stubs the kill, so they
   signal nothing.
7. Not run, because they change code that guards or sends signals, and such mutants do not run on the development
   host: `signalable?` always true, or taking pid 1; `destroy-all!` without either guard; the interrupt branch without
   `destroy-all!`; `wait-recording-descendants` without its InterruptedException catch.

## Deployment Plan

No migration.

## Security Considerations

The kills reach only the child's own process tree, and `signalable?` keeps pid 1 and this JVM out of it whatever a
handle says. With the interrupt kept on every release-path call, a cancelled release phase starts no further git or gh
through `run-bounded`. The threat boundary is PR 4c's: a process the session left running that survived the
process-group kill, runs as the same user, and writes the repository (the worktree, the git dir, objects included, and
the repository's config). Out of scope: a process that also races the push itself, and one that changes the user's
global or system git config, credentials or the remote.

## Known Limits

1. The fix path's own local git calls still have no deadline; PR 4i (`fix/pr-fix-git-deadline`) runs them through
   `release/run-bounded`. The gates' git (`gate.git-change/run`) and pr-lifecycle's gh calls (`github/run-gh-command`
   and `repository-coordinates`' `git config`) have none until PR 4h.
2. `release/exec!` and the token fallback's config reads in `with-https-token-fallback!` run with no deadline. The fix
   loop passes no token, so the fallback does not run on the fix path.
3. A process that left the child's tree before it was first recorded (every 100 ms) is not killed on an interrupt, as
   at the deadline. One that was recorded and then left, such as a gpg-agent or credential-cache daemon started during
   the call, is killed with the tree.
4. A timed-out local call's message (`:shell/timed-out`) names a stalled connection or a credential prompt as likely
   causes; those fit the remote calls it was written for.
5. A caller that reads only the exit reports an interrupt as that call's failure: `fetch-branch!` as a failed fetch,
   `find-pr!` as a failed lookup. The failure carries `:interrupted?`, and the thread's flag is set.
6. A git killed on an interrupt gets SIGKILL, as at the deadline, so it cannot remove a lock file it holds. A push
   killed after origin took it can leave its remote-tracking ref's lock (`refs/remotes/origin/<branch>.lock`), and a
   later fetch of that branch fails until the file is removed. Before this PR, an interrupted call ran on and removed
   its own locks.

## Related Issues/PRs

Part of a stack of 26 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
The code comes from PR #2263's last head, with review fixes added. This is PR 4f, stacked on PR 4e (#3300, merged). PR
4i, stacked on this one, bounds the fix path's local git calls, and PR 4h, stacked on 4i, the gates' git and the gh
calls.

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
14. PR 4f, `fix/pr-fix-bounded-git`: run-bounded kills its child on an interrupt and returns the interrupt as data
    (#3303, this PR).
15. PR 4i, `fix/pr-fix-git-deadline`: the fix path's local git calls run with a deadline.
16. PR 4h, `fix/pr-fix-bounded-gates`: the gates' git and pr-lifecycle's gh calls run with a deadline.
17. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
18. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
19. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
20. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
21. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
22. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
23. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
24. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
25. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
26. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] The interrupt tests pass; the mutants listed above as not run are named with the reason.
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
