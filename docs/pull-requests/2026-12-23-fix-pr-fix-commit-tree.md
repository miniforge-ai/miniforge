<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): build the fix commit with commit-tree and move HEAD by compare-and-swap

## Overview

PR 4 of 21 that replace PR #2263. Based on main, which has PR 3 (#2830) squash-merged. `commit-fix` builds the fix
commit itself from the index lock file (`git commit-tree`) and moves HEAD to it only while HEAD still names that
commit's parent (`git update-ref HEAD <commit> <parent>`), so the id it returns is the commit it built. It still
pushes the PR branch by name, as main does. PR 4b (`fix/pr-fix-push-checked-id`) checks that commit and pushes it by
the id this PR returns; PR 4c (`fix/pr-fix-pinned-objects`) pins what that id names.

Main releases on every green push, so this PR ships alone; it keeps main's exposure the same or narrows it. The push
is main's push. Staging reads the commit HEAD names once and the fix commit is built on it, so a process that moves
HEAD after staging and before HEAD moves to the fix commit now makes the commit step fail, with nothing pushed; on main
the commit landed on whatever HEAD named, and the branch was pushed. A move before staging, while the gates run, is not
caught here (Known Limits).

## Motivation

Main commits the fix with `git commit` and then reads the new commit's id with a separate `git rev-parse HEAD`
(`release/commit-changes!`). A process the session left running could move HEAD between the two, to a commit of its
own on the base with a tree that passes the gates and a credential in its message, which no gate reads. Main pushes
the branch, so the id does not matter there yet; PR 4b pushes the commit by this id, so it must be the commit the fix
loop built.

## Changes in Detail

1. `fix-stage/stage-files!` reads the commit HEAD names once (`<head>`), checks the index against it and fills the
   lock file from it (`read-tree <head>`), as main filled it from HEAD. `commit-fix` builds the commit from the lock
   file (`fix-stage/commit-tree!`: `git update-index -q --refresh`, as `git commit` refreshes the index, so a file the
   fix left alone keeps its stat data and does not read as changed to plumbing such as `git diff-files`; then `git
   write-tree`, then `git commit-tree <tree> -p <head>`, whose printed id is the one returned) and moves HEAD to it
   only while HEAD still names `<head>` (`fix-stage/move-head!`: `git update-ref HEAD <commit> <parent>`, checked
   under the ref's lock). Otherwise the commit step fails, with git's own error, redacted, the lock file is released,
   and nothing is pushed. The push that follows is main's: `release/push-branch!` with hooks disabled.
2. The commit is the one `git commit` made from the same index in the ways the gates and the push rely on: author and
   committer come from the same environment and git config (outside a cherry-pick, item 3), the message is the same
   redacted text, and it is signed when `commit.gpgSign` is set (`-S`). A `commit.gpgSign` git cannot read as a
   boolean stops the commit, as it stops `git commit`. Checked against git 2.48 with a fixed date: the two commit
   objects are byte for byte the same apart from the signature. No hook from a hooks directory runs: commit-tree runs
   none, and update-ref runs with `core.hooksPath=/dev/null`. A fix that changes nothing is refused, as `git commit`
   refuses it, by comparing the trees.
3. The differences from `git commit`. The message is recorded as given, without `commit.cleanup`. That matters only
   when cleanup would change the fix loop's message: for an affected file name that is empty, ends in whitespace or
   holds a newline, or with `commit.cleanup=strip` and a `core.commentChar` that starts one of its lines, such as `-`
   for the lines that start with a dash, or `f` for its subject. A `MERGE_HEAD` in the git dir is not read, so the fix
   commit is never a merge, and the merge state files (`MERGE_HEAD`, `MERGE_MODE`, `MERGE_MSG`, `AUTO_MERGE`),
   `SQUASH_MSG` and `MERGE_AUTOSTASH`, which `git commit` removes (applying the autostash), stay for the operator;
   `CHERRY_PICK_HEAD` and `REVERT_HEAD` are not read or removed either, so during a cherry-pick the author is the
   configured one, where `git commit` takes the picked commit's. No `COMMIT_EDITMSG` is written, no `gc --auto` runs,
   and the reflog entry reads `commit: fix loop`, not the subject.
4. The commit steps return dag results. Staging and the commit steps return a thrown exception, `ex-info` included, as
   an error, and one with no message (an interrupt) by its class (`fix-stage/error-text`), so `commit-fix` releases
   the lock or installs it as the index. On main an `ex-info` thrown while staging left the stage function with the
   lock held: slingshot's `catch Exception` does not match an `ex-info`. An `Error` thrown while it holds the lock
   (out of memory, for example) leaves `index.lock` for the operator, as on main.
5. `release/commit-changes!` loses its git-args and extra-env arities; only main's fix loop called them.

## Testing Plan

1. `fix-loop-head-test/a-merge-head-does-not-make-the-fix-a-merge-test`, with a real bare origin: a `MERGE_HEAD`
   (no-ff) written after the session, naming a commit already in the history: the fix is pushed, and its only parent
   is the recorded head.
2. `fix-loop-head-test/a-head-moved-before-the-fix-is-recorded-is-refused-test`: a commit lands on HEAD after
   staging, and in a second case after the fix commit is built, before HEAD moves to it: each time the fix commit was
   built, the commit step fails, that commit is left where HEAD names it, the staged fix is not installed as the
   index, the index lock is released, and the origin is unchanged.
3. `fix-loop-stage-test/commit-fix-refuses-a-fix-that-changes-nothing-test`: a fix whose files match HEAD fails the
   commit step as `:commit-failed`, as `git commit` failed it; HEAD, the index and its lock are as they were.
   `commit-fix-signs-when-commit-gpgsign-is-set-test`: with `commit.gpgSign` set and a stand-in `gpg.program` outside
   the checkout, the fix commit carries a signature.
4. `fix-loop-stage-test/commit-fix-refuses-an-unreadable-commit-gpgsign-test`: `commit.gpgSign=maybe`: no commit, the
   error names `commit.gpgSign`, and HEAD, the index and its lock are as they were.
   `the-commit-steps-name-git-s-own-error-test`: `move-head!` with a parent HEAD does not name fails with git's
   `cannot lock ref` (with `LC_ALL=C`) and leaves HEAD; `commit-object` keeps a failed commit-tree's error;
   `error-text` gives a text for an exception with no message.
5. `fix-loop-stage-test/commit-fix-reports-a-failed-push-test`: the push fails after the commit: `:push-failed`, with
   the push's error. `commit-fix-commits-a-fix-in-a-clean-repository-test`: after the fix, `git diff-files` lists no
   file, so a file the fix left alone keeps its stat data.
   `commit-tree-commits-a-file-rewritten-as-the-index-was-written-test`: a fix file rewritten at the same size, with
   the mtime the index entry and the index file both have (`core.trustctime=false`), so git must check it by content:
   the commit holds the file as it is on disk. `commit-tree-records-the-message-redacted-test`: a message holding
   `GH_TOKEN=fake-credential` is recorded with the redaction marker in its place.
   `staging-builds-on-the-head-it-read-test`: HEAD names a commit with an empty tree from the index check until
   staging ends, then names the head again: the fix commit holds the head's files and the fix's, with the head as its
   parent; and HEAD names that commit while the commit is built: a fix that changes nothing is still refused.
   `the-commit-steps-name-git-s-own-error-test` also checks that a failed refresh fails the commit step with git's
   error. `a-merge-head-does-not-make-the-fix-a-merge-test` checks that `MERGE_HEAD` is still there after the fix.
   `a-commit-step-that-throws-returns-an-error-test`: an exception, and an `ex-info`, thrown while staging gives an
   error and releases the lock; thrown inside `commit-tree!` or `move-head!`, it gives `:commit-failed` with its
   message, and HEAD stays.
6. Under babashka, the 126 test namespaces of the components this stack touches (`pr-lifecycle`, `release-executor`,
   `dag-executor`, `gate`, `cli`, `phase-software-factory` and `workflow`): 1644 tests, 7071 passing. The 3 failures
   and 3 errors fail the same way on main under babashka:
   `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a `StackOverflowError` there, and four
   `gate.format-test` `repair-format-*` tests, one of which fails two assertions. On the JVM, the 8 test namespaces of
   the changed code (`fix-loop-head-test`, `fix-loop-stage-test`, `fix-loop-test`, `controller-test`,
   release-executor's `git-env-test`, `git-test` and `release-write-redaction-test`, and
   `worktree-persist-commit-test`): 152 tests, 657 assertions, no failures or errors.
7. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), under
   babashka, all 28 killed: HEAD moved without its old value (RC2); a fix that changes nothing committed (RC3); the
   fix commit not signed under `commit.gpgSign` (RC4); a failed HEAD move ignored (RC5); an unreadable
   `commit.gpgSign` ignored (GS1); the parent read from HEAD when the commit is built, not at staging (RC6);
   commit-tree's (E1) or update-ref's (E2) error dropped, or git's stderr not kept (E3); an exception with no message
   read as no error (EN1); a failed commit step keeping the index lock (DI1); the staged index installed when moving
   HEAD fails (DI2); the lock filled keeping the copied index's stat data, whose racy entries then read as clean
   (RT1); the lock not refreshed before its tree is written (RR1); the message recorded unredacted (RD1); a failed
   refresh ignored (RR2); the lock filled from HEAD as `read-tree` finds it (HS1), the index checked against HEAD
   (HS2), a fix that changes nothing compared with HEAD's tree (HS3), or staging returning HEAD as it ends (HS4), each
   in place of the head read once; an exception (TH1) or an `ex-info` (TH2) thrown while staging keeping the lock, or
   one thrown inside `commit-tree!` (TH3) or `move-head!` (TH4) read as success, or `move-head!` moving HEAD anyway
   when one is thrown (TH5); the push running hooks (H1); the branch pushed after a failed commit step (PB1); a failed
   push reported as committed (PF1).

## Deployment Plan

No migration. A fix attempt whose commit step finds HEAD moved now fails; the loop then stops as `:fix-head-moved` at
its next attempt, if one remains and HEAD is still off the base, as main stops whenever HEAD is not the base; it names
the commits HEAD gained past the base, and none when HEAD moved back. The fix commit is never a merge: a merge in
progress in the checkout stays in progress.

## Security Considerations

In the default local mode the session runs with the user's own rights. Its agent can write any file the user can, so
these checks narrow what the monitor itself will run with its credentials; they do not contain the session. Governed
mode, which runs each task in a container, is the containment boundary. A process the session starts can outlive it.
The agent CLI runs in a session of its own (`setsid`, through `agent-processes`), and when it exits what is left in its
process group is stopped (#2819); a child that started a session of its own is not stopped. This PR makes the id
`commit-fix` returns the commit it built. What is pushed changes in what is left out (nothing when moving HEAD fails,
no `MERGE_HEAD` parent) and in the commit's message and author in the cases Changes 3 lists.

## Known Limits

The push still names the PR branch, as on main. A process that moves the branch after HEAD moves to the fix commit, or
that rewrote a fix file before staging, changes what is pushed. So does one that rewrites the index lock file between
staging and `write-tree`, which then builds the commit from its tree, as `git commit` did on main. PR 4b checks the
commit, gates its own files again and pushes it by its id.
HEAD is read when staging starts, after the gates. A process that moves HEAD between the session check and staging
to a commit whose tree matches the index, or that also rewrites the index to match its commit, gets the fix commit
built on its commit, with the fix's files on that commit's tree, and the branch pushed, as on main;
PR 4b refuses a fix commit whose only parent is not the PR branch's tip on origin. The compare-and-swap checks the
commit HEAD names, not which branch HEAD names: pointed at another branch at the same commit, or detached, HEAD takes
the fix commit there and the PR branch is left alone, so the push by name sends whatever the PR branch names then,
which a process can have moved, while `commit-fix` still returns the fix commit's id. That is main's exposure; PR 4b
pushes the fix commit by its id.

Staging and the commit read objects through replace refs, as on main. A replace ref on HEAD changes the tree staging
starts from (`read-tree`) as well as the tree the nothing-to-commit check compares against, so a process that writes
one, and an index to match it, puts the replacement's files in the fix commit. PR 4b gates the fix commit's own files
again before the push, and PR 4c pins the objects every fix-path git call reads.

A `core.fsmonitor` program the repository's config names still runs at staging, the refresh and `write-tree`, as it
ran for `git add` and `git commit` on main; PR 4c turns it off for the fix path. `hooks-disabled-args` sets only
`core.hooksPath`. Git 2.54 also runs a hook the repository's config defines (`hook.<name>.command`, with its
`hook.<name>.event`) whatever `core.hooksPath` says: `post-index-change` at `read-tree`, `git add`, the refresh and
`write-tree`, `reference-transaction` at `update-ref`, and `pre-push` and `reference-transaction` at main's push of
the branch, as main's `git add`, `git commit` and push ran them. A clean filter the configuration defines runs at `git
add` and at the refresh, for each file whose stat data `read-tree` cleared, as `git commit`'s refresh ran it, and
wherever git writes the index (`git add`, the refresh, `write-tree`) for an entry still racily clean, and `commit-tree
-S` runs the configured signing program (`gpg.program` or `gpg.openpgp.program`, or `gpg.ssh.program` and
`gpg.ssh.defaultKeyCommand` with `gpg.format=ssh`, or `gpg.x509.program`), as `git commit` did. PR 4c refuses the push
while the repository's config defines a hook, PR 7b (`fix/pr-fix-config-guard-gates`) compares the config before
staging and the commit, and PR 8 (`fix/pr-fix-config-approval`) has an operator approve it before the fix loop runs.

`fix-stage/stage-files!` and `fix-stage/install-index!` keep main's results, `{:error msg}` and a message or nil; the
commit steps this PR adds return dag results. No test throws inside `install-index!`, and none checks that git's error
in a failed commit step is redacted. An interrupt during a commit step's git call is taken as a failed step, and the
loop goes on to its next attempt with the interrupt flag cleared, as on main. The interrupt stops the wait, not git: a
`write-tree` or refresh still running can leave `index.lock` behind after the lock is released, so the next attempt
stops at the lock, and an `update-ref` still running can move HEAD to the fix commit after the step failed, so the
next attempt stops as `:fix-head-moved`.

## Related Issues/PRs

Part of a stack of 21 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
PRs 0 to 3 are merged; this PR is based on main, and each later PR on the one before it. The code comes from 5cded3c14,
the head of PR #2263, with review fixes added. This is PR 4. PR 4, 4b and 4c were one PR of about 1,100 reportable
lines; they are split so that each stays under the budget and merges on its own. PR 4d came out of the review of
the split.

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
   (this PR).
9. PR 4b, `fix/pr-fix-push-checked-id`: the fix commit checked, then pushed by its id.
10. PR 4c, `fix/pr-fix-pinned-objects`: the fix's push and reads pin what a commit id names; the fix path's git
    refuses ext.
11. PR 4d, `fix/pr-fix-verified-objects`: the fix's recheck reads only objects whose bytes hash to their id.
12. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
13. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
14. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
15. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
16. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
17. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
18. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
19. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
20. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
21. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] New assertions fail on the base branch, apart from `commit-fix-refuses-a-fix-that-changes-nothing-test`,
  `commit-fix-signs-when-commit-gpgsign-is-set-test` and `commit-fix-reports-a-failed-push-test`, which check that what
  `git commit` and main's push did is kept, and `commit-fix-refuses-an-unreadable-commit-gpgsign-test`, which main
  passes apart from its check that the error names `commit.gpgSign` (git's own error spells it `commit.gpgsign`).
  `commit-fix-commits-a-fix-in-a-clean-repository-test`'s `git diff-files` check passes on main too, since `git
  commit` refreshes the index. `commit-tree-commits-a-file-rewritten-as-the-index-was-written-test` and
  `commit-tree-records-the-message-redacted-test` call `fix-stage/commit-tree!`, which main lacks. These two and the
  `git diff-files` check hold the commit steps to what `git commit` did (mutants RT1, RD1 and RR1).
  `staging-builds-on-the-head-it-read-test` also calls `commit-tree!`, and pins the single HEAD read (HS1 to HS4).
  `a-commit-step-that-throws-returns-an-error-test`'s staging checks for an exception pass on main, which releases
  the lock on one; those for an `ex-info` fail on main. Its checks of `commit-tree!` and `move-head!`, which main
  lacks, stand on mutants TH3, TH4 and TH5.
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
