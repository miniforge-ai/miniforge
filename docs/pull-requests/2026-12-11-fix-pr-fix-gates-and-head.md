<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): fix gates read the PR worktree, and a session that moves HEAD is refused

## Overview

PR 3 of 18 that replace PR #2263. Based on PR 2b (`fix/pr-fix-session-check-once`). The fix loop now runs the gate
component's `:syntax` and `:no-secrets` gates on each fix once it is applied, in the fix worktree and with an
explicit git environment, and takes a refused fix back. It pins the base to the PR branch's tip on origin when it
starts, and refuses a fix
whose session moved HEAD or the PR branch. This tightens the fix loop main already runs through the workflow
controller. The commit is still pushed by branch name, as on main; PR 4 (`fix/pr-fix-push-by-id`) checks the
commit and pushes it by its id. The `git ls-remote` that reads origin's tip runs before anything checks the
checkout's git configuration, so until PR 8 (`fix/pr-fix-config-approval`) lands it runs the configured ssh
command (`core.sshCommand`) first: the same exposure main's push already has.

## Motivation

The fix loop's gates did not read an implementer's fix: the inner loop's built-in gates read only
`:artifact/content`, which such a fix does not carry. The push sent the PR branch, while nothing checked the
commits a session made. An agent that committed a credential and removed it in a second commit left a clean tree,
and the push carried the credential in its history. And the gates ran git with this process's environment, so an
inherited `GIT_DIR` or `GIT_WORK_TREE` pointed them at another checkout than the one the fix is committed in.
These are PR #2263's review threads 4882479095 and 4882479173. This PR's own review found that the gates could
be narrowed to one file, and could read a stale file instead of the fix (threads 4893739051 and 4893739158).

## Changes in Detail

1. A fix passes the gate component's `:syntax` and `:no-secrets` gates before it is committed
   (`fix-loop/check-fix`). The fix is applied first and the gates read the tree the commit is made from. They
   read the checkout, so gating before the apply read what an earlier refused attempt's session had left on disk
   instead of this attempt's file, and refused a valid repair (review thread 4893739158). A fix a gate refuses, or
   whose writes fail part way, is taken back (`fix-file-bytes`, `take-back-fix!`): a regular file it created is
   deleted first, then a file it rewrote or deleted gets its old bytes and permissions, and its directory if the
   fix deleted that. The take-back runs in a `finally`, so a gate that throws an Error, such as a reader's stack
   overflow, is taken back too. A path resolves as the apply's write would (`safe-worktree-path`) or, failing
   that, its delete (`safe-worktree-entry-path`): the delete's resolver takes a name like `x\..` the write's
   refuses, and the write's takes a trailing `/.` the delete's refuses. The apply writes only regular files, and a
   path with a link on it refuses
   the whole fix before any write, so there is no link to take back.
   The gates see only the artifact's `:code/files`, the part that is committed: a submitted `:artifact/path` made
   the syntax gate check that one file and skip the checkout (review thread 4893739051). Both read the content of
   each `:code/files` entry and, given the worktree
   path, the worktree's changes, where the agent wrote its files, measured from the commit HEAD named before the
   session (change 2). The inner loop's built-in gates read only `:artifact/content`, which an implementer's fix
   does not carry, so a file holding a credential reached commit and push unread. A failed gate fails the attempt as
   `:fix-rejected`, logged with each error's
   file and line; the fix is taken back, and nothing is committed or pushed. The loop's lint gate only warns, so it
   is not added.
   The workflow's own callers of the inner loop are unchanged: the workflow runs `gate/outgoing-secrets` before
   it commits or pushes a phase's work.
2. The fix gates read the fix worktree, from the base. `check-fix` gives the gates `:execution/git-env`, the
   `release/local-git-env` that `run-fix-loop` reads once and also uses for the HEAD checks of change 3. The gate
   component's `git-change/run` passes it to `sh` as the whole environment of each host git call. The gates used
   to inherit this process's environment, so a `GIT_DIR` or `GIT_WORK_TREE` there made them read another checkout,
   where a credential already committed at the same path reads as unchanged, while the commit and push used the
   fix worktree. The gates measure from the base change 5 pins (`:execution/task-base-refs`), so a commit made
   after change 3's check is still read. The artifact's own `:code/base-refs` are not passed (change 1): the
   implementer keeps
   the keys of a role-file submission, so an agent could name a commit that already holds its credential as the
   base.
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
   (`git-change/git-argv` adds `-c core.hooksPath=/dev/null -c core.fsmonitor=false -c protocol.ext.allow=never`).
   The secret gate's `git add -A` snapshot ran the checkout's `post-index-change` hook, in the monitor's
   environment, before the fix was judged, and `git add` and `git status` run an fsmonitor hook the config names.
   The gates reach no remote today; the ext option keeps a later call from running a remote's command.
5. Every attempt measures from one base, pinned when the fix loop starts: the PR branch's tip on origin
   (`fix-head/remote-tip`, `git ls-remote` through `release/remote-branch-sha!`, now on the release-executor
   interface). Reading HEAD afresh each attempt would let a commit that a failed commit step left behind become
   the next attempt's base: its content never gated, and the next push sending it. Now HEAD and the PR branch must
   be at the base before every attempt, the first included, or the loop stops as `:fix-head-moved`, naming the
   commits they hold beyond it; nothing is reset. When origin cannot be asked, or has no such branch, no session
   starts (`:fix-head-unreadable`). After a failed push, a next attempt stops the same way, since HEAD holds the
   unpushed commit.

## Testing Plan

1. `fix-loop-head-test` runs `run-fix-loop` in temporary repositories with the session and the push stubbed. The
   credential is an obviously fake `FAKE_TEST_TOKEN` assignment that the secret gate's `_TOKEN` pattern flags.
2. `uncommitted-fix-is-committed-and-pushed-test`: a session that only writes a file gets one commit, on the
   recorded head, and a push.
3. `gates-read-the-fix-worktree-under-inherited-git-env-test`: with `GIT_DIR` and `GIT_WORK_TREE` of a
   repository that already commits the credential at the same path, a fix adding it is not committed or pushed.
4. `session-commits-are-refused-test`: a session that commits the credential, removes it in a second commit and
   leaves a harmless fix is refused as `:fix-head-moved`, naming both commits, and nothing is pushed. A session
   commit with no credential is refused too.
5. `session-moving-the-pr-branch-is-refused-test`: a session that points the PR branch at a commit holding the
   credential and puts HEAD back is refused, and nothing is pushed. `session-switching-head-is-refused-test`: a
   session that checks out another branch at the same commit is refused, so no fix lands on a ref the push does
   not send.
6. `artifact-base-refs-do-not-move-the-gate-base-test`: an artifact naming a commit that holds the credential
   as its base is not committed or pushed.
7. `gates-measure-from-the-recorded-head-test`: with the session check stubbed to see no change, commits that
   add and remove the credential are still read by the gates, and nothing is pushed.
8. `unreadable-head-starts-no-session-test`: outside a git repository no session runs.
   `malformed-clojure-in-the-artifact-is-refused-test` and `malformed-clojure-on-disk-is-refused-test` run the real
   `check-fix` on malformed Clojure, in an artifact entry the session never wrote and in a file the session wrote
   that the artifact does not list: the fix is refused with the syntax gate named and the reader's error naming the
   file, and neither the commit nor the push runs. The first also checks that the refused fix is not left written.
   The apply writes the artifact entry before the gates run, so the first now shows the gates refuse it, not that
   they read the artifact's content. The on-disk test runs once more with `:artifact/path "notes.txt"` on the
   artifact, which must not narrow the scan. `a-refused-attempt-does-not-fail-the-repair-test`: attempt 1 writes
   and submits malformed Clojure and is refused; attempt 2 submits the same file valid, unwritten, and is committed
   and pushed. `a-refused-fix-is-taken-back-test`: a fix that rewrites `src/a.clj`, deletes the executable `run.sh`
   (committed as mode 100755), deletes `lib/f.clj` and then `lib`, creates a file `lib`, and creates one more file,
   refused once by the syntax gate and once by a write into a missing directory: the syntax gate is named only in
   the first case, `git status --porcelain` is empty afterwards, so the deleted files are back, `run.sh` with its
   mode, and nothing is committed or pushed. `a-fix-whose-gate-throws-is-taken-back-test`: a gate that throws
   `StackOverflowError` after the apply: the Error goes on, and `git status --porcelain` is empty.
   Not reached by a test: the take-back's regular-file check before a delete, its catch, a path that no longer
   resolves, a path only the delete's resolver takes, and the no-follow reads.
9. `git-change-test/every-call-refuses-hooks-and-ext-test`: every gate git call carries
   `core.hooksPath=/dev/null`, `core.fsmonitor=false` and `protocol.ext.allow=never`.
   `no-secrets-test/a-hook-the-checkout-names-does-not-run-test`: the scan's `git add` runs no `post-index-change`
   hook the checkout's config names.
10. `fix-loop-stage-test`, `fix-loop-test`, `ci-fix-prompt-test` and `fix-session-worktree-test` stub origin's tip
    and HEAD where the worktree has no origin or is no git repository.
11. The test namespaces of pr-lifecycle, gate and release-executor, and the other components' tests that use them:
    1490 tests, 6552 assertions, 0 failures. After the review fixes: 1493 tests, 6573 assertions, 0 failures, with
    main merged in. After merging PR 2b, which brings main through 02c6ab190, with PR 2 squash-merged as aa1dd3265
    (#2828), and PR 2b's review fixes: 1496 tests, 6584 assertions, 0 failures. The merge changed none of this PR's
    files. The 23 mutants that run in this PR, rerun after the merge: all killed. XG15's edit now names the gate
    call as this PR's review fixes left it.
12. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), 16 mutants, 13
    killed here: `:syntax` removed from the fix gates, by each malformed-Clojure test (S1, S1b); the gates inheriting
    the process environment (M1); no HEAD comparison (M2); artifact base refs reaching the gates (M3); the PR branch ref
    (M4) or the ref HEAD names (M7) not recorded; a session started when HEAD (M5) or origin's branch (XT23) cannot be
    read; the gates measuring from HEAD instead of the recorded commit (M6); the fix gates skipped (XG15); gate git
    calls that run checkout hooks (N6) or allow the `ext::` transport (H13b). Run in PR 4, whose test makes a commit
    step fail after it commits: a base taken from the attempt's own HEAD (P1), and no check before an attempt (P2). Run
    in PR 8, whose test approves an fsmonitor: gate git calls that run one (R9b). Review fixes, 12 mutants, all
    killed: the syntax gate dropped, by each malformed-Clojure test (S1, S1b); the gates seeing `:artifact/path`
    (S2) or the artifact's base refs (M3b); the gates run before the apply (S3); a refused fix left written (S4); a
    deleted file put back without its mode (S5); a fix whose writes fail part way not taken back (S6); a file the
    refused fix created kept (S7); a deleted directory not made again (S8); the take-back outside a `finally` (S9);
    restores run before deletes (S10).

## Deployment Plan

No migration. The fix loop asks origin for the PR branch's tip when it starts, so origin must be reachable then.
In the workflow controller's fix path, a worktree whose HEAD or PR branch is not at origin's tip now gets no fix
(`:fix-head-moved`). Main's push was then either rejected as a non-fast-forward or sent local commits no gate
read. After a refusal as `:fix-head-moved`, the checkout stays as it was left, the session's commits included.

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
Considerations). Until PR 8 (`fix/pr-fix-config-approval`) the fix loop's `git ls-remote` runs before anything
checks the checkout's git configuration, so a `core.sshCommand` there runs, as it already did at main's push. The
base pinning is tested in PR 4, where a commit step can fail after it commits without a push.

Other paths push without these gates, as on main, and are outside the fix loop: the merge-conflict resolution
(`dag_monitor` through `merge-resolution/commit-resolution!` and `push-resolution!`) and the policy-evaluation
responder (`pr_policy_respond` through `commit-and-push!`). The syntax gate reads only files whose extension
`edited-forms/form-file?` names, case-sensitively. The `git add` that stages the fix runs the clean filters the
checkout's config names; PR 8 approves that config before the fix loop runs. The controller's first-PR path
(`controller/create-pr!`) applies a code artifact, commits and pushes it without these gates, as on main. A fix
that passes the gates and then fails to commit stays written, uncommitted, as on main.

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
