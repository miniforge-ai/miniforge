<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): fix gates read the PR worktree, and a session that moves HEAD is refused

## Overview

PR 3 of 18 that replace PR #2263. Based on main, which has PR 2b (#2842) squash-merged as 54d327391. The fix loop now
runs the gate component's `:syntax` and `:no-secrets` gates on each fix once it is applied, in the fix worktree and with
an explicit git environment, and takes a refused fix back. It pins the base to the PR branch's tip on origin when it
starts, and refuses a fix whose session moved HEAD or the PR branch. This tightens the fix loop main already runs
through the workflow controller. The commit is still pushed by branch name, as on main; PR 4 (`fix/pr-fix-push-by-id`)
checks the commit and pushes it by its id. The `git ls-remote` that reads origin's tip runs before anything checks the
checkout's git configuration, so until PR 8 (`fix/pr-fix-config-approval`) lands it runs the configured ssh command
(`core.sshCommand`) first: the same exposure main's push already has. This PR's pre-push review found defects in its own
code; they are fixed here (changes 6 and 7; Testing Plan 3, 6 to 9, 12 and 13; Known Limits), which takes the PR past
the 600-line budget, as the override line in the PR body says.

## Motivation

The fix loop's gates did not read an implementer's fix: the inner loop's built-in gates read only
`:artifact/content`, which such a fix does not carry. The push sent the PR branch, while nothing checked the
commits a session made. An agent that committed a credential and removed it in a second commit left a clean tree,
and the push carried the credential in its history. And the gates ran git with this process's environment, so an
inherited `GIT_DIR` or `GIT_WORK_TREE` pointed them at another checkout than the one the fix is committed in.
These are PR #2263's review threads 4882479095 and 4882479173. This PR's own review found that the gates could
be narrowed to one file, and could read a stale file instead of the fix (threads 4893739051 and 4893739158).

## Changes in Detail

1. A fix passes the gate component's `:syntax` and `:no-secrets` gates before it is committed (`fix-loop/check-fix`).
   The fix is applied first and the gates read the tree the commit is made from. They read the checkout, so gating
   before the apply read what an earlier refused attempt's session had left on disk instead of this attempt's file, and
   refused a valid repair (review thread 4893739158). A fix a gate refuses, or whose writes fail part way, is taken back
   (`fix-file-bytes`, `take-back-fix!`): a regular file it created is deleted first, then a file it rewrote or deleted
   gets its old bytes and permissions, and its directory if the fix deleted that. The take-back runs in a `finally`, so
   a gate that throws an Error, such as a reader's stack overflow, is taken back too. A path resolves as the apply's
   write would (`safe-worktree-path`) or, failing that, its delete (`safe-worktree-entry-path`): the delete's resolver
   takes a name like `x\..` the write's refuses, and the write's takes a trailing `/.` the delete's refuses. The apply
   writes only regular files, and a path with a link on it refuses the whole fix before any write, so there is no link
   to take back. A refused fix is put back as the session left it, not as it was before the session: a file the session
   wrote itself stays written, uncommitted (Known Limits). The gates see only the artifact's `:code/files`, the part
   that is committed: a submitted `:artifact/path` made the syntax gate check that one file and skip the checkout
   (review thread 4893739051). Both read the content of each `:code/files` entry and, given the worktree path, the
   worktree's changes, where the agent wrote its files, measured from the base change 5 pins, where HEAD and the PR
   branch must be before the session (changes 2 and 3). The inner loop's built-in gates read only `:artifact/content`,
   which an implementer's fix does not carry, so a file holding a credential reached commit and push unread. A failed
   gate fails the attempt as `:fix-rejected`, logged with each error's file and line; the fix is taken back, and nothing
   is committed or pushed. The loop's lint gate only warns, so it is not added. The workflow's own callers of the inner
   loop are unchanged: the workflow runs `gate/outgoing-secrets` before it commits or pushes a phase's work.
2. The fix gates read the fix worktree, from the base. `check-fix` gives the gates `:execution/git-env`, the
   `release/local-git-env` that `run-fix-loop` reads once and also uses for the HEAD checks of change 3. The gate
   component's `git-change/run` passes it to `sh` as the whole environment of each host git call. The gates used to
   inherit this process's environment, so a `GIT_DIR` or `GIT_WORK_TREE` there made them read another checkout, where a
   credential already committed at the same path reads as unchanged, while the commit and push used the fix worktree.
   The gates measure from the base change 5 pins (`:execution/task-base-refs`), so a commit made after change 3's check
   is still read. The artifact's own `:code/base-refs` are not passed (change 1): the implementer keeps the keys of a
   role-file submission, so an agent could name a commit that already holds its credential as the base.
3. A fix session must leave HEAD (its commit and the ref it names) and the PR branch where they were
   (`fix-head/state`, read before and after each session). The push sent the PR branch, while the gates read only
   the changes from the commit the session started on. An agent that committed a credential and removed it in a
   second commit left a clean tree; the gates passed it, and the push carried the credential in its history. Now
   a moved HEAD or branch refuses the fix as `:fix-head-moved`, naming the commits the session added, with no
   further attempt on top of them; nothing is committed or pushed, and the commits stay for the operator. When
   git cannot read HEAD, no session starts (`:fix-head-unreadable`). The fix loop refuses rather than scanning
   the session's commits: the implementer returns file changes, from the worktree or its role file, and
   `commit-fix` makes the only commit the loop needs, so nothing in the fix path uses an agent commit.
4. Every git command the gates run disables hooks and the fsmonitor and refuses the `ext::` transport
   (`git-change/git-argv` adds `-c core.hooksPath=/dev/null -c core.fsmonitor=false -c protocol.ext.allow=never`). The
   secret gate's `git add -A` snapshot ran the checkout's `post-index-change` hook, in the monitor's environment, before
   the fix was judged, and `git add` and `git status` run an fsmonitor hook the config names. The gates ask no remote,
   except that in a partial clone git fetches an object it lacks from the promisor remote; the ext option keeps that
   fetch, or a later call, from running a remote's command.
5. Every attempt measures from one base, pinned when the fix loop starts: the PR branch's tip on origin
   (`fix-head/remote-tip`, `git ls-remote` through `release/remote-branch-sha!`, now on the release-executor interface).
   Reading HEAD afresh each attempt would let a commit that a failed commit step left behind become the next attempt's
   base: its content never gated, and the next push sending it. Now HEAD and the PR branch must be at the base before
   every attempt, the first included, or the loop stops as `:fix-head-moved`, naming the commits they hold beyond it;
   nothing is reset. When origin cannot be asked, or has no such branch, no session starts (`:fix-head-unreadable`).
   After a failed push, a next attempt stops the same way, since HEAD holds the unpushed commit.
6. Origin's tip is read by its exact ref (`release/remote-branch-sha!`, through `ls-remote-sha`). It took the first line
   `git ls-remote` printed, and ls-remote matches a ref by its tail: a branch named `a/refs/heads/<branch>` on origin,
   which sorts first, was read as the tip, so anyone who could push a branch there could make every fix refuse. The
   host-mode release's push probe (`core/step-push`), its other caller, reads the exact ref too. The governed release
   path's `sandbox/remote-branch-sha!` and the dag-executor's `workspace/git-persist!` still read the first line; the
   fix loop uses neither (issue #3052).
7. An exception while reading the files the fix names before the apply (`fix-file-bytes`) no longer makes `run-fix-loop`
   throw. The attempt fails as `:fix-apply-failed`, logged as `:fix/prior-unreadable` with the files the fix names, and
   nothing is applied, since a refused fix could not be put back. An Error, such as running out of memory on a very
   large file, still propagates, before anything is applied.

## Testing Plan

1. `fix-loop-head-test` runs `run-fix-loop` in temporary repositories with the session and the push stubbed. The
   credential is an obviously fake `FAKE_TEST_TOKEN` assignment that the secret gate's `_TOKEN` pattern flags.
2. `uncommitted-fix-is-committed-and-pushed-test`: a session that only writes a file gets one commit, on the
   recorded head, and a push.
3. `gates-read-the-fix-worktree-under-inherited-git-env-test`: with `GIT_DIR` and `GIT_WORK_TREE` of a repository that
   already commits the credential at the same path, a fix adding it is not committed or pushed, and the refusal is the
   secret gate's finding at `settings.txt:1`.
4. `session-commits-are-refused-test`: a session that commits the credential, removes it in a second commit and
   leaves a harmless fix is refused as `:fix-head-moved`, naming both commits, and nothing is pushed. A session
   commit with no credential is refused too.
5. `session-moving-the-pr-branch-is-refused-test`: a session that points the PR branch at a commit holding the
   credential and puts HEAD back is refused, and nothing is pushed. `session-switching-head-is-refused-test`: a session
   that checks out another branch at the same commit is refused. A HEAD already off the PR branch before the session is
   not refused (Known Limits).
6. `artifact-base-refs-do-not-move-the-gate-base-test`: an artifact naming a commit that holds the credential as its
   base is not committed or pushed; the secret gate refuses it at `settings.txt:1`.
7. `gates-measure-from-the-recorded-head-test`: with the session check stubbed to see no change, commits that add and
   remove the credential are still read by the gates: the secret gate names `settings.txt:1` and the commit that added
   it, and nothing is pushed.
8. `unreadable-head-starts-no-session-test`: outside a git repository no session runs; a `.git` file that names no
   repository keeps git from looking above the temporary directory. `no-branch-on-origin-starts-no-session-test`:
   origin, a bare repository, has no such branch; no session runs, and the refusal says so.
   `an-unreadable-file-refuses-the-fix-test`: a throw inside the read before the apply stands for a file the user cannot
   read; the loop returns a failed result, logs the files the fix names, and writes, commits and pushes nothing.
   `malformed-clojure-in-the-artifact-is-refused-test` and `malformed-clojure-on-disk-is-refused-test` run the real
   `check-fix` on malformed Clojure, in an artifact entry the session never wrote and in a file the session wrote that
   the artifact does not list: the fix is refused with the syntax gate named and the reader's error naming the file, and
   neither the commit nor the push runs. The first also checks that the refused fix is not left written. The apply
   writes the artifact entry before the gates run, so the first now shows the gates refuse it, not that they read the
   artifact's content. The on-disk test runs once more with `:artifact/path "notes.txt"` on the artifact, which must not
   narrow the scan. `a-refused-attempt-does-not-fail-the-repair-test`: attempt 1 writes and submits malformed Clojure
   and is refused; attempt 2 submits the same file valid, unwritten, and is committed and pushed.
   `a-refused-fix-is-taken-back-test`: a fix that rewrites `src/a.clj`, deletes the executable `run.sh` (committed as
   mode 100755), deletes `lib/f.clj` and then `lib`, creates a file `lib`, and creates one more file, refused once by
   the syntax gate and once by a write into a missing directory: the syntax gate is named only in the first case, `git
   status --porcelain` is empty afterwards, so the deleted files are back, `run.sh` with its mode, and nothing is
   committed or pushed. `a-fix-whose-gate-throws-is-taken-back-test`: a gate that throws `StackOverflowError` after the
   apply: the Error goes on, and `git status --porcelain` is empty. Not reached by a test: the take-back's regular-file
   check before a delete, its catch, a path that no longer resolves, a path only the delete's resolver takes, and the
   no-follow reads.
   `a-commit-a-failed-attempt-left-is-not-built-on-test` (Copilot review of 913cd30e0): with the PR branch checked
   out, the first commit step commits and then returns an error; every later one is the real `commit-fix`, and two
   attempts are allowed, the second session writing other content. The second attempt finds HEAD past the pinned tip
   and stops as `:fix-head-moved`, naming that commit; one session runs, the commit stays on the PR branch, and nothing
   is pushed. `a-pr-branch-ahead-of-head-is-refused-test`: HEAD detached at origin's tip and the local PR branch one
   commit ahead, holding the credential: no session runs, the loop stops as `:fix-head-moved` naming that commit, and
   nothing is pushed. The test helper `run-fix!` now reads origin's tip once, before the loop, and moves fix/x to HEAD
   only when fix/x is not checked out, where git refuses to move it.
9. `git-change-test/every-call-refuses-hooks-and-ext-test`: every gate git call carries `core.hooksPath=/dev/null`,
   `core.fsmonitor=false` and `protocol.ext.allow=never`. `no-secrets-test/a-hook-the-checkout-names-does-not-run-test`:
   the scan's `git add` runs no `post-index-change` hook the checkout's config names.
   `git-test/remote-branch-sha-reads-the-exact-ref-test`: with only `a/refs/heads/fix/x` on origin, which the test
   checks origin lists, fix/x has no tip; once fix/x is pushed, its commit is read.
10. `fix-loop-stage-test`, `fix-loop-test`, `ci-fix-prompt-test` and `fix-session-worktree-test` stub origin's tip
    and HEAD where the worktree has no origin or is no git repository.
11. The test namespaces of pr-lifecycle, gate and release-executor, and the other components' tests that use them: 1490
    tests, 6552 assertions, 0 failures. After the review fixes: 1493 tests, 6573 assertions, 0 failures, with main
    merged in. After merging PR 2b, which brings main through 02c6ab190, with PR 2 squash-merged as aa1dd3265 (#2828),
    and PR 2b's review fixes: 1496 tests, 6584 assertions, 0 failures. The merge changed none of this PR's files. The 23
    mutants that run in this PR, rerun after the merge: all killed. XG15's edit now names the gate call as this PR's
    review fixes left it. After the pre-push review's fixes, with main merged in through 10cf56bce, which has PR 2b
    squash-merged as 54d327391 (#2842): 1499 tests, 6602 assertions, 0 failures. After Copilot's review of
    913cd30e0, with main merged in through f16ac2d7d, under babashka: the test namespaces of pr-lifecycle, gate and
    release-executor, and the other components' test namespaces that require a pr-lifecycle namespace (102
    namespaces): 1274 tests, 5566 assertions passed, 3 failures and 3 errors. Five are in `format-test`, which tests
    gate's `format`, unchanged by this PR: its two errors are babashka refusing `supportsFileAttributeView`, and its
    three failures, in the LSP-edit and symlink tests, were not traced; CI runs it under the JVM. The sixth is
    `a-fix-whose-gate-throws-is-taken-back-test`: babashka cannot construct `StackOverflowError`.
    `fix-loop-head-test` under the JVM: 18 tests, 85 assertions, 0 failures.
12. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), 17 mutants, 16
    killed here: `:syntax` removed from the fix gates, by each malformed-Clojure test (S1, S1b); the gates inheriting
    the process environment (M1); no HEAD comparison (M2); artifact base refs reaching the gates (M3); the PR branch ref
    (M4) or the ref HEAD names (M7) not recorded; a session started when HEAD (M5) or origin's branch (XT23) cannot be
    read; the gates measuring from HEAD instead of the recorded commit (M6); the fix gates skipped (XG15); gate git
    calls that run checkout hooks (N6) or allow the `ext::` transport (H13b); a base taken from the attempt's own HEAD
    (P1), and no check before an attempt (P2), both by `a-commit-a-failed-attempt-left-is-not-built-on-test`; the
    check before an attempt comparing only HEAD with the base, not the PR branch (B3), by
    `a-pr-branch-ahead-of-head-is-refused-test`. Run in PR 8, whose test approves an fsmonitor: gate git calls that run
    one (R9b). Review fixes, 12 mutants, all killed:
    the syntax gate dropped, by each malformed-Clojure test (S1, S1b); the gates seeing `:artifact/path` (S2) or the
    artifact's base refs (M3b); the gates run before the apply (S3); a refused fix left written (S4); a deleted file put
    back without its mode (S5); a fix whose writes fail part way not taken back (S6); a file the refused fix created
    kept (S7); a deleted directory not made again (S8); the take-back outside a `finally` (S9); restores run before
    deletes (S10). Pre-push review fixes, 5 mutants: origin's tip read from any ref ls-remote prints (R1); an unreadable
    file thrown out of the loop (U1), or the fix applied anyway (U2); no branch on origin reported as an unreadable HEAD
    (NR1); the gates given no checkout, which refuses for another reason than the credential (B1). All 28 run after
    those fixes, with main merged in: all killed. S3's edit now names the apply's `prior-files` check. After Copilot's
    review of 913cd30e0, with main merged in through f16ac2d7d, under babashka: P1, P2 and B3, each failing among
    others its test's assertion that nothing is pushed: all killed. S9 (the take-back outside a `finally`), whose test
    cannot run under babashka, under the JVM: killed, by its assertion that `git status --porcelain` is empty.
13. Not changed after the pre-push review of 0d514feda:
    1. `a-refused-fix-is-taken-back-test`'s mode check is not vacuous where `core.fileMode` is false: its setup
       asserts that `run.sh` was committed as mode 100755, and fails there.
    2. Dropping the environment from `version-diff` is not observable: it runs `git diff --no-index` on two
       temporary files, and `GIT_DIR` changes only which repository's config git reads.
    3. The loop's use of `release/local-git-env` rather than the raw process environment is not tested: the test
       JVM's environment has no `GIT_DIR`. `local-git-env` itself is tested in release-executor (`git_env_test`).
    4. `a-hook-the-checkout-names-does-not-run-test` does not show that the hook runs without the option; git
       2.48.1 runs it here.

## Deployment Plan

No migration. The fix loop asks origin for the PR branch's tip when it starts, so origin must be reachable then. In the
workflow controller's fix path, a worktree whose HEAD or PR branch is not at origin's tip now gets no fix
(`:fix-head-moved`). Main's push was then either rejected as a non-fast-forward or sent local commits no gate read.
After a refusal as `:fix-head-moved`, the checkout stays as it was left, the session's commits included.
`release/remote-branch-sha!` refuses when origin's push URL differs from its fetch URL, so a `remote.origin.pushurl`, or
a `pushInsteadOf` rule that rewrites origin's URL, makes every fix stop as `:fix-head-unreadable`. The monitor's
change-request handler (`monitor_handlers/handle-change-request`) gets the same refusals once PR 13 gives it a
generate-fn.

## Security Considerations

In the default local mode the session runs with the user's own rights. Its agent can write any file the user can,
so these checks narrow what the monitor itself will run with its credentials; they do not contain the session.
Governed mode, which runs each task in a container, is the containment boundary. A process the session starts can
outlive it. The agent CLI runs in a session of its own (`setsid`, through `agent-processes`), but when it exits
normally nothing in miniforge stops what it started. Stopping such processes is a separate PR,
`fix/agent-session-tree-on-exit`. Such a process can commit or rewrite a fix file between the session check and
the push; until PR 4 the push sends the PR branch by name, so such a commit is pushed with the fix.

## Known Limits

Until PR 4 (`fix/pr-fix-push-by-id`) the push sends the PR branch by name, not the checked commit (see Security
Considerations). Until PR 8 (`fix/pr-fix-config-approval`) the fix loop's `git ls-remote` runs before anything checks
the checkout's git configuration, so a `core.sshCommand` there runs, as it already did at main's push.

Other paths push without these gates, as on main, and are outside the fix loop: the merge-conflict resolution
(`dag_monitor` through `merge-resolution/commit-resolution!` and `push-resolution!`) and the policy-evaluation responder
(`pr_policy_respond` through `commit-and-push!`). The syntax gate reads only files whose extension
`edited-forms/form-file?` names, case-sensitively. The `git add` that stages the fix runs the clean filters the
checkout's config names; PR 8 approves that config before the fix loop runs. The controller's first-PR path
(`controller/create-pr!`) applies a code artifact, commits and pushes it without these gates, as on main. A fix that
passes the gates and then fails to commit stays written, uncommitted, as on main.

Before a session HEAD must be at the base, but nothing checks that it is on the PR branch. With HEAD detached, or on
another branch at the base, the fix is committed there, the push of the PR branch by name sends nothing, and the loop
reports success. PR 4 pushes the checked commit by its id. Until PR 4 the push also follows `push.followTags` from the
user's git config, so an annotated tag a session made at the base, which no gate reads, is pushed; PR 4's push passes
`--no-follow-tags` and `--recurse-submodules=no`. Besides `core.sshCommand`, a `remote.origin.uploadpack` on a
local-path origin runs a command at the fix loop's `git ls-remote`; PR 4 turns the `ext::` transport off there.

A refused fix is put back as the session left it. A file the session wrote itself stays written and uncommitted; it is
committed only if a later attempt's artifact names it, and then the gates read it again. An Error thrown while the apply
writes skips the take-back. A deleted empty directory, or a deleted entry that is not a regular file, is not made again,
and a directory made again gets the default mode. On native Windows every fix fails as `:fix-apply-failed` before it is
applied: `fix-file-bytes` cannot read POSIX permissions there, and the gates need POSIX too (`git-change/scratch-dir`
creates its directory with POSIX permissions, and `file-text` runs `sh`). Nothing here was run on Windows.

A refusal leaves the session's commits in place for the operator, and the controller stops. A later controller on the
same worktree, whose PR is approved and behind main, rebases HEAD and force-pushes the local branch (`merge/rebase-pr!`
through `rebase-stale!`), those commits included, with no gate, as on main: issue #3051. Reset such a worktree before
reusing it. The workflow's secret check (`runner_environment`, through `gate/outgoing-secrets`) passes no
`:execution/git-env`, so its git calls still start from this process's environment, as on main. The governed release
probe (`sandbox/remote-branch-sha!`) and the dag-executor's `workspace/git-persist!` still take the first line `git
ls-remote` prints, as on main: issue #3052.

## Related Issues/PRs

Part of a stack of 18 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR
budget. Each PR is based on the one before it; the code comes from PR #2263's head, 5cded3c14, with review fixes
added. This is PR 3.

1. PR 0, `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone.
2. PR 1, `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link.
3. PR 1b, `fix/pr-fix-cursor-launch-dir`: Cursor runs only where a session installed its allowlist; calls outside a
   session refuse it.
4. PR 1c, `fix/pr-fix-tester-workdir`: the tester's agent CLI starts in the task worktree.
5. PR 2, `fix/pr-fix-agent-role-files`: role files put back after a session; the caller's check after each session.
6. PR 2b, `fix/pr-fix-session-check-once`: the session check runs once per session and any result stops the turn; no
   curator for it.
7. PR 3, `fix/pr-fix-gates-and-head`: fix gates read the PR worktree; a session that moves HEAD is refused (this PR).
8. PR 4, `fix/pr-fix-push-by-id`: the checked fix commit is pushed by its id; host-side git refuses ext.
9. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
10. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
11. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session, before a later session and
    before the push.
12. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before the gates, staging, the commit and
    the gates' read of it.
13. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
14. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
15. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
16. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
17. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
18. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] New assertions fail on the base branch
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
