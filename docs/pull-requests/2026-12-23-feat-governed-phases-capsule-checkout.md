<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-software-factory): a governed run's verify and review read the capsule's checkout

## Overview

A step of the governed-mode fix (N11 §6.1), stacked on #3265 (`feat/capsule-client-wiring`). With #3265 a
governed run's agent CLI edits the capsule's checkout (`:execution/capsule-workdir`), nothing copies it back to
the host worktree (`:execution/worktree-path`), and the guard (`governed-host-reads`) lets a governed run run
only plan and done.

This PR:

1. Makes verify, review, release and the policy-pack gates (`:policy-verify`, `:policy-review`) read implement's
   files from the capsule's checkout through the run's executor, not from the host worktree, which holds the
   base.
2. Fails closed: when a recorded file cannot be read from the capsule, review does not run the reviewer, release
   builds no release, and the policy-pack gates fail. The host readers leave such a file out, so the phase would
   judge or release part of the change. A governed review with no recorded files and none carried refuses too.
3. Confines these capsule reads to the checkout: an absolute path, a `..` segment or a line break runs nothing,
   and a path whose `realpath` in the capsule leaves the checkout, or names something other than a regular
   file, is not read.
4. Lets a governed run run verify and review, and the gates traced as reading only the artifact or the capsule.

A governed run still stops at implement, which stays refused, as explore does: their host reads move in the
next PR. Every shipped workflow runs implement before verify and review, so none of them gets a governed run that
far until that PR merges; a workflow that runs review with no implement before it does. Release stays refused
too (Known Limits 1). A local run is unchanged.

## Motivation

The Known Limits 10 of #3265 lists the phases and gates that read the host worktree in a governed run. This PR
fixes its items 3, 4, 5 and 6 (review, verify, release, the policy-pack gates) and lifts the guard for the
phases and gates whose reads are now traced to the capsule or the artifact.

## Changes in Detail

1. The capsule read, in `gate/git-change`; the gate interface exposes `capsule-file-text`, so the phases and the
   gates share one reader:
   1. `checkout-relative-path?`: a non-blank string, not absolute, with no `..` segment and no line break.
   2. `checkout-file-cat`: the sh script below, run as `sh -c SCRIPT sh PATH`. It prints the file only when it
      resolves, links followed, to a regular file under the working directory. `./` keeps a name that starts
      with `-` from being read as an option; busybox `realpath` (alpine) takes no `--`. `$(...)` drops trailing
      line breaks, which would cut a resolved name that ends in one down to another file's, a link out or a
      regular sibling. The `x` sentinel keeps them, `${f%?x}` drops only `realpath`'s own, and a resolved path
      with a line break left exits 4. `test -f` keeps a FIFO from being opened.

      ```sh
      root=$(realpath .) && f=$(realpath "./$1" && printf x) && f=${f%?x} &&
        case "$f" in *"<line break>"*) exit 4 ;; "$root"/*) test -f "$f" && exec cat "$f" ;; *) exit 3 ;; esac
      ```

   3. `capsule-file-text`: runs the script through `:execution/execute-fn` in `:execution/capsule-workdir`
      (the executor's default when absent), with a deadline (`capsule-read-timeout-ms`, 60 s), and returns stdout
      only on `:ok?` and exit 0. Nil, with nothing run, for a path that is not `checkout-relative-path?`; nil on
      an executor error, a timeout or a throw, a thrown `ex-info` included. An interrupt sets the thread's flag
      again, and an `Error` is rethrown. It does not go through `git-change/run`, which catches only
      `Exception`, swallows an interrupt, and takes an exit code of 0 without `:ok?` as success.
2. New `phase-software-factory/capsule-checkout`:
   1. `capsule-target`, moved from `release-state` and now public: the capsule as
      `{:execute-fn :executor :env-id :workdir}` for a governed run with an executor, else nil. The workdir is
      `:execution/capsule-workdir`, else the worktree path.
   2. `read-file`: `gate/capsule-file-text` with the capsule target's executor and workdir.
   3. `rehydrate-files`: the `:code/files` entries for implement's recorded paths, each with its action
      (default `:modify`), a deletion with empty content. When any other path cannot be read, an `:unavailable`
      anomaly naming them under `:paths`, and no entries.
3. Review (`review-task`):
   1. `rehydrate-from-paths` reads the recorded paths from the capsule in a governed run, with or without a
      host worktree path, and returns the anomaly when one cannot be read.
   2. `resolve-implement-artifact` passes the anomaly on. A governed run does not fall back to a snapshot of
      the host worktree (`collect-worktree-files`, `collect-written-files`); content implement carried is still
      used, but only when it is not empty (`carries-files?`). With neither recorded paths nor carried files it
      returns a `:not-found` anomaly.
   3. `build-review-task` returns the anomaly as `:refusal`, and `enter-review` then stores
      `(response/failure message {:data ...})` without invoking the reviewer. `leave-review` reads that as the
      terminal `:review/reviewer-failed` verdict, with no redirect.
4. Release: `release-state/rehydrate-committed-files` reads the recorded paths from the capsule in a governed
   run and returns the anomaly when one cannot be read. `release-worktree/release-files-result` passes it on
   unchanged as committed data (a non-empty map), and `release-files!`, the existing wrapper that raises
   zero-files, raises it.
5. Verify: the capsule test command runs in `:execution/capsule-workdir`, not the host worktree path, which the
   capsule does not have.
6. Policy-pack gates:
   1. `policy-pack.worktree/code-file-entry` takes the context. With `:execution/execute-fn` it reads the file
      with `git-change/capsule-file-text` in the capsule's checkout; otherwise it reads the host worktree as
      before.
   2. `policy-pack.artifact/rehydrate-code-files` returns an `:unavailable` anomaly when a governed run's
      recorded file has no content, and `policy-artifact` rehydrates when the context has a host worktree or an
      executor.
   3. `check-policy-pack-for-phase` fails with a `:capsule-read-failed` error on that anomaly.
7. The guard (`governed-host-reads`):
   1. `capsule-safe-phases` adds `:verify` and `:review`, each with its trace.
   2. `capsule-safe-gates` adds `:policy-verify`, `:policy-review`, `:tests-pass` and its alias `:test`,
      `:coverage`, `:review-approved`, `:quality-check`, `:release-ready` and `:policy-pack`. Each reads only the
      phase's artifact or result, or the capsule; the docstring says what each reads.
   3. `governed-guard-registry-test` moves them from its refused lists. Its
      `each-allowed-phase-runs-with-its-own-default-gates-test` now covers verify's default gates
      (`:lint :tests-pass :policy-verify`) and review's (`:review-approved :quality-check :policy-review`).
8. Messages: `:capsule/unreadable-files` and `:capsule/no-recorded-files` (phase), and
   `:policy-pack/capsule-unreadable` (gate).

## Behavior Changes

Each applies to a governed run only.

1. The guard allows verify, review and the gates in Changes 7.2, which #3265 refused. A governed run of a
   shipped workflow still stops at implement before them (Overview).
2. Verify runs its test command in the capsule's checkout. Review, release and the policy-pack gates see the
   agent's edits and new files, not the host's base.
3. A recorded file the capsule cannot read, or that resolves outside the checkout, stops the phase: review ends
   with `:review/reviewer-failed`, release raises the anomaly, and a policy-pack gate fails. The host readers
   leave such a file out. A link inside the checkout is followed, as the host reader `agent/rehydrate-files`
   follows one. A refused review still emits the reviewer's agent-started and agent-completed events, the
   latter with the failure.
4. When implement recorded no paths and carried no files, review refuses (`:review/reviewer-failed`) instead of
   taking a snapshot of the host worktree, which holds the base.

## Known Limits

1. Release stays refused. It reads implement's files from the capsule now, but it resolves a GitHub token on
   this host (`release-publish`: the context, `MINIFORGE_GIT_TOKEN`, `GH_TOKEN`, else `gh auth token`) and
   passes it as `GH_TOKEN` to the push and `gh pr create` it runs in the capsule. Whether a host credential
   enters the capsule is the open design question of #3265 Known Limits 12.
2. Verify and review read operator configuration on this host, as a local run does: the policy packs and repo
   config under the process's working directory (`.miniforge/packs`, `.miniforge/config.edn`), `~/.miniforge`,
   the knowledge store and the Codex pin. None of it is the task's checkout.
3. A governed verify runs `bb test` unless the spec names a test command (`run-tests-in-capsule!`). Only the
   `:clojure` task image has `bb` (#3265 Known Limits 1).
4. A process the agent left running (#3265 Known Limits 7) can swap a link between `realpath` and `cat`, or a
   file for a FIFO between `test -f` and `cat`; the deadline bounds the second. The `:syntax` gate (#3265)
   still reads with `git-change/file-text` through `git-change/run`, which follows a link anywhere in the
   capsule, the read-only session mount of host files included, and has no deadline.
5. When `:execution/capsule-workdir` is unset (a capsule the caller supplied, not one the runner acquired), the
   phases' reads (`capsule-target`) use the worktree path inside the capsule, the run's LLM client uses it or
   the default workdir (`runner-preparation/capsule`), and the gates' reads and `git-change/run` use the
   executor's default workdir, so one run can read two directories.
6. A policy-pack gate that fails on an unreadable file fails its phase as any gate failure does. The phase's
   redirect goes to implement, which a governed run refuses, so the run ends.
7. A governed review needs implement's recorded paths or carried files. An implement that reports the task
   already done with neither makes the review refuse, where a host review takes a snapshot of the worktree.
   The policy-pack gates with neither judge the phase's own output, as on the host.
8. Until #3267 merges, a governed reviewer whose system prompt passes 128 KiB fails to start: a capsule call
   keeps the prompt in argv (#3265 Known Limits 11).
9. Not validated on a real runtime: no shipped workflow's governed run reaches verify or review yet
   (Overview), and the tests run the capsule as a local shell in a temporary directory. Only
   `checkout-file-cat` was run in the images (Measured).

## Testing Plan

### New and changed tests

1. `phase-software-factory.capsule-checkout-test`, with a host worktree holding `src/a.clj` "base" and a capsule
   checkout holding `src/a.clj` "edited", `src/new.clj` "created", a link into the checkout and a link to the
   host worktree (a local shell in each):
   1. `capsule-target` is nil without governed mode, an execute function, an executor or an environment id; its
      workdir is the capsule's checkout, else the host path when the runner set the key nil.
   2. `rehydrate-files` reads the capsule's content and keeps each action; a deletion is empty; a name with a space, `$`
      and `'`, a name starting with `-`, and a link inside the checkout are read. A missing file, a directory, the link
      out of the checkout, and two links whose target's name ends in a line break, one cut short to a link out and one
      to a regular sibling, each give the anomaly naming that path. A FIFO with a writer waiting is not opened. An
      absolute path, a `..` path, a path with a line break, a blank path, nil and a keyword give the anomaly and run
      nothing. An executor error, an exit 0 without `:ok?`, a throw and an interrupt read nothing, the interrupt leaves
      the thread's flag set, and an `AssertionError` is rethrown. A read runs in the capsule's checkout with a positive
      `:timeout-ms`.
   3. A governed release carries the capsule's files, a host run of the same context the host's, and a recorded
      file the capsule lacks raises the anomaly with its path.
   4. A governed review rehydrates from the capsule, with or without a host worktree path; with no recorded
      paths it reads nothing from the host (the host collectors throw if called), uses files implement carried,
      and refuses with `:not-found` when there are none or the carried `:code/files` is empty; a recorded file it
      cannot read gives the anomaly.
   5. `enter-review` with a recorded file the capsule lacks stores a failure naming the file and never invokes
      the reviewer. That `leave-review` then ends the run with `:review/reviewer-failed` is traced
      (`review-convergence/reviewer-failed?`), not tested here.
   6. A governed verify runs its test command with the capsule's checkout as workdir.
2. `gate.policy-pack-test/governed-path-only-artifact-is-read-from-the-capsule-test`: a forbidden edit only in
   the capsule is found, with and without a host worktree in the context; a clean capsule file is judged clean
   while the host's base would fail; a path that leaves the checkout, an absolute or `..` path naming a capsule
   file (`/src/core.clj`, `src/../src/core.clj`), a capsule link to the host's file, or a file the capsule lacks,
   fails the gate with `:capsule-read-failed`.
3. `workflow.governed-host-reads-test`: verify and review leave the refused examples; the refused phase that
   ends a run without a redirect is now implement.
4. `release-committed-work-test`'s `failing-diff` stub runs a command that is not git with `sh -c` in its
   workdir, as a capsule does, so `recorded-files-carry-the-release-when-the-scan-fails-test` reads its recorded
   file from the capsule's checkout. The stub failed every command but `rev-parse`, so a governed release could
   not read the file and raised; CI caught it. Its other git answers are unchanged.

### Measured

`checkout-file-cat` in `podman run --rm --network=none` on `alpine` (`sha256:e7a1a92a5bfe…`), `task-runner`
(`sha256:5fd897525cb6…`) and `task-runner-clojure` (`sha256:b0f682679b6e…`), the same in all three: a file and a
link inside the checkout print it (exit 0), a link to `/etc/hostname` exits 3, a directory, a missing file and a
FIFO exit 1, the two links to names ending in a line break exit 4, and a file named `-n` prints it.

### Counts

Items 1, 2 and 4 ran under babashka, item 3 on the JVM; CI runs the bricks on the JVM.

1. The namespaces the changes touch (`capsule-checkout-test`, `review-artifact-resolution-test`,
   `review-reviewer-failure-test`, `verify-test`, `policy-pack-test`, `governed-host-reads-test`): 71 tests, 273
   assertions, 0 failures.
2. 33 mutants, each run against those namespaces; all killed:
   1. `checkout-file-cat` accepting any resolved path, not resolving links, without the sentinel, without the
      line-break check, or without `test -f`.
   2. `checkout-relative-path?` taking `..`, a line break, an absolute path, or a non-string.
   3. `capsule-file-text` swallowing an `Error`, losing the interrupt flag, without a deadline, without its path
      check, or ignoring `:ok?`; `read-file` dropping the workdir.
   4. `rehydrate-files` returning the readable part.
   5. Review dropping the anomaly, needing a host worktree path, collecting the host worktree, accepting no
      files or an empty carried `:code/files` at any of its four sites, not returning `:refusal`, or invoking
      the reviewer on one.
   6. Release building from the readable part.
   7. The policy-pack read accepting a missing file, following a link out (`git-change/file-text`), or the gate
      passing on the anomaly.
   8. Verify using the host worktree path.
   9. The guard allowing implement or `:format`.
3. On the JVM, those namespaces plus `governed-guard-registry-test`, `release-test`, `release-file-scan-test`,
   `release-resume-base-test`, `git-change-test` and the gate's `interface-test`: 165 tests, 600 assertions, 0
   failures.
4. The gate, phase-software-factory and workflow bricks under babashka fail the same tests as #3265's head.
   That comparison missed the stale stub in New and changed tests 4: the test failed on both sides under
   babashka for an unrelated reason, so on the JVM it failed only here.
5. After the stub fix and the merge of #3265 (with main), on the JVM: every `release*-test` of
   phase-software-factory, `capsule-checkout-test` and every gate test namespace, 38 namespaces: 459 tests,
   1991 assertions, 0 failures.

## Size

`bb pr-budget`: 598/600, against #3265's head.

## Deployment Plan

No config change. Governed mode is opt-in (`--execution-mode governed`); a local run is unchanged.

## Related Issues/PRs

1. #3265: runs a governed run's agent CLI in its capsule; this fixes items 3–6 of its Known Limits 10.
2. #3267: a capsule call's system prompt goes in a session file in the capsule.
3. Next: explore and implement read only the capsule (explore's `:files-in-scope` confined there), and the
   stale-references gate runs its git there; then the guard allows them.

## Checklist

1. [x] Each capsule read goes through the executor's own execute function; no branch on runtime kind.
2. [x] A recorded file the capsule cannot read stops the phase or fails the gate.
3. [x] Tests ship with the code; each new check has a mutant, and all are killed (Counts 2).
4. [x] Every phase and gate the guard now allows has its trace in `governed-host-reads`.
