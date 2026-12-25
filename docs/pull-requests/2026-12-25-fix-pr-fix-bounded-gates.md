<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate, pr-lifecycle): the gates' git and pr-lifecycle's gh calls run with a deadline

## Overview

PR 4h of 27 that replace PR #2263. PR 4i (`fix/pr-fix-git-deadline`, #3309), the PR below it, has merged, so this
PR's base is main.

1. `gate.git-change/run` runs every command the :no-secrets, :syntax, lint and policy-pack gates use to read the change,
   and the :stale-references gate's `repo/git` now runs through it too. On the host it runs them through
   `subprocess/run-bounded`, under a deadline of 60 seconds as shipped in `config/gate/git-change.edn`. In a governed
   run it passes the same deadline to the executor. A call that does not exit in time reads as nil, as a failed call did
   before; so does a call stopped by an interrupt or the capture limit. The gate then does what it did when git failed:
   :no-secrets, :syntax and the policy-pack gates fail, and lint and :stale-references skip with a warning
   (Known Limits 9). On an interrupted thread it starts nothing, and the thread's interrupt flag stays set. Two scratch
   files are still removed after an interrupt: the copy of the index that the no-secrets gate makes in the git dir, and
   the base tree that the lint gate exports. Both removals run under `resource-cleanup/holding-interrupt`, from PR 4f0
   (#3349). subprocess's `run-bounded` gets an `:env` option, for `:execution/git-env`.
2. `github/run-gh-command` runs gh through `release/run-bounded`, under its default deadline of 5 minutes. That covers
   the fix path's gh calls after the push and `github-review-threads/repository-coordinates`'
   `git config --get remote.origin.url`. A deadline or an interrupt comes back as `:gh-command-failed`, the interrupt
   with the thread's flag still set.
3. subprocess's tree kill (`termination/signal-handles!`) skips any handle whose pid is 1 or this JVM's own
   (`pid-guard/signalable?`), checked where the signal is sent.

## Motivation

1. PR 4i's Known Limits 3: the gates' git (`git-change/run` and stale-references' `repo/git`, through
   `clojure.java.shell`) and pr-lifecycle's gh calls (`run-gh-command`, through `process/shell`) had no deadline. A FIFO
   as the repository's config, the index or an object file held a gate with no end, and a FIFO config held the
   `git config` read after the push.
2. An interrupt during either was lost. `clojure.java.shell/sh` and `process/shell` wait in `Process.waitFor`, whose
   `InterruptedException` clears the flag. `git-change/run`'s catch read it as nil and `run-gh-command`'s as
   `:gh-exception`. The process kept running, and the next call started another.
3. The tree kill signalled every live handle it was given, with no check on the pid. No path gives it pid 1 or this
   JVM today: `stop-group!` already leaves both out of a group's members, `stop-tree!`'s handles are the child and its
   descendants, and session listings give no signal targets. The guard is a second check at the point of signalling,
   so that a later caller or listing cannot reach either.

## Changes in Detail

1. `subprocess`:
   1. `run-bounded` takes `:env`. A map given there is the child's whole environment, each key by `name` and each
      value by `str`, as with `clojure.java.shell`'s `:env`. Without `:env`, the child inherits this process's
      environment, as before. Processes are otherwise started as before.
   2. A new namespace, `pid-guard`, holds `signalable?`: true only for a whole number above 1 that is not this JVM's
      pid. `termination/signal-handles!` signals a handle only when `signalable?` holds for its pid and the handle is
      alive. The predicate is a namespace of its own so that `termination`'s strata stay as they are.
2. `gate.git-change-config` (new namespace) reads the deadline, per `foundations/config-as-data` (dewey 007). The value
   is `:gate/git-timeout-ms` in `config/gate/git-change.edn` (new, 60000), checked against `GitChangeConfig` when the
   namespace loads: a whole number of milliseconds from 1 to `Integer/MAX_VALUE` (about 24 days), so that the deadline
   in nanoseconds stays a long. A missing key falls back to `default-timeout-ms`, 60 seconds. A bad value throws at
   load, so it stops startup instead of reaching a gate. The loader has a namespace of its own because stratum lint
   allows three layers per file, as in PR 4i. `gate` now declares `metosin/malli`, which the loader requires, and so
   does `pr-lifecycle`, whose `bounded-git-config` from PR 4i requires it too.
3. `git-change/run` reads the deadline and calls `git-change-runner/attempt` (new namespace, for the same layer
   limit), which runs the command through `in-capsule` or `on-host`:
   1. On an interrupted thread it returns nil and starts nothing, on the host or in the capsule.
   2. On the host it runs `subprocess/run-bounded` with the deadline, `:dir` and `:env` (`:execution/git-env`). Only
      a result with an `:exit` counts, and run-bounded gives one only for `:exited`. `:timed-out`, `:overflowed`,
      `:interrupted` and `:not-started` read as nil. `:overflowed` means past subprocess's capture limit, 64 MiB as
      shipped. Before, such output was read whole.
   3. In the capsule, the executor gets `:timeout-ms` too, and a result it marks `:timed-out?` (at the top or in
      `:data`) reads as nil, as `lint.command`'s `executor-outcome` reads it. Before, the executor used its own
      default, `oci-cli.process/default-exec-timeout-ms` (5 minutes), so a governed run's gate git call now ends at 60
      seconds as shipped.
   4. An `InterruptedException` the executor throws sets the flag again and reads as nil. This is a new clause in the
      existing `try+`.
   5. An interrupt that lands after the command has exited does not discard its output: that output can come back,
      with the flag set.
   6. stale-references' `repo/git` runs `git -C <dir> ...` through `git-change/run` with an empty context, so in this
      process's directory and environment, as `clojure.java.shell/sh` ran it, now under the deadline. Its own catch is
      gone; `git-change/run` reads a git that cannot start as nil, as that catch did.
4. `no-secrets`' `snapshot-tree` removes its index copy and the `<copy>.lock` that a `git add` killed there can leave,
   and `lint.base/remove!` deletes the export. Each runs under
   `resource-cleanup/holding-interrupt`, so the removal still runs after an interrupt and the flag is set again
   afterwards. `gate` now depends on `resource-cleanup`.
5. `pr-lifecycle`'s `github/run-gh-command` runs `release/run-bounded` with `:dir` set to the worktree and
   `:no-trace? true`:
   1. The deadline is run-bounded's default, release-executor's `default-timeout-ms` (5 minutes).
   2. The environment is this process's, without the repository-binding variables (`release/repository-env-vars`:
      `GIT_DIR`, `GIT_WORK_TREE` and the rest), plus `GIT_TERMINAL_PROMPT=0` and `GH_PROMPT_DISABLED=1`. git's trace
      variables are dropped, because gh carries a credential. A `git` that gh or this call runs reads the worktree's
      repository, even when this process runs inside a git hook.
   3. stdin is empty. Before, it was this process's.
   4. A nonzero exit, the deadline and an interrupt are `:gh-command-failed` with `:exit-code` and `:command`, as
      before, plus run-bounded's `:timed-out?` or `:interrupted?`. An interrupt leaves the thread's flag set.
   5. The existing `catch Exception` stays for one case: run-bounded throws when gh cannot start, and that is still
      `:gh-exception`. No catch was added.
   6. `process/shell` killed gh's process tree when the JVM shut down (`:shutdown destroy-tree` in its defaults).
      run-bounded sets no shutdown hook, so a gh still running then is left to finish (Known Limits 11).
6. `git-fixtures` gets `on-thread`, which runs a call on another thread, interrupted first or not, and returns its
   result with the interrupt flag it ended with. A call still running after `thread-deadline-ms` (10 seconds) is
   cancelled.

## Testing Plan

1. `git-change-config-test` (brick), as in PR 4i: a configured value is used and the shipped file's value is loaded; a
   reload with `config/load-config-resource` returning 777 gives 777; no key gives the fallback; 0, -1,
   `Integer/MAX_VALUE` + 1, 1.5, `"60000"` and nil each throw.
2. `git-change-run-test` (brick), with `subprocess/run-bounded` and the executor stubbed:
   1. `every-call-gets-the-configured-deadline-test`: with the deadline at 4321, the host call gets `:timeout-ms`,
      `:dir` and `:env`, and the capsule call gets `:timeout-ms` and `:workdir`.
   2. `a-call-that-does-not-exit-reads-as-nil-test`: on the host, `:timed-out`, `:overflowed`, `:interrupted` and
      `:not-started` read as nil; in the capsule, a result marked `:timed-out?` reads as nil even with exit 0.
   3. `an-interrupted-thread-starts-nothing-test`: nil and the flag still set, with no host or capsule call made.
   4. `an-interrupt-the-executor-throws-keeps-the-flag-test`: nil, with the flag set.
   5. `stale-references-git-runs-under-the-deadline-test`: `repo/git`'s `git -C /w ...` reaches run-bounded with the
      configured deadline and no `:dir`.
3. `subprocess.run-test` (brick): with no `:env`, the child's `env -0` output equals this process's environment; with
   `:env`, it is that map alone, with a keyword key by name and a number value by `str`.
4. `termination-guard-test/signalable-refuses-init-and-this-process-test` (brick): `signalable?` is false for pid 1,
   read as this process's oldest ancestor, and for this JVM's pid. The test passes those two pids to the predicate
   only and sends no signal.
5. `github-test` (brick), with `release/run-bounded` stubbed:
   1. `run-gh-command-runs-gh-bounded-in-the-worktree-test`: the arguments arrive as given, with `:dir` the worktree,
      `:no-trace? true` and no `:timeout-ms` (the default deadline); the output is trimmed.
   2. `run-gh-command-returns-a-deadline-or-an-interrupt-as-a-failure-test`: a timed-out result (exit 124) and an
      interrupted one (exit -1) are `:gh-command-failed` with the exit code and `:timed-out?` or `:interrupted?`.
   3. `run-gh-command-returns-a-gh-that-cannot-start-as-data-test`: a run-bounded that throws is `:gh-exception`.
6. `git-change-interrupt-integration-test` (project; each test takes 350 to 800 ms under babashka):
   1. `a-git-held-by-a-fifo-config-ends-at-the-deadline-test`: with `.git/config` a FIFO and the deadline at 500 ms,
      `git rev-parse` reads as nil after the deadline and before `without-blocking` gives up (5 seconds). When the
      deadline does not end git, as under mutant G9, the test opens the FIFO read-write, which ends git's wait to open
      it, puts an empty file at its path and closes the FIFO, so that git reads end-of-file and exits; no signal is
      sent.
   2. `an-interrupted-gate-fails-test`: the no-secrets gate on an interrupted thread fails with
      `:worktree-uninspectable`, and the flag is still set.
   3. `the-scratch-index-is-removed-after-an-interrupt-test`: just before the gate's `git add -A` into its index copy,
      a stand-in leaves git's lock file beside the copy, as a git killed there can, and interrupts the thread; the gate
      fails, the flag is set, and neither the copy nor its lock is left in the git dir.
   4. `the-base-export-is-removed-after-an-interrupt-test`: an interrupt after the lint gate's base export was
      written; the export is deleted and the flag is set.
7. No test reaches a real gh: the pr-lifecycle, cli, workflow and phase-software-factory namespaces of the suite below,
   run under babashka with `release/run-bounded` made to throw for any gh command, made no gh call.
8. Under babashka, 140 namespaces: PR 4i's 130; `git-change-run-test` and `git-change-config-test`; subprocess's
   `config-test`, `interface-test`, `run-test`, `termination-guard-test` and `termination-group-test`; resource-cleanup's
   `interrupt-cleanup-test`; and the project's `git-change-interrupt-integration-test` and
   `git-change-integration-test`. 4 of them are test support namespaces. 1718 tests, 7518 passing. The 3 failures and
   7 errors are the 3 and 3 PR 4f lists, which fail the same way on main under babashka
   (`fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` and four `gate.format-test` `repair-format-*`
   tests), and four `termination-guard-test` tests (`ownership-test`, `group-leader-start-before-listing-test`,
   `session-test` and `group-leader-session-test`), which fail the same way on PR 4i's tree under babashka. For
   babashka, `fix-loop-head-test` is loaded from a copy that throws an `IOException` where it throws an
   `AccessDeniedException`.
9. JVMSUITE
10. Mutation check under babashka, each mutant loaded over the real namespace and the test that should catch it run:
    all 31 killed.
    1. `:env` ignored (E1), added to the environment instead of replacing it (E2), with keys (E3) or values (E4) not
       converted, the environment cleared with no `:env` (E5), or not passed on by `run-bounded` (E6).
    2. An interrupted thread starting a command (G1); the host call (G2) or capsule call (G3) without the configured
       deadline; a result with no `:exit` read as exit 0 (G4), or a capsule call marked timed out read as output (G5);
       an executor's `InterruptedException` clearing the flag (G6); the index copy's (G7) or the export's (G8) removal
       not held off an interrupt; the host deadline at an hour (G9); `:execution/git-env` dropped (G10); `run` passing
       the fallback instead of the configured deadline (G11); the index copy's lock file left (G12); stale-references'
       `repo/git` back on `clojure.java.shell` (R1).
    3. The config's: the fallback winning over the config (C1), the schema taking 0 and negatives (C2), anything (C4)
       or a value past `Integer/MAX_VALUE` (C5), and the loaded deadline ignoring the file (C3).
    4. gh run with trace variables kept (H1), outside the worktree (H2), losing run-bounded's flag (H3), or back on
       `process/shell` (H4).
    5. `signalable?` taking every pid (S1), pid 1 (S2) or this JVM's pid (S3). These mutate only the predicate, and
       the one test they run calls only the predicate, so they send no signal.
11. Not run on this host: `signal-handles!` without the guard. It sends signals, and mutants of signal-sending code do
    not run on this machine. No test covers it: none hands the tree kill a handle for pid 1 or this JVM, since a
    mistake there would signal it.

## Deployment Plan

No migration. `config/gate/git-change.edn` ships the gates' 60-second deadline; a value there that is not a whole
number of milliseconds from 1 to `Integer/MAX_VALUE` stops startup. In a governed run that deadline replaces the
executor's 5-minute default for the gates' git, so a repository whose `git add -A` takes longer needs a larger
`:gate/git-timeout-ms`. A gh call that runs past 5 minutes now fails with `:timed-out?` instead of waiting.

## Security Considerations

A FIFO as the repository's config, index or an object file can no longer hold a gate that reads git through
`git-change/run` or stale-references' `repo/git`: each call ends at its deadline and what it started is killed. The gate
then does what it already did when git could not read the repository. :no-secrets, :syntax and the policy-pack gates
fail. Lint skips with a warning when it cannot resolve the base or list the declaration, and :stale-references passes
with a warning when git does not answer (Known Limits 9). Within the threat boundary, a malformed config already gave
those two the same skip, so the deadline adds no way past them; before, the FIFO held them with no end. The guard keeps
a stop from signalling pid 1 or this JVM whatever a later caller or listing gives it. gh no longer inherits `GIT_DIR` or
similar variables that would point its git at another repository, nor git's trace variables, which can write a
credential to a log. The threat boundary is PR 4c's, as in PR 4i.

## Known Limits

1. Each git call has its own deadline, and a gate makes several, so a FIFO config can hold a gate for several minutes
   before it fails. Each gh call has its own 5-minute deadline too, and a readback that pages
   (`unresolved-review-threads`) makes several calls.
2. A call killed at its deadline or on an interrupt gets SIGTERM, then SIGKILL. The lint gate's export script prints
   its directory only at the end, so an export killed part way leaves its temp directory behind.
3. Output past the capture limit (64 MiB as shipped) reads as nil, so a file or blob that large is one the gates cannot
   read, as in Known Limits 9.
4. In a governed run, the executor enforces the gates' deadline; this PR passes it and reads the executor's timed-out
   result.
5. `lint.command/run-linter` already ran linters through `run-bounded`, which starts a command even on an interrupted
   thread and then stops it at once. That is unchanged.
6. The gh deadline is release-executor's `default-timeout-ms`, a source constant, not config. Moving it and
   `config-list-timeout-ms` into config is separate work.
7. The other gh and git runners in pr-lifecycle still have no deadline, and an interrupt there is still lost. Through
   `process/shell`: `github/run-gh-with-stdin` (`post-review!`), `github/git-head-sha`, `ci-checks/run-gh-command`
   (used by `pr-reviews`), `merge/run-gh-command`, `review-scheduler`'s `run-gh` and `git-sh`, `pr-poller`'s `run-gh`,
   `conflict-resolution.git`'s `run-cmd` and `policy-eval.git`'s `git-sh`. Through an untimed deref of
   `process/process`: `monitor-worklist`'s `fetch-pr-state` (`gh pr view`). `resume-dispatcher`'s webhook call runs
   curl with its own `--max-time`, and an interrupt there is lost too.
8. `signalable?` checks the pid only. Against a pid reused by another process, the JDK's check of a handle's start
   time before it signals still applies. release-executor's shell has its own private `signalable?` with the same
   rule; sharing one would add a dependency release-executor does not have.
9. Lint and :stale-references read a git call that cannot finish as they read a repository git cannot read: lint skips
   (`:lint/no-base`, `:lint/no-listing`) and :stale-references passes with a warning. So a FIFO config, the deadline,
   the capture limit or an interrupted thread gives those two a skip, not a failure; on an interrupted thread the flag
   stays set for the caller. Making them fail closed when git cannot be read is separate work.
10. `precommit-discipline`'s `exec-git` still runs `clojure.java.shell/sh` with no deadline. It is a policy gate that
    the implement phase does not run by default.
11. A gh still running when the JVM shuts down is no longer killed with it (Changes 5.6). run-bounded's kill covers a
    deadline and an interrupt, not JVM exit.
12. On the host, each git call now goes through run-bounded's capture loop, which pauses `capture/poll-ms` (10 ms) when
    no output is ready. Under babashka, 50 `git rev-parse HEAD` calls averaged 24 ms each through
    `clojure.java.shell` and 33 ms through run-bounded, on a machine also running other JVM jobs. A gate that reads a
    change of many files makes several calls per file, so it takes longer by that much per call.

## Related Issues/PRs

Part of a stack of 27 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
The code comes from PR #2263's last head, with review fixes added. This is PR 4h. PR 4i (#3309), the PR below it, has
merged, so its base is main. PR 5 comes next.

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
    (#3349, merged).
15. PR 4f, `fix/pr-fix-bounded-git`: run-bounded kills its child on an interrupt and returns the interrupt as data
    (#3303, merged).
16. PR 4i, `fix/pr-fix-git-deadline`: the fix path's local git calls run with a deadline (#3309, merged).
17. PR 4h, `fix/pr-fix-bounded-gates`: the gates' git and pr-lifecycle's gh calls run with a deadline (this PR).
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

- [x] The new tests pass; the mutant listed above as not run is named with the reason.
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
