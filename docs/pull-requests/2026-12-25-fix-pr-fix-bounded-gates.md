<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate, pr-lifecycle, dag-executor): the gates' git and pr-lifecycle's gh calls run with a deadline

## Overview

PR 4h of 27 that replace PR #2263. PR 4i (`fix/pr-fix-git-deadline`, #3309), the PR below it, has merged, so this
PR's base is main.

1. `gate.git-change/run` runs every command the :no-secrets, :syntax, lint and policy-pack gates use to read the change,
   and the :stale-references gate's `repo/git` now runs through it too. On the host it runs them through
   `subprocess/run-bounded`, under a deadline of 60 seconds as shipped in `config/gate/timeouts.edn`. In a governed run
   it passes the same deadline to the executor. A call that does not exit in time reads as nil, as a failed call did
   before; so does a call stopped by an interrupt or the capture limit. The gate then does what it did when git failed:
   :no-secrets and :syntax fail, and the policy-pack gates judge the whole file. Lint, :stale-references and :format
   used to skip with a warning; when a read ended without exiting they now deny instead, with an error marked
   `:check/unfinished` (Changes 4). The other readers of `git-change/run` read such a call as nil: `gate/change-diff`,
   the review phase's base diff, and `gate/outgoing-secrets`, the persist scan (Known Limits 3). On an interrupted
   thread it starts nothing, and the thread's interrupt flag stays set. Two scratch files are still removed after an
   interrupt: the copy of the index that the no-secrets gate makes in the git dir, and the base tree that the lint gate
   exports. Both removals run under `resource-cleanup/holding-interrupt`, from PR 4f0 (#3349). The base tree's removal
   has a bound of its own, 60 seconds as shipped, and one that fails or does not finish is logged and leaves the verdict
   as it is. subprocess's `run-bounded` gets an `:env` option, for `:execution/git-env`.
2. `github/run-gh-command` runs gh through `release/run-bounded`, under its default deadline of 5 minutes. That covers
   the fix path's gh calls after the push and `github-review-threads/repository-coordinates`'
   `git config --get remote.origin.url`. A deadline or an interrupt comes back as `:gh-command-failed`, the interrupt
   with the thread's flag still set.
3. subprocess's tree kill (`termination/signal-handles!`) skips any handle whose pid is 1 or this JVM's own
   (`pid-guard/signalable?`), checked where the signal is sent.
4. The Kubernetes executor marks a pod lookup that runs out of the call's time `:timed-out?`, as the other executors
   mark a call that did (Changes 8).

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
   so that a later caller or listing cannot reach either. For pid 1 it keeps a signal from being sent. For this JVM's
   handle the JDK refuses the destroy with an `IllegalStateException`, which would end the rest of the stop; the
   guard skips the handle instead.

## Changes in Detail

Behavior change in `dag-executor`'s executor contract: the Kubernetes executor now marks a pod lookup that ran out of
the call's time `:timed-out? true` at the top level, as the OCI and worktree executors mark a call that did (Changes
8). Two callers outside the gates change with it. verify's capsule test run (`run-tests-in-capsule!`) gives the
terminal `:verify/timeout` verdict in place of a test failure that is sent back to implement. The capsule linter run
(`lint.capsule/outcome`) reads it as `:timed-out` in place of `:not-started`, still a denial marked unfinished but with
the `:lint/timed-out` text, and `run-linter` retries it as it retries any timed-out run, up to `:max-runs` (3) times the
linter's `:timeout-ms`.

1. `subprocess`:
   1. `run-bounded` takes `:env`. A map given there is the child's whole environment, each key by `name` and each
      value by `str`, as with `clojure.java.shell`'s `:env`. Without `:env`, the child inherits this process's
      environment, as before. Processes are otherwise started as before.
   2. A new namespace, `pid-guard`, holds `signalable?`: true only for a whole number above 1 that is not this JVM's
      pid. `termination/signal-handles!` signals a handle only when `signalable?` holds for its pid and the handle is
      alive. The predicate is a namespace of its own so that `termination`'s strata stay as they are.
2. The deadline is `:gate/git-timeout-ms` (60000) in `config/gate/timeouts.edn`, the file that already sets the capsule
   read deadline, per `foundations/config-as-data` (dewey 007). The same file now holds `:gate/cleanup-timeout-ms`
   (60000), the bound on a cleanup command (Changes 5). Both are required keys of `timeouts-config/Timeouts`, with no
   fallback in code. Every deadline in that schema, the capsule read deadline now included, is a whole number of
   milliseconds from 1 to `Integer/MAX_VALUE` (about 24 days): `run-bounded` and the OCI and Kubernetes executors'
   `environment-deadline/call-deadline` turn it into nanoseconds, which must stay a long. Before this PR the capsule
   read deadline had no maximum, and a value past about 9.2 × 10^12 ms threw `ArithmeticException` in the executor at
   the call. A missing key or a bad value throws when `timeouts-config` loads, so it stops startup instead of reaching
   a gate. `git-change/run`, `cleanup!` and the two messages that name a deadline read their key from
   `timeouts-config/timeouts` at each call. A var of their own in `git-change`, as the capsule read deadline has, would
   move `run` up a layer and put the namespace over stratum lint's three. `pr-lifecycle` now declares `metosin/malli`,
   which `bounded-git-config` (PR 4i), `fix-spec-config`, `listener-registry`, `monitor-worklist` and
   `resume-dispatcher` already required without declaring it.
3. `git-change/run` reads the deadline and calls `git-change-runner/attempt` (new namespace, for the same layer
   limit), which runs the command through `in-capsule` or `on-host`. Its `catch Exception` is the one `run` had, inside
   slingshot's `try+`, which matches an ex-info by its data, so an ex-info is not caught; the host path throws none.
   1. On an interrupted thread it returns nil and starts nothing, on the host or in the capsule. `attempt` reports
      the call's ending in run-bounded's `:outcome` terms, the capsule's too, so `run` can note one that did not
      exit (Changes 4).
   2. On the host it runs `subprocess/run-bounded` with the deadline, `:dir` and `:env` (`:execution/git-env`). Only
      a result with an `:exit` counts, and run-bounded gives one only for `:exited`. `:timed-out`, `:overflowed`,
      `:interrupted` and `:not-started` read as nil. `:overflowed` means past subprocess's capture limit, 64 MiB as
      shipped. Before, such output was read whole.
   3. In the capsule, the executor gets `:timeout-ms` too, and a result it marks `:timed-out?` reads as nil. Every
      executor marks it at the top level, where `lint.capsule/outcome` reads it too; Changes 8 adds the Kubernetes pod
      lookup. Before, the OCI executor used its own default, `oci-cli.process/default-exec-timeout-ms` (5 minutes),
      and the Kubernetes executor had none (`kubernetes-exec/no-deadline-host-ms`, a week, and no deadline on the pod
      lookup), so a governed run's gate git call now ends at 60 seconds as shipped. The executors report an interrupt
      as a result with the thread's flag set again (exit 130 from the OCI executor, an `:exec-interrupted` error from
      the worktree executor, the transport's exit from the Kubernetes executor), and the OCI and Kubernetes executors
      mark their output limit `:output-limit?` (#3362). The worktree executor cuts its output short and keeps the
      exit instead; governed runs, the only ones that give the gates an executor, refuse it
      (`runner-environment/select-capsule-executor`). `in-capsule` reads a result that comes back with the flag set
      as `:interrupted`, and one marked `:output-limit?` as `:overflowed`, as #3362's `lint.capsule/outcome` does, so
      both read as nil and count as unfinished (Changes 4).
   4. An `InterruptedException` an executor throws sets the flag again and reads as `:interrupted`. This is a new
      clause in the existing `try+`; none of the three executors throws one today.
   5. On the host, an interrupt that lands after the command has exited does not discard its output: that output
      can come back, with the flag set. In the capsule, a result that comes back with the flag set reads as
      interrupted.
   6. stale-references' `repo/git` runs `git -C <dir> ...` through `git-change/run` with only the gate's watch (Changes
      4) as its context, so in this process's directory and environment, as `clojure.java.shell/sh` ran it, now under
      the deadline. Its own catch is gone; `git-change/run` reads a git that cannot start as nil, as that catch did.
      That catch was a plain `try`, so it also caught an ex-info, which nothing on this path throws.
4. Lint and :stale-references fail closed when a git read did not finish, and :format does too (4.6). Both are
   registered through `git-change/failing-closed`, which runs the gate's check with an empty set in its context
   (`watched`, in the new namespace `git-change-watch`). `git-change/run` adds to that set the ending of each call that
   did not exit: `:timed-out`, `:overflowed` or `:interrupted` (`noted`). Lint's removal of its base export does not
   count: it runs through `git-change/cleanup!`, outside the watch (Changes 5). When the set is not empty after the
   check, the gate denies with an error, `:lint-git-unfinished` or `:stale-references-git-unfinished`, and the check's
   errors that a completed read found (4.4). Its message is the catalog's `:lint/git-unfinished` or
   `:stale-references/git-unfinished`, with the reasons from `:git-change/*`; it tells the operator that the gate's
   verdict is unknown and how the command ended, so the denial is not read as a finding. The same text is its
   `:check/unfinished`. That is PR #3356's marker: the implement and verify phases end with a check-unfinished verdict
   when every error of every failed gate has it, and do not ask the implementer to fix it. A policy pack's `:lint`
   capability runs the registered gate's check (`capabilities.gates/check-lint`), so it fails closed the same way.
   1. Before, such a read was nil, and the gates skipped as when git cannot read the repository: lint with
      `:lint/no-base` or `:lint/no-listing`, stale-references with `:stale-references/git-unavailable`, and
      stale-references also read a `git show` as a new file and a `git grep` as no references. The deadline made
      that reachable from a slow repository, such as a large or deep tree.
   2. A git that exits nonzero, or cannot start, still gives the old skip (Known Limits 9).
   3. stale-references' reads take the gate's context and pass only the watch on (`git-change/watch-only`):
      `repo/git` and `after-content` still run in this process's directory, and `change-base` still resolves the
      base in the worktree.
   4. An error a failed or unfinished read made is marked `:check/from-failed-read` where the read fails, and
      `git-change/checked` keeps only the unmarked errors beside the unfinished one, so a finding a completed read made,
      such as lint's uncovered paths, still asks the implementer for a repair. Lint marks its error for changed files it
      could not list (`:lint-unlisted-changes`), for a declaration git cannot read (`:lint-declaration` from
      `:unreadable`), and for a linter's findings when the base export or a `base-has?` listing returned nil, so the
      base was not compared (`lint-base/outcome`; `base-has?` now returns nil for a listing git cannot read). A linter's
      findings on files whose base listing showed the base lacks them are an error of their own, unmarked, since no base
      run could excuse them; `lint-base/outcome` returns the entries for one linter, and `lint.check` concatenates them.
      A linter declared `:scope :repository` (`lint-base/repository-outcome`, from main) marks its error the same way
      when the export or a `base-has?` listing returned nil.
      stale-references marks its errors per run, not per read: when any of its watched calls ended without exiting,
      `git-change/marked-per-run` marks every error (`git-change-watch/unfinished?`), so the gate denies as before.
   5. `git-change/resolve-base` ends its search with nil at a candidate whose read ended without exiting, so no later
      candidate, another commit, becomes the base. Before, it went on to the next one: when the task base's read timed
      out and an older base resolved, lint measured the change from the older base, and a finding on a file only the
      older base lacks was an unmarked error, kept beside the unfinished one. Now lint skips with `:lint/no-base` inside
      the unfinished denial, which then holds the unfinished error alone. The other readers of the base do what they
      do when no candidate resolves: :no-secrets and :syntax deny with `:worktree-uninspectable` (syntax's
      `checkout-sources` is nil; no-secrets reads no snapshot or outgoing commits), the policy-pack gates judge the
      whole file, `:format` denies (4.6), stale-references' `change-base` measures from HEAD with its errors marked per
      run, and the review phase's base diff (`git-change/base-diff`) is nil.
   6. `:format` is registered through `git-change/failing-closed` too, with `:format-git-unfinished` and the catalog's
      `:format/git-unfinished`. Before, a read that did not finish made it skip, which passes: with no base,
      `:format/no-base`, and with no listing of the base tree, `:format/no-listing`. After 4.5 a task base whose read
      timed out gives no base, so a gate set without :lint would have passed the change. `format.check` marks its
      denials for a declaration git cannot read (`:format-declaration` from `:unreadable`) and for changed files it
      cannot list (`:format-unlisted-changes`) `:check/from-failed-read`, as lint marks its own, so when a read did not
      finish the gate holds the unfinished error alone. That error carries `:check/unfinished`: implement's
      `prior-gate-failures` and its denial history leave it out (`phase-gate/code-failures`), and when it is the only
      error, implement ends `:implement/check-unfinished` (`phase-gate/unfinished-reason`), as for lint. The gate has
      no `:repair`. A formatter's own run is not a git read and is not watched; one that does not finish already
      denies marked `:check/unfinished` (`formatter-kind`).
5. `no-secrets`' `snapshot-tree` removes its index copy and the `<copy>.lock` that a `git add` killed there can leave,
   and `lint.base/remove!` deletes the export. Each runs under `resource-cleanup/holding-interrupt`, so the removal
   still runs after an interrupt and the flag is set again afterwards. `gate` now depends on `resource-cleanup`.
   1. The export's removal runs through `git-change/cleanup!` (new), where the checkout is, as `run` runs a read,
      but under `:gate/cleanup-timeout-ms` and outside the watch, so how it ends never changes the verdict.
   2. Any ending but exit 0 is logged at warn as `:gate/cleanup-failed` on the context's `:execution/logger`, with
      the catalog's `:git-change/cleanup-failed` text naming the command and how it ended. With no logger, nothing is
      logged. `gate` now depends on `logging`.
   3. The no-secrets index removal still runs through `run`. That gate is not wrapped in `failing-closed`, so its
      removal never counted.
6. `pr-lifecycle`'s `github/run-gh-command` runs `release/run-bounded` with `:dir` set to the worktree and
   `:no-trace? true`:
   1. The deadline is run-bounded's default, release-executor's `default-timeout-ms`, which reads
      `:release-executor/default-timeout-ms` from `config/release-executor/timeouts.edn` (5 minutes).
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
7. `git-fixtures` gets `on-thread`, which runs a call on another thread, interrupted first or not, and returns its
   result with the interrupt flag it ended with. A call still running after `thread-deadline-ms` (10 seconds) is
   cancelled. It also gets `host-ctx`, `git-failed`, `ended` and `exited`, the host context and run-bounded results that
   `git-change-run-test` and `git-unfinished-gates-test` each built on their own before; both now use the shared ones,
   as does the new `git-change-cleanup-test`. Its `deadlines` gives the shipped deadlines with some replaced, which the
   tests put in place of `timeouts-config/timeouts`.
8. `dag-executor`'s Kubernetes `execute!` looks the pod up first when this executor has not cached it, within the
   call's deadline, as before. A lookup that runs out of that time gives `:pod-timeout`; it is now also marked
   `:timed-out? true` at the top level (`marked-lookup`), as the OCI and worktree executors mark a call that ran out
   of time. Before, only Kubernetes left it unmarked. The lookup runs only for an environment this executor instance
   did not acquire: `acquire`'s `admission/retain!` caches the pod otherwise. Three callers read the mark:
   1. The gates' `in-capsule`: the call reads as `:timed-out`, so lint, :stale-references and :format deny, marked
      unfinished (Changes 4). Before, it read as a nonzero exit, so the gates skipped as when git cannot read the
      repository (Known Limits 9).
   2. The capsule linter run (`lint.capsule/outcome`, #3362): `:timed-out` in place of `:not-started`. Both are
      denials marked `:check/unfinished` (`finding/unfinished-outcomes`), so the verdict is the same; the message is
      `:lint/timed-out` in place of `:lint/not-started`. `run-linter`'s `until-in-time` retries a timed-out run up to
      `:max-runs` (3), each under the linter's own `:timeout-ms` (5 minutes by default), so a lookup that runs out is
      now retried like any timed-out run, for at most `max-runs × timeout-ms` (Known Limits 16).
   3. verify's `run-tests-in-capsule!`: the terminal `:verify/timeout` verdict, the one it gives a hung test process.
      Before, the unmarked error parsed as an unsummarized failure, which sends the work back to implement when
      `:on-fail` is set, asking the implementer to fix code for a cluster that was slow. verify passed `:timeout-ms`
      before this PR, so this case predates it.
   No other caller of an `execute!` result reads `:timed-out?` or `:pod-timeout`. `exec-argv` makes the same lookup
   and still returns `:pod-timeout` unmarked (Known Limits 15).

## Testing Plan

1. The deadlines' config:
   1. `timeouts-config-test` (brick, changed): the shipped file's three deadlines are the ones loaded. A file with every
      key at 1, or with any one of them at `Integer/MAX_VALUE`, is taken. One with any of the three keys left out, or
      with one of them at 0, -1, 1.5, `"60000"`, nil or `Integer/MAX_VALUE` + 1, is refused.
   2. `timeouts-config-load-integration-test` (project, new; it reloads `timeouts-config`): with
      `config/load-config-resource` returning 11, 777 and 888 for the capsule read, git and cleanup keys,
      `timeouts-config/timeouts` holds them, a read through `git-change/run` gets 777 and a cleanup through `cleanup!`
      gets 888. With any key left out, or at 0, the load throws. Loaded again from the shipped file, the calls get its
      values.
2. `git-change-run-test` (brick), with `subprocess/run-bounded` and the executor stubbed:
   1. `test-every-call-gets-the-configured-deadline`: with the deadline at 4321, the host call gets `:timeout-ms`,
      `:dir` and `:env`, and the capsule call gets `:timeout-ms` and `:workdir`.
   2. `test-a-call-that-does-not-exit-reads-as-nil`: on the host, `:timed-out`, `:overflowed`, `:interrupted` and
      `:not-started` read as nil; in the capsule, a result marked `:timed-out?` reads as nil even with exit 0.
   3. `test-an-interrupted-thread-starts-nothing`: nil and the flag still set, with no host or capsule call made.
   4. `test-an-interrupt-the-executor-throws-keeps-the-flag`: nil, with the flag set. No executor throws one today
      (Changes 3.4); this covers the clause.
   5. `test-stale-references-git-runs-under-the-deadline`: `repo/git`'s `git -C /w ...`, given a context that names
      a checkout and an executor, reaches run-bounded with the configured deadline and no `:dir`.
   6. `test-a-check-whose-call-did-not-exit-is-denied`: a check wrapped by `failing-closed` gives its own result when
      its call exited, even nonzero, or could not start. It is denied, with one error marked `:check/unfinished`, when
      the call timed out, overflowed or was interrupted on the host; when the executor marked it timed out, the pod
      lookup's error included, or `:output-limit?`; when the executor set the flag again and gave exit 130 or an
      `:exec-interrupted` error, as the OCI and worktree executors do; on an interrupted thread; and when the executor
      threw an `InterruptedException`. The flag stays set in the interrupt cases. A timeout's message names the
      configured deadline.
3. `git-unfinished-gates-test` (brick), the :lint and :stale-references gates as registered, with run-bounded stubbed
   (:format's cases are Testing Plan 22):
   1. A git that exits 128 gives each gate's old skip, a pass.
   2. Lint denies with `:lint-git-unfinished`, marked unfinished, when the base resolution times out, and when the
      base resolves and the declaration's listing times out.
   3. :stale-references denies with `:stale-references-git-unfinished` when its first probe times out, when only the
      base resolution does, and when only the read of a changed file's content does.
4. `git-change-cleanup-test` (brick, new), with run-bounded stubbed and a collecting logger in the context:
   1. `test-a-cleanup-that-does-not-succeed-leaves-the-verdict`: a check wrapped by `failing-closed` that exports the
      base tree and gives findings keeps that result when the export's removal times out, exits 1 or cannot start,
      with one `:gate/cleanup-failed` entry each time. A removal that exits 0 logs nothing.
   2. `test-a-cleanup-runs-under-its-own-bound`: with the read deadline at 4321 and the cleanup bound at 1234, the
      export gets 4321 and the removal 1234, and the entry for a removal stopped there names 1234 ms.
5. `dag-executor.kubernetes-execute-test` (brick, new): `execute!` on an environment the executor has not cached, with
   the pod lookup stubbed and `exec-in-pod` made to throw an `AssertionError`. A lookup that gives `:pod-timeout`
   returns it with `:timed-out? true` at the top level, and no command runs. One that gives `:pod-not-found` has no
   `:timed-out?`.
6. `phase-software-factory.task-base-test/test-a-git-hook-environment-does-not-redirect-the-diff` (brick, changed): it
   gave a command run without `:env` the hook's environment by replacing `clojure.java.shell/sh`, which the gates no
   longer call. It now does so through `subprocess/run-bounded`, so its second assertion again shows that a git that
   inherits the hook's variables reads the other repository.
7. `subprocess.run-test` (brick): with no `:env`, the child's `env -0` output equals this process's environment; with
   `:env`, it is that map alone, with a keyword key by name and a number value by `str`.
8. `termination-guard-test` (brick), sending no signal:
   1. `test-init-and-this-process-are-never-signalable`: `signalable?` is false for pid 1, read as this process's
      oldest ancestor, and for this JVM's pid. The test passes those two pids to the predicate only.
   2. `test-a-signal-never-reaches-init-or-this-process`: `signal-handles!`, given live stub handles for pid 1, this
      JVM and an exited child, signals only the child's: TERM, or KILL when forced. The stubs are the namespace's
      `stub-handle`, a `reify ProcessHandle` whose `destroy`, `destroyForcibly` and `isAlive` only record and reach no
      process. pid 1 is a named constant, `init-pid`, given only to a stub; the other pids are read from this process
      and a child the test starts.
9. `github-test` (brick), with `release/run-bounded` stubbed:
   1. `test-gh-runs-bounded-in-the-worktree`: the arguments arrive as given, with `:dir` the worktree,
      `:no-trace? true` and no `:timeout-ms` (the default deadline); the output is trimmed.
   2. `test-a-gh-deadline-or-interrupt-comes-back-as-a-failure`: a timed-out result (exit 124) and an
      interrupted one (exit -1) are `:gh-command-failed` with the exit code and `:timed-out?` or `:interrupted?`.
   3. `test-a-gh-that-cannot-start-comes-back-as-data`: a run-bounded that throws is `:gh-exception`.
10. `git-change-interrupt-integration-test` (project; each test takes 140 ms to 3 seconds under babashka):
    1. `test-a-git-held-by-a-fifo-config-ends-at-the-deadline`: with `.git/config` a FIFO and the deadline at 500 ms,
       `git rev-parse` reads as nil after the deadline and before `without-blocking` gives up (5 seconds). When the
       deadline does not end git, as under mutant G9, the test opens the FIFO read-write, which ends git's wait to open
       it, puts an empty file at its path and closes the FIFO, so that git reads end-of-file and exits; no signal is
       sent.
    2. `test-lint-and-stale-references-deny-on-a-fifo-config`: with the same FIFO config and deadline, the lint gate
       denies with `:lint-git-unfinished` and :stale-references with `:stale-references-git-unfinished`, each marked
       `:check/unfinished`.
    3. `test-an-interrupted-gate-fails`: the no-secrets gate on an interrupted thread fails with
       `:worktree-uninspectable`, and the flag is still set.
    4. `test-the-scratch-index-is-removed-after-an-interrupt`: just before the gate's `git add -A` into its index copy,
       a stand-in leaves git's lock file beside the copy, as a git killed there can, and interrupts the thread; the gate
       fails, the flag is set, and neither the copy nor its lock is left in the git dir.
    5. `test-the-base-export-is-removed-after-an-interrupt`: an interrupt after the lint gate's base export was
       written; the export is deleted and the flag is set.
    6. `test-a-hung-cleanup-ends-at-its-bound`: a `sh` that writes its pid to a file and then becomes `sleep 60`, run
       through `git-change/cleanup!` with the bound at 3 seconds, returns after the bound and before the sleep would
       end, with one `:gate/cleanup-failed` entry, and its pid is no longer running. The test reads the pid from the
       process table and sends no signal; run-bounded's own kill at the deadline stops the sleep.
11. No test reaches a real gh: the pr-lifecycle, cli, workflow and phase-software-factory namespaces of the suite below,
    run under babashka with `release/run-bounded` made to throw for any gh command, made no gh call.
12. Under babashka, with main (3e6ab7553) merged in, 149 namespaces: PR 4i's 130; `git-change-run-test`,
    `git-unfinished-gates-test` and `git-change-cleanup-test`; gate's `timeouts-config-test`, dag-executor's
    `kubernetes-execute-test`, lint's `base-test`, `command-test` and `finding-test` and capabilities' `violation-test`,
    from main; subprocess's `config-test`, `interface-test`, `run-test`, `termination-guard-test` and
    `termination-group-test`; resource-cleanup's `interrupt-cleanup-test`; phase-software-factory's `task-base-test`;
    and the project's `git-change-interrupt-integration-test`, `git-change-integration-test` and
    `timeouts-config-load-integration-test`. 4 of them are test support namespaces. 1762 tests, 7748 passing. There are
    3 failures and 9 errors. Seven of the errors and the failures are in tests this PR does not change:
    `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test`; four `gate.format-test` tests
    (`repair-format-applies-lsp-text-edits`, twice, `repair-format-writes-through-a-symlink`,
    `repair-format-keeps-the-file-mode` and `repair-format-writes-under-the-original-mode`); and four
    `termination-guard-test` tests (`ownership-test`, `group-leader-start-before-listing-test`, `session-test` and
    `group-leader-session-test`). The eighth error is the new `test-a-signal-never-reaches-init-or-this-process`: like
    those four, it builds `stub-handle`, and babashka cannot reify `ProcessHandle`. The ninth is main's
    `git-change-test/test-a-capsule-read-passes-on-an-interrupt-or-error-an-exec-carries`, which builds a
    `StackOverflowError` by reflection, and babashka cannot. The other ten, by test name, come up on main's base
    (c3705bc23) under babashka, over the 142 of these namespaces main has (1718 tests, 7540 passing). On the JVM (item
    13) these tests pass. For babashka, `fix-loop-head-test` is loaded from a copy that throws an
    `IOException` where it throws an `AccessDeniedException`.
13. On the JVM, with HOME and MINIFORGE_HOME isolated:
    1. At be4450411, with `*warn-on-reflection*` on: the 224 test namespaces of dag-executor, gate, subprocess,
       pr-lifecycle, release-executor, phase, phase-software-factory and workflow, all loaded. 2493 tests, 11426
       passing, no failures or errors. The five reflection warnings in files this PR touches (`termination.clj` 107,
       `termination-guard-test` 52, 66 and 191, `subprocess.run-test` 83) predate it.
       `git-change-interrupt-integration-test` loads with none.
    2. At be4450411, the miniforge project's 6 gate and 12 dag-executor namespaces, as `bb test:integration` runs
       them: 115 tests, no failures.
    3. With main (215d7b05e) merged in and the signal-site test added: `termination-guard-test`'s 12 tests, with
       `*warn-on-reflection*` on, pass with no failures or errors: 56 assertions. Its three reflection warnings are the
       ones in item 1, moved to lines 59, 73 and 208.
    4. At 85219ff5a, `bb test:integration`'s projects, each run even when an earlier one fails:
       agent-environments 84 tests, data-foundry 3, job-service 35, miniforge 1149 and qualification 5, with no
       failures. miniforge-core fails `kernel-project-overrides-cli-identity` under the run's shared MINIFORGE_HOME. Its
       3 tests pass with a MINIFORGE_HOME named `.miniforge-core`, as its kernel test expects.
    5. A timing window that main's code also misses:
       `kubectl-boundary-test/test-an-overflow-is-reported-even-when-its-stop-outlasts-the-deadline`
       (agent-environments) failed in 3 of 10 whole-namespace runs on this branch, getting `kubectl-timeout` instead of
       `output-limit-exceeded`. It failed in none of 5 on main's base (c3705bc23). Those 5 alternated with 5 of this
       branch's, all passing, at a 1-minute load of 17 to 30 on 10 cores. The test gives a new stand-in script 1500 ms
       to pass a 4096-byte output limit. Timed from the call's start to the overflow, 25 calls per run:
       1. On the JVM, three runs per side at load 40 to 46: main's median was 561 to 688 ms, with a maximum of 807 ms.
          This branch's median was 540 to 588 ms, with a maximum of 731 ms.
       2. Under babashka, two runs per side at load 23 to 26: main went past 1500 ms once in 50 calls, at 1785 ms.
          This branch's maximum was 841 ms.
       3. With one stand-in reused, the median was 14 ms. The first exec of each new script takes about 0.5 s here.
       In that test, this PR's code (the pid guard in `signal-handles!`) runs only inside `stop-tree!`. That starts
       after the overflow is recorded, or after the deadline is checked. The test's timing is fixed in the next PR
       after this one.
    6. With main (3e6ab7553) merged in and the deadlines moved into `config/gate/timeouts.edn`, with
       `*warn-on-reflection*` on: the gate brick's 44 test namespaces, all loaded, 421 tests,
       1900 passing, no failures or errors, and no reflection warning in `git_change.clj`,
       `timeouts_config.clj` or their tests. The miniforge project's 10 gate namespaces, as
       `bb test:integration` runs them, `timeouts-config-load-integration-test` among them: 63 tests,
       no failures. The capsule read deadline's cap (Changes 2) came after this run. Under babashka,
       `timeouts-config-test` and the other tests of 14.5's mutants pass with it, and the commit hook ran the gate
       brick's tests on the JVM.
14. Mutation check under babashka, each mutant loaded over the real namespace and the test that should catch it run:
    all 70 killed.
    1. `:env` ignored (E1), added to the environment instead of replacing it (E2), with keys (E3) or values (E4) not
       converted, the environment cleared with no `:env` (E5), or not passed on by `run-bounded` (E6).
    2. An interrupted thread starting a command (G1); the host call (G2) or capsule call (G3) without the configured
       deadline; a result with no `:exit` read as exit 0 (G4), or a capsule call marked timed out read as output (G5);
       an executor's `InterruptedException` clearing the flag (G6); the index copy's (G7) or the export's (G8) removal
       not held off an interrupt; the host deadline at an hour (G9); `:execution/git-env` dropped (G10); the index
       copy's lock file left (G12); stale-references' `repo/git` back on `clojure.java.shell` (R1); the Kubernetes pod
       lookup's timeout left unmarked (K1), returned unmarked by `execute!` (K2), or every failed lookup marked timed
       out (K3); `task-base-test`'s stand-in giving no hook environment (T1), which its second assertion catches.
    3. Failing closed: a call that did not exit not noted (U1); the capture limit (U2), an interrupted thread (U3), a
       capsule call the executor timed out (U4), a capsule result that comes back with the flag set (U9), one the
       executor marks `:output-limit?` (U10) or an executor's `InterruptedException` (U5) not counted as one; the denial
       without `:check/unfinished` (U6); `failing-closed` giving the check's result whatever its calls did (U7), or
       reading the set before the check ran (U8); the lint (L1) or stale-references (F1) gate registered without it;
       stale-references' `repo/git` (F2), base resolution (F3) or read of a changed file (F4) unwatched; `watch-only`
       dropping the watch (W1), or keeping the whole context, so stale-references' git would run where the checkout is
       (W2).
    4. Cleanup: `cleanup!` watched as a read (W3), run under the read deadline (B1) or an hour (B5), logging nothing
       (B2) or every removal (B3), or naming the read deadline in its entry (B4); the export removed through `run`
       again (L2).
    5. The config: the git deadline (D1), the cleanup bound (D2) or the capsule read deadline (D3) made optional; the
       git or cleanup deadline taking 0 and negatives (D4, D5), anything (D6, D7) or a value past `Integer/MAX_VALUE`
       (D8, D9); the loaded file left unchecked (D10), or not read, with the deadlines fixed in code (D11); `run` under
       the cleanup key (D12) or a fixed 60 seconds (D13); the unfinished denial naming the cleanup bound (D14);
       `cleanup!` under a fixed 60 seconds (D15); the capsule read deadline taking a value past `Integer/MAX_VALUE`
       (D16), or 0 and negatives (D17).
    6. gh run with trace variables kept (H1), outside the worktree (H2), losing run-bounded's flag (H3), or back on
       `process/shell` (H4).
    7. `signalable?` taking every pid (S1), pid 1 (S2) or this JVM's pid (S3). These mutate only the predicate, and
       the one test they run calls only the predicate, so they send no signal.
15. In a Podman container with no network, on the JVM: `signal-handles!` without the guard (S4), killed by
    `test-a-signal-never-reaches-init-or-this-process`: the stubs for pid 1 and this JVM recorded TERM and KILL. The
    test passes on the code as written. Mutants of signal-sending code do not run on this host; with the test's stubs,
    this one would record its calls there too and signal nothing.
16. With main (ee8967a63) merged in: main's `gh-output-test` (#3392) stubbed `process/shell` around
    `github/graphql-query`, `github/reply-to-comment` and `github-conversation/link-fix-pr-to-comment`, which reach gh
    through `github/run-gh-command`; this PR runs it through `release/run-bounded`, so those cases now stub
    `release/run-bounded`, beside `process/shell` for `post-review!`, with every assertion as main wrote it. On the
    JVM, with HOME and MINIFORGE_HOME isolated: the 108 test namespaces of pr-lifecycle, gate and subprocess, with
    `kubernetes-execute-test` and `task-base-test`, all loaded, 1075 tests, 5386 passing, no failures or errors; the
    miniforge project's 11 gate namespaces, as `bb test:integration` runs them, 67 tests, no failures. With the
    `run-bounded` stub taken out of the GitHub-replies test (GM1) it fails 6 assertions, and with the failed-reply log
    test stubbing `process/shell` in its place (GM2) it fails 1.
17. The failed-read marks (Changes 4.4), from Copilot's review of 28a29e81fc:
    1. `git-failed-read-test` (brick): a check whose read did not finish keeps its unmarked error beside the
       unfinished one and drops its marked one; with only marked errors it gives the unfinished error alone;
       stale-references, as registered, gives the unfinished error alone for a reference found in such a run, and a
       check marked per run keeps its error unmarked when its reads finished. Lint marks the unlisted-changes error, an
       unreadable declaration's error but not an invalid one's, and a linter's error when the base export or the base
       listing returned nil, but not when both read.
    2. `unfinished-repair-integration-test` (project): beside a linter error a timed-out base export marked, the
       uncovered paths a completed read found leave no unfinished reason, and `phase.interface.gate/code-failures`
       names them for the repair; an unfinished listing whose only error is marked gives an unfinished reason, on
       which implement ends `:implement/check-unfinished`.
    3. Under babashka, 14 mutants, all killed: `checked` keeping marked errors (FR1, also by the project test) or
       dropping every error of the check (FR2, both tests); the unlisted-changes error (FR3) or an unreadable
       declaration's (FR4) not marked, or every declaration error marked (FR4b); a failed base export (FR5) or base
       listing (FR6) not marked, or a failed listing read as no file (FR7); `marked-per-run` marking nothing (FR8) or
       every run (FR9), stale-references registered without it (FR10), and `unfinished?` always false (FR11).
    4. On the JVM: the gate brick's test namespaces with `phase.interface.gate-test` and `unfinished-check-test`, 45
       namespaces, 429 tests, 1954 assertions passing, 0 failures. `git-failed-read-test` over 6 passes took 183 ms at
       most on the first and 38 ms at most after, so it stays in the brick. The miniforge project's gate namespaces,
       with `unfinished-repair-integration-test`: 68 tests, 265 assertions, 0 failures.
18. A finding on a file the base lacks (Changes 4.4), from Copilot's review of a478a5ccdc:
    1. `git-failed-read-test` (brick), `test-a-finding-on-a-file-the-base-lacks-is-not-marked`: with old.clj's base
       listing failed and new.clj absent from the base, findings on both give an unmarked error for new.clj and a
       marked one for old.clj; findings only on new.clj give one unmarked error, and only on old.clj one marked error;
       with every read done, findings on both give one unmarked error naming both files.
       `test-an-unfinished-check-keeps-only-what-completed-reads-found` adds the `:lint` gate through `checked` with
       old.clj's base listing timed out: the unfinished error and new.clj's lint error.
    2. Under babashka, 9 mutants, all killed: no split, run against each test (M1, M1b), a failed listing read as
       the base lacking the file (M2), the other lines dropped (M3) or left unmarked (M4), the new-file error given
       every line (M5), a split with every read done (M6), every line keyed to a file taken as on a new file (M7), and
       `lint.check` keeping one entry per linter (M8).
    3. On the JVM: the gate brick's 43 test namespaces, 424 tests, 1934 assertions passing, 0 failures, with no
       reflection warning in `gate.lint` or the test. `git-failed-read-test` over 6 passes took 60 ms at most on the
       first and 19 ms at most after, so it stays in the brick. The miniforge project's gate and dag-executor
       namespaces, as `bb test:integration` runs them, on a host with a load average over 100: 147 tests and 504
       assertions, with 2 failures in `environment-deadline-integration-test` (a sleep rounded up to whole seconds)
       and 1 error in `runtime-probe-deadline-integration-test` (a hung probe's pid file), tests this PR does not
       change. Those two namespaces again, alone in an exclusive reservation with a load average of 45: 25 tests, 81
       assertions, no failures.
19. A finding on a file the base holds while another file's base listing fails, from Copilot's review of bb07c3cc15:
    1. `git-failed-read-test` (brick),
       `test-a-finding-on-a-file-the-base-holds-stays-marked-while-another-listing-fails`: with held.clj in the base,
       failed.clj's base listing failed, and the base run over held.clj clean, a finding on held.clj gives one marked
       error. Through the `:lint` gate, with failed.clj's listing timed out, the result is the unfinished error
       alone, with no lint error to repair. The base run covers only the files whose listing succeeded, and a linter
       that reads its files together can report a finding on held.clj only with failed.clj in the run, so that
       finding is not taken as one the base lacks.
    2. Under babashka, 2 mutants, both killed: base-listed files counted as files the base lacks (N1), and a failed
       listing not counted as a failed read (N2).
    3. On the JVM: the gate brick's 43 test namespaces, 425 tests, 1936 assertions passing, 0 failures, 0 errors, with
       no reflection warning in `gate.lint` or the test. `git-failed-read-test` over 6 passes took 34 ms at most on the
       first and 1 ms at most after (the new case 3 ms, then 0 ms at best), so it stays in the brick.
20. The merge of main at 6910c7c586 (#3459, #3473, #3482), which conflicted in `lint/base.clj` and `lint/check.clj`:
    1. The resolution keeps this PR's `outcome`, which returns a vector of entries that `lint.check` concatenates.
       It takes main's `finding/run-error` with `finding/lint-kind`, `base-warning` with a message key and the whole
       run's lines, `base-noted` with a message key, `base-run`, the deleted paths, and the `:repository` branch,
       whose one entry `linter-entries` wraps in a vector.
    2. `git-failed-read-test`, `test-a-repository-linter-error-is-marked-when-the-base-was-not-compared`: through the
       `:lint` gate, a repository linter's error while one of two base listings timed out, or while the base export
       timed out, gives the unfinished error alone; with every listing and the export done, its error, unmarked.
       `test-lint-marks-the-errors-a-failed-read-made` now stubs `declaration/deleted-paths`, so no git runs.
    3. Under babashka, 7 mutants, all killed: a failed listing (RM1) or a failed export (RM2) not marking the
       repository error, the error always marked (RM3), the warning holding only the excused lines (MM1, by main's
       `test-findings-the-base-already-has-warn`), the base's findings not noted (MM2), the repository entry not
       wrapped (MM3) and deleted paths not given to a repository linter (MM4). The earlier mutants of 17 to 19, with
       M5, M8 and N2 rewritten to the merged text, are all killed again.
    4. On the JVM: the gate brick's 43 test namespaces, 436 tests, 1988 assertions passing, 2 failures, 0 errors, with
       no reflection warning in `gate.lint` or the test. The 2 failures and 0 errors are all in
       `test-a-formatter-is-given-no-path-text-cannot-name`, which writes a file named with byte 0xff; this host's file
       system refuses that name ("Illegal byte sequence"), and that test and the `:format` sources are main's,
       unchanged here. `git-failed-read-test` over 6 passes took 30 ms at most on the first and 1 ms at most after, so
       it stays in the brick. The miniforge project's gate namespaces, as `bb
       test:integration` runs them: 68 tests, 265 assertions, 0 failures, 0 errors.
21. A base read that did not finish (Changes 4.5), from Copilot's review of 276eb0e5fd:
    1. `git-failed-read-test` (brick), `test-a-base-read-that-does-not-finish-ends-the-base-search`: of two candidates,
       a first whose read times out gives no base, and the second is not read; a first that does not resolve gives
       the second's commit. Through the `:lint` gate, a task base whose read times out while an older base resolves
       and lacks the file a finding is on gives the unfinished error alone.
    2. Under babashka, 3 mutants, all killed: an unfinished read moving on to the next candidate (RB1, the code
       Copilot reviewed), every candidate that does not resolve ending the search (RB2), and the read's ending not
       noted in the watch (RB3). The gate brick's 43 namespaces: 437 tests, 1992 assertions passing, 2 failures and
       1 error. The failures are 20.4's 0xff case. The error is `git-change-test`'s
       `test-a-capsule-read-passes-on-an-interrupt-or-error-an-exec-carries`, which constructs a StackOverflowError,
       a constructor babashka's native image does not register; it passes on the JVM.
    3. On the JVM: the gate brick's 43 test namespaces, 437 tests, 1993 assertions passing, 2 failures, 0 errors, with
       no reflection warning in `gate.git-change`, `gate.lint` or the test. The 2 failures and 0 errors are all in
       `test-a-formatter-is-given-no-path-text-cannot-name`, 20.4's 0xff case. `git-failed-read-test` over 6 passes took
       35 ms at most on the first and 2 ms at most after, so it stays in the brick. The miniforge project's gate
       namespaces, as `bb test:integration` runs them: 68 tests, 265 assertions, 0 failures, 0 errors.
22. The format gate failing closed (Changes 4.6):
    1. `git-unfinished-gates-test` (brick), `test-format-denies-when-a-git-read-does-not-finish`: git that exits
       nonzero still gives the skip. A task base whose read times out while an older base resolves, the declaration's
       read timing out, and the changed files' listing timing out each deny with `:format-git-unfinished` alone,
       marked `:check/unfinished`.
    2. Under babashka, 3 mutants, all killed: the gate registered without `failing-closed` (FW1), and the
       unreadable-declaration (FW2) or unlisted-changes (FW3) denial left unmarked. The gate brick's 43 namespaces:
       438 tests, 1996 assertions passing, and the same 2 failures and 1 error as 21.2.
    3. On the JVM: the gate brick's 43 test namespaces, 438 tests, 1997 assertions passing, 2 failures, 0 errors, with
       no reflection warning in `gate.format`, `gate.format.check` or the test. The 2 failures and 0 errors are all in
       `test-a-formatter-is-given-no-path-text-cannot-name`, 20.4's 0xff case. `git-unfinished-gates-test` over 6 passes
       took 20 ms at most on the first and 1 ms at most after, so it stays in the brick. The miniforge project's gate
       namespaces, as `bb test:integration` runs them: 68 tests, 265 assertions, 0 failures, 0 errors.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 1567/600 reportable lines, 603 source and 964 test; each part below closes a
defect this PR's deadline opens, so landing the deadline without it would put that defect on main.

1. The deadline, 611 lines: the gates' git and pr-lifecycle's gh under run-bounded, the two deadlines in
   `config/gate/timeouts.edn` with their reload test and one bound for all three (Changes 2), `:env`, and the tree
   kill's pid guard, with the test of its signal site that Copilot asked for (17).
2. Failing closed, 273 (Changes 4). A read stopped at the deadline reads as nil, and lint and :stale-references
   skipped on that, so a repository that makes git slow would get a change past them.
3. An executor's interrupt and output limit, 31 (Changes 3.3). The same skip in a governed run, where the executor
   returns those as results rather than throwing.
4. The Kubernetes pod lookup's mark, 56: 14 source and 42 test (Changes 8). The gates now pass a deadline, and it
   reaches the lookup, which had none in a gate call before. A lookup that ran out read as a nonzero exit, the same
   skip.
5. The export's removal under its own bound, 173: 41 source and 132 test (Changes 5). This PR put that removal under
   the watch and the read deadline, so a slow removal turned lint's findings into an unfinished denial. It now runs
   outside the watch, under `:gate/cleanup-timeout-ms`, and a failure is logged.
6. Review fixes to this PR's own tests, 33: renames to testing/standards' `test-<behavior>` names with given → outcome
   testing forms (17, 16b3f64ec), `git-fixtures`' type hints (4), the shared gate-test fixtures and the capsule stdout
   read's name (4), and the `exited` factory with four more renames (8).
7. The main merge, 6 (Testing Plan 16): `gh_output_test`'s stubs moved to `release/run-bounded`, the seam this PR puts
   `run-gh-command` on, so main's tests of it stub the call it makes.
8. The failed-read marks, 155: 55 source and 100 test (Changes 4.4). An unfinished denial dropped the errors
   that completed reads found, such as lint's uncovered paths, so implement ended unfinished where it should have
   asked for their repair.
9. Findings on a file the base lacks, 59: 24 source and 35 test (Changes 4.4). When another file's base read failed,
   the linter's whole error was marked and `checked` dropped its findings on new files, which no base run could
   excuse.
10. The held-file case, 21 test lines (Testing Plan 19): a finding on a file the base holds stays marked while another
    file's base listing fails.
11. The merge of main, 48: 24 source and 24 test (Testing Plan 20). Main's new `repository-outcome` did not mark an
    error made while a listing or the export failed, so under this PR's unfinished denial `checked` kept it and asked
    for a repair the base may share. The rest is the resolution against main's changed signatures.
12. The base search's stop, 56: 31 source and 25 test (Testing Plan 21). When the task base's read did not finish,
    an older base took its place, and lint kept a finding on a file only the older base lacks and asked for its
    repair.
13. The format gate failing closed, 45: 20 source and 25 test (Changes 4.6, Testing Plan 22). With 12, a task base
    whose read did not finish gives no base, and `:format` skipped on that, which passes.

## Standards Review

Rule 211: `github/run-gh-command` keeps its plain `try`. The switch is not "essentially free" here: a `try+` `catch
Exception` stops catching an ex-info, and the `catch Object` form also catches Errors, so it would need
`fatal-cause`/`propagate!` to stay equivalent.

## Deployment Plan

No migration. `config/gate/timeouts.edn` now also ships the gates' 60-second deadline, `:gate/git-timeout-ms`; a file
without it, or with a value that is not a whole number of milliseconds from 1 to `Integer/MAX_VALUE`, stops startup. A
consuming application that puts its own `config/gate/timeouts.edn` ahead of the gate's on the classpath must add this
key and `:gate/cleanup-timeout-ms` to it. `:gate/capsule-read-timeout-ms` past `Integer/MAX_VALUE` now stops startup
too. In a governed run that deadline replaces the executor's 5-minute default for the gates' git, so a repository whose
`git add -A` takes longer needs a larger `:gate/git-timeout-ms`. A gh call that runs past
`:release-executor/default-timeout-ms` (5 minutes, set in `config/release-executor/timeouts.edn`) now fails with
`:timed-out?` instead of waiting. Lint, :stale-references and :format now deny when a git read ends without exiting;
when every error of every failed gate is such a one, implement ends with `:implement/check-unfinished` and verify gets
its one infrastructure retry (PR #3356), so a repository that keeps hitting the deadline needs a larger
`:gate/git-timeout-ms` (Known Limits 13).

The same file ships `:gate/cleanup-timeout-ms`, 60 seconds, the bound on the lint gate's removal of its base export. A
removal that does not succeed is logged at warn as `:gate/cleanup-failed` and leaves the verdict as it is.

On Kubernetes, a governed run's gate git had no deadline before this PR (`kubernetes-exec/no-deadline-host-ms`, a
week); it now has 60 seconds, the pod lookup included. A pod lookup that runs out of a call's time is now marked
`:timed-out?` (Changes 8). A capsule linter run that ends that way gives `:lint/timed-out` in place of
`:lint/not-started`, still a denial marked unfinished, and is retried like any timed-out linter run, at most `:max-runs`
times its `:timeout-ms` (15 minutes by default). A capsule test run in verify that ends that way gives the terminal
`:verify/timeout` verdict in place of a failure that goes back to implement.

## Security Considerations

A FIFO as the repository's config, index or an object file can no longer hold a gate that reads git through
`git-change/run` or stale-references' `repo/git`: each call ends at its deadline, and the process and the descendants it
has then are killed (Known Limits 2). :no-secrets and :syntax then fail and the policy-pack gates judge the whole file,
as when git could not read the repository. Lint, :stale-references and :format deny (Changes 4): a repository that makes
git slow, or output past the capture limit, does not get a change past them. Before, the FIFO held the gate with no end.
The skip they still give when git exits nonzero predates this PR (Known Limits 9). The guard keeps a stop from
signalling pid 1 or this JVM whatever a later caller or listing gives it. gh no longer inherits `GIT_DIR` or similar
variables that would point its git at another repository, nor git's trace variables, which can write a credential to a
log. The threat boundary is PR 4c's, as in PR 4i.

## Known Limits

1. Each git call has its own deadline, and a gate makes several, so a FIFO config can hold a gate for several minutes
   before it fails. Each gh call has its own 5-minute deadline too, and a readback that pages
   (`unresolved-review-threads`) makes several calls.
2. A call killed at its deadline or on an interrupt gets SIGTERM, then SIGKILL. The lint gate's export script prints
   its directory only at the end, so an export killed part way leaves its temp directory behind. A removal of the
   export stopped at `:gate/cleanup-timeout-ms` leaves it behind too, logged as `:gate/cleanup-failed`.
3. Output past the capture limit (64 MiB as shipped) reads as nil, so a file or blob that large is one the gates cannot
   read. Lint, :stale-references and :format deny (Changes 4). :no-secrets gives `:worktree-uninspectable`, and so does
   the persist scan (`gate/outgoing-secrets`), which then commits the work but does not push it. The deadline and an
   interrupted thread give the persist scan the same result. The worktree executor cuts its output short without marking
   it, but governed runs refuse that executor (Changes 3.3), so the gates never get one.
4. In a governed run, the executor enforces the gates' deadline; this PR passes it and reads the executor's
   `:timed-out?` mark. The OCI and Kubernetes executors set it through `environment-deadline/mark-timed-out`, the
   worktree executor through `drain/timed-out-result`, and the Kubernetes pod lookup through
   `kubernetes/marked-lookup` (Changes 8).
5. On the host, `lint.command/run-linter` already ran linters through `run-bounded`, which starts a command even on an
   interrupted thread and then stops it at once. That is unchanged.
6. The gh deadline is release-executor's `:release-executor/default-timeout-ms` in
   `config/release-executor/timeouts.edn` (300000, from #3383), shared with release-executor's other remote-facing git
   and gh calls. It is not a gh-only setting, so a longer gh deadline lengthens those calls too.
7. The other gh and git runners in pr-lifecycle still have no deadline, and an interrupt there is still lost. Through
   `process/shell`: `github/run-gh-with-stdin` (`post-review!`), `github/git-head-sha`, `ci-checks/run-gh-command`
   (used by `pr-reviews`), `merge/run-gh-command`, `review-scheduler`'s `run-gh` and `git-sh`, `pr-poller`'s `run-gh`,
   `conflict-resolution.git`'s `run-cmd` and `policy-eval.git`'s `git-sh`. Through `process/sh`: `responder-fix`'s
   `fetch-pr-diff` (`gh pr diff`). Through an untimed deref of `process/process`: `monitor-worklist`'s
   `fetch-pr-state` (`gh pr view`). `resume-dispatcher`'s webhook call runs
   curl with its own `--max-time`, and an interrupt there is lost too.
8. `signalable?` checks the pid only. Against a pid reused by another process, the JDK's check of a handle's start
   time before it signals still applies. release-executor's shell has its own private `signalable?` with the same
   rule; sharing one would add a dependency release-executor does not have.
9. When git exits nonzero or cannot start, lint and :stale-references still skip, as before this PR: lint with
   `:lint/no-base` or `:lint/no-listing`, stale-references with `:stale-references/git-unavailable` when its first
   call fails, and with no warning when a later `git show` or `git grep` fails. In a governed run, a capsule that is
   gone gives the runtime CLI's nonzero exit, which reads the same way. The next PR, off main once this one merges,
   makes them deny then too, the same way.
10. `precommit-discipline`'s `exec-git` still runs `clojure.java.shell/sh` with no deadline. It is a policy gate that
    the implement phase does not run by default.
11. A gh still running when the JVM shuts down is no longer killed with it (Changes 6.6). run-bounded's kill covers a
    deadline and an interrupt, not JVM exit.
12. On the host, each git call now goes through run-bounded's capture loop, which pauses `capture/poll-ms` (10 ms) when
    no output is ready. Under babashka, 50 `git rev-parse HEAD` calls averaged 24 ms each through
    `clojure.java.shell` and 33 ms through run-bounded, on a machine also running other JVM jobs. A gate that reads a
    change of many files makes several calls per file, so it takes longer by that much per call.
13. A repository where one git read takes longer than the deadline, such as a `git grep` over a very large tree, now
    fails lint or :stale-references with `:check/unfinished` on every run; before, the gate waited for the answer.
    :syntax and :no-secrets fail on every run then too (`:worktree-uninspectable` or `:file-unreadable`), and their
    errors carry no `:check/unfinished`, so the implement phase asks the implementer to fix them.
    `:gate/git-timeout-ms` sets the deadline for every gate.
14. stale-references' `repo/git` builds a plain `git -C <dir>` argv, as before this PR, without `git-argv`'s defaults
    (`--no-replace-objects`, `core.hooksPath=/dev/null`, `core.fsmonitor=false`, `protocol.ext.allow=never`), and
    with this process's environment. Under the threat boundary, a repository config can start an fsmonitor daemon
    that detaches from the call, so the kill at the deadline does not reach it, and a `refs/replace` entry can change
    the content `git show` gives the gate. Giving it `git-argv`'s defaults is separate work.
15. Kubernetes `exec-argv` makes the same pod lookup as `execute!` and still returns `:pod-timeout` without
    `:timed-out?`. Its only caller, the llm interface's `stream-exec-fn`, takes its deadline from the llm caller, and no
    path in this PR reaches it. Marking it is the next follow-up. A lookup cut off at the output limit gives
    `:pod-not-found` in both, with no `:output-limit?`; the gates, which call `execute!`, read it as a nonzero exit; a
    pod name never comes near that limit.
16. Each of a linter's retries (`run-linter`'s `until-in-time`) gets a fresh window of the linter's `:timeout-ms`, as
    before this PR, so a pod lookup that runs out is retried for up to `max-runs × timeout-ms`. A budget shared across
    the retries belongs with the run-deadline series (#3328, #3338, #3339). Once a run deadline exists, the gates
    should take the time left from it.
17. `foundations/config-as-data` (dewey 007) pairs each EDN value with a named fallback in code. The gates' deadlines
    have none, as main's `timeouts-config` already had none for the capsule read deadline: each value is set in one
    place, `config/gate/timeouts.edn`. A file without a key fails at load instead, and the error's data names the
    missing key, as the rule's validation section asks.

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

- [x] The new tests pass; the signal-sending mutant ran in a container, not on this host.
- [x] Stratum lint, clj-kondo and the commit budget pass; the PR budget is over 600, with the override in Size
- [ ] Copilot review comments answered
