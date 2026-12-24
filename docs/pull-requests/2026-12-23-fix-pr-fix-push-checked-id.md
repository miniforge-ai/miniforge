<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): check the fix commit and push it by its id

## Overview

PR 4b of 22 that replace PR #2263. It follows PR 4 (`fix/pr-fix-commit-tree`, #3277, merged), whose `commit-fix`
returns the id of the commit it built; its base is main.
`commit-fix` now only commits. The fix loop then checks that the commit is one commit on the base and that its files
pass the gates as committed, and pushes that commit by its id (`release/push-commit!`), with replace refs off and
without tags or submodule recursion. PR 4c (`fix/pr-fix-pinned-objects`) turns off the other git switches that change
what an id names or reaches.

Main releases on every green push, so this PR ships alone; it keeps main's exposure the same or narrows it. Main's fix
loop pushes the PR branch by name, so it sends whatever the branch names at the push; this PR sends only a commit the
gates read as committed.

The diff passes the 600-line budget by 140 lines:

```text
MINIFORGE_PR_BUDGET_OVERRIDE: 740/600 lines; the commit check, the second gate run and the push by id only close the gap together, and PR 4 and PR 4c already hold the parts that could split off.
```

## Motivation

PR 3 checks HEAD and the PR branch right after the session, but a process the session left running could still
commit, rewrite a fix file or move the branch between that check and the push, and a clean filter in the checkout's
config could turn the fix's text into other blobs as it was staged. The push sent the PR branch by name, so it carried
what the gates never read.

## Changes in Detail

1. What the push sends is checked at the commit, not only after the session. `commit-fix` now only commits, and
   `run-fix-loop` then:
   1. refuses the fix as `:fix-head-moved` unless the commit is one commit whose only parent is the base
      (`fix-head/unpushable-commits`, from the commit object's `parent` lines), naming the commits found;
   2. runs the fix gates again on the commit's own files (`fix-head/commit-files`, the blobs as committed, so after
      any clean filter) and refuses as `:fix-commit-rejected` when one fails, or when git cannot read them;
   3. pushes that commit by its id (`fix-loop/push-fix`, through `release/push-commit!`, change 3), a plain
      push, which git refuses unless it fast-forwards the remote branch: when that branch moved forward or aside from
      the base (a graft gets past that check; see Known Limits). A branch deleted on the remote meanwhile is created
      again. Whatever a local ref names by then is not sent.

   Both refusals end the loop with their own reason, and so does a failed push (`:fix-push-failed`, with git's
   error), which main retried; the next attempt would stop at the unpushed commit anyway, as `:fix-head-moved` before
   its session. The commit stays for the operator. The gates read the commit, not the staged
   index, because a commit's id names its content from the gates to the push, while the index lock file can change
   before the commit. A process that rewrites the stored objects themselves is the exception (Known Limits).
2. How the gates read the commit. `commit-files` lists the commit's changed entries with `git diff-tree -r --raw
   --no-renames --ignore-submodules=none` and reads each by the object id the tree names, not by path: a path lookup
   can land on another entry of the same name, as when a tree holds two or, on macOS, two Unicode forms of one name.
   It reads an entry only when that object is a blob (`git cat-file -t`), so a lock file rewritten to name an
   annotated tag makes the commit unreadable: `cat-file blob` would read the blob the tag points at, while the push
   sends the tag, its message included. A gitlink, or any entry whose mode is not a file's (`fix-head/file-modes`),
   also makes the commit unreadable, whatever object it names; `--ignore-submodules=none` lists one even when a
   `.gitmodules` in the worktree marks it `ignore = all`, which hides it from `diff-tree` otherwise.
   `unpushable-commits` reads the parent from the commit object (`git cat-file commit`), which neither
   `.git/info/grafts` nor the commit-graph file changes. `fix-head` reads objects with `--no-replace-objects`, as the
   gates already did.
3. `release/push-commit!` pushes `<sha>^{commit}:refs/heads/<branch>`. Git matches a push source against local ref
   names before it reads it as an object id, so with a bare `<sha>` a process the session left running could create a
   branch named exactly the commit's id, pointing at a commit the gates did not read, and the push would send that.
   The peeled form matches no ref name. Checked against git 2.54 and 2.48: with such a branch, the bare refspec pushed
   the branch's commit and the peeled one pushed the named commit. The push runs git with `--no-replace-objects`, as
   `fix-head` reads: with replace refs on, a `refs/replace/<sha>` naming an annotated tag on another commit made the
   push send that commit.
4. The fix's push passes `--no-follow-tags`. With `push.followTags` set, it would also send annotated tags reachable
   from the commit, which a session could create on the base commit with any annotation and which no gate reads. It
   also passes `--recurse-submodules=no`: with `push.recurseSubmodules=only`, git pushes submodules only, leaves the
   branch unpushed and still succeeds, so the monitor would reply to a fix that never reached the PR.
5. `release/push-branch!` loses its git-args arity; only main's fix loop called it.
6. The gate refusal's message starts "Fix refused" in place of "Fix not committed", since the gates now also run on a
   fix that is committed. A commit id must match `release-executor.git/full-commit-id`, 40 or 64 lowercase hex digits.

## Testing Plan

1. The tests of change 1 are in `fix-loop-head-test` with a real bare origin. Most wrap one step of the fix loop
   (`check-fix`, `commit-fix`, `push-fix`, `fix-stage/commit-tree!` or `fix-stage/move-head!`) to change the worktree
   or a ref right before or after it, or replaces one (`fix-head/commit-files`, `release/push-commit!`) to make it
   fail. PR 3 applies a fix before its gates read it, so the tests that rewrite a fix file wrap the gates rather than
   `apply-fix-to-worktree`, and act after the first call only, since the loop calls `check-fix` again on the fix
   commit.
2. `one-checked-commit-is-pushed-test`: the origin's branch is one commit on the recorded head.
3. `commits-after-the-session-are-not-pushed-test`: commits that add and remove the credential after the session:
   refused as `:fix-head-moved`, naming them, and the origin is unchanged.
4. `files-changed-after-the-gates-are-not-pushed-test`: a fix file rewritten with the credential after the gates read
   it: refused as `:fix-commit-rejected`. `a-clean-filter-credential-is-not-pushed-test`: a clean filter, a program
   outside the checkout set before the session, stages the fix's own text until the first gates have run and the
   credential after: refused as `:fix-commit-rejected`, origin unchanged. The program's output changes, not the git
   config, so the test still holds once PR 7b refuses a config change before staging.
5. `a-clean-filter-syntax-error-is-not-pushed-test`: the same filter stages malformed Clojure for the fix's valid text
   once the first gates have run. Only the commit's files show it, since the syntax gate reads the checkout's files
   from disk: refused as `:fix-commit-rejected`, origin unchanged. The credential tests do not test `commit-files`
   itself, since the secrets gate also scans the commits from the base.
6. `push-sends-the-checked-commit-not-the-branch-test`: the local branch moved to a credential commit just before the
   push: the origin gets the checked commit. `the-commit-built-is-the-one-pushed-test`: right after HEAD moves to the
   fix commit, it moves on to a commit on the recorded head with the fix's tree and the credential in its message: the
   origin gets the fix commit, whose message holds no credential.
7. `a-replace-ref-does-not-hide-commits-test` and `a-graft-does-not-hide-commits-test`: commits before the fix commit,
   then a `git replace --graft` or a `.git/info/grafts` line that names the recorded head as the fix commit's parent:
   refused as `:fix-head-moved`, origin unchanged.
8. `a-commit-whose-files-cannot-be-read-is-not-pushed-test`: `fix-head/commit-files` returns nothing, as when git
   cannot read a blob: refused as `:fix-commit-rejected`, the message naming the unpushed fix commit, origin
   unchanged. `a-tag-in-place-of-a-file-is-not-pushed-test`: the index lock rewritten before the commit so the fix file
   names an annotated tag on a harmless blob, with the credential in the tag's message: refused as
   `:fix-commit-rejected` because git cannot read the commit's files, origin unchanged.
9. `commit-files-reads-each-entry-by-its-id-test`: a commit whose tree holds two entries named `fix.txt`, the second
   with the credential: `fix-head/commit-files` returns both contents.
   `commit-files-reads-an-executable-and-a-link-test`: an executable file and a symbolic link are both read.
   `commit-files-reads-a-gitlink-a-gitmodules-hides-test`: a commit with a gitlink that a `.gitmodules` in the worktree
   marks `ignore = all`, and one with a gitlink that names a blob: `commit-files` returns nothing for each.
10. `a-failed-push-is-not-reported-as-pushed-test`: the push fails: the loop ends as `:fix-push-failed`, with the
    push's error, naming the unpushed fix commit. Its stub never pushes, so its origin check cannot fail. A push
    stopped at its deadline, or interrupted, ends the same way, with `:push-outcome-unknown?` set and a message saying
    the push may have reached origin; `git-test/interrupted-host-calls-are-unknown-outcomes-test` checks that an
    interrupt with no message still gives the push an error text.
    `a-fix-made-with-head-detached-at-the-base-is-pushed-by-its-id-test`: with HEAD detached at the base, the fix
    commit reaches origin's PR branch and the local PR branch stays at the base.
11. `a-commit-a-failed-attempt-left-is-not-built-on-test` and `a-pr-branch-ahead-of-head-is-refused-test` come from
    PR 3; here their push stub is `release/push-commit!`, the push this PR makes. A second session's commit sits on
    the one left behind and is refused as `:fix-head-moved` before any push, so mutant P2 is caught by the session
    count and the commits named, not by the push stub.
12. `release-executor.git-env-test/push-commit-sends-the-named-commit-test`: the named commit is sent, not the local
    branch or a branch named exactly the commit's id; a ref name or a short id is refused; a non-fast-forward is
    rejected; with `push.followTags` no tag is sent, once the test has checked the tag exists; with
    `push.recurseSubmodules=only` the commit still reaches the remote; with a replace ref turning the commit's id into
    an annotated tag on another commit, the named commit is sent; a branch deleted on the remote is created again; a
    branch name starting with `-`, which git takes, is refused. The
    sub-test that pushes the named commit while the
    local branch names a later one runs first, while the remote is still at the base, so a push that sends nothing
    fails it.
13. `fix-loop-test/commit-fix-runs-git-with-hooks-disabled-test`: `commit-fix`, then `push-fix`, reach the origin with
    the hooks in the checkout's hooks directory never run.
14. Under babashka, the 126 test namespaces of the components this stack touches (`pr-lifecycle`, `release-executor`,
    `dag-executor`, `gate`, `cli`, `phase-software-factory` and `workflow`): 1661 tests, 7152 passing. The 3 failures
    and 3 errors fail the same way on main under babashka:
    `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a `StackOverflowError` there, and
    four `gate.format-test` `repair-format-*` tests, one of which fails two assertions. On the JVM, the 8 test
    namespaces of the changed code (`fix-loop-head-test`, `fix-loop-stage-test`, `fix-loop-test`, `controller-test`,
    release-executor's `git-env-test`, `git-test` and `release-write-redaction-test`, and
    `worktree-persist-commit-test`): 169 tests, 738 assertions, no failures or errors.
15. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), under
    babashka, all 33 killed: the fix push following tags (F2), recursing into submodules (F4), naming the commit
    without `^{commit}` (RF1), or reading through replace refs (RO2); the commit range (N1) or the fix commit's parent
    (N2) not checked; the fix commit's parents read through grafts (G1); the push sending the branch name (N3);
    committed files not gated again, rewritten (N4a) or through a clean filter (N4b); the commit's files not read
    (N4c); a committed entry that names a tag read as its blob (TG1) or looked up by path (PL1); a gitlink a
    `.gitmodules` hides not read (GL1), or one that names a blob read as that blob (GB1); an unreadable commit passing
    the gates (CU1); fix-head reading through replace refs (N5); the push running the hooks directory's hooks (H1); a
    failed push reported as pushed (N6), or under another reason (PF2); a push stopped before git finished reported as
    plainly failed (PU1), or an interrupted one so (PU2); an interrupt with no message giving no error text (IE1), or
    another exception with none (IE2); a SHA-256 commit id refused (SH1); the push taking a branch name that starts
    with `-` (VB1); an executable file (FM1) or a symbolic link (FM2) not read as a file; the refspec naming the
    branch without `refs/heads/` (RS1); the fix's id read back from HEAD (RC1). From PR 3, now that a commit step can
    fail after it commits: a base taken from the attempt's own HEAD (P1), no check before an attempt (P2), and the
    check before an attempt comparing only HEAD, not the PR branch (B3).

## Deployment Plan

No migration. After a refusal as `:fix-head-moved`, `:fix-commit-rejected` or `:fix-push-failed`, the checkout stays
as it was left, the unpushed fix commit included, and the next fix loop there stops before its first attempt until the
operator restores it, unless a push that hit its deadline or was interrupted reached origin: that refusal says the
push may have reached origin, or may still reach it after an interrupt, which stops the wait and not git, and a next
fix loop starts from origin's tip as usual. A fix push no longer sends tags, and sends the branch and no submodule
even with `push.recurseSubmodules=only`. It pushes a commit id with no `-u`, so it writes no upstream into the
checkout's config (git sets none for an id, even with `-u`); a later plain `git push` in a checkout that had no
upstream, such as the policy responder's, finds none. A fix made with HEAD detached, or on another branch, at the base
is now pushed: the branch push sent the unmoved PR branch, reported success, and left the fix unpushed. The PR branch
stays at the base locally, so the next fix loop there stops as `:fix-head-moved`.

## Security Considerations

In the default local mode the session runs with the user's own rights. Its agent can write any file the user can, so
these checks narrow what the monitor itself will run with its credentials; they do not contain the session. Governed
mode, which runs each task in a container, is the containment boundary. A process the session starts can outlive it
(see PR 4). With the commit check, the second gate run and the push by id, the file contents such a process commits or
rewrites are pushed only as the second gate run reads them, and the commit message only as `commit-fix` wrote it,
since the fix loop pushes by its id the commit it built and gated. That holds as long as no graft, commit-graph file
or pack bitmap changes what the push walks (Known Limits; PR 4c) and the stored objects hash to their ids (PR 4d, and
PR 4e for git's fast-forward check; Known Limits). A signature header the configured signing program writes is pushed
unread. The gates read file contents: a file's path name is not gated, and nor is a commit's author or committer,
which come from the git configuration and the monitor's environment. Such a process can change the configuration
before the commit, which PR 7 detects before the push and PR 7b before the commit.

## Known Limits

The push and the listing of the commits a `:fix-head-moved` refusal names still read grafts, the commit-graph file and
pack bitmaps. A process that writes the git dir can make the push send a parent the commit does not have, or, with a
commit-graph record that names another root tree for the fix commit, a tree no gate read: when the remote already
holds the commit's real tree, that push succeeds. Either way objects no gate read reach the remote, and the refusal
can name fewer commits than landed. Git's own fast-forward check before the push follows a graft too: a graft that
names origin's new tip as the fix commit's parent lets the push replace origin's tip with the fix commit, dropping
another author's commit, unless origin itself refuses non-fast-forwards. The fix loop's own check reads the parents
from the commit object, so a graft does not change what it finds, and it does not stop this push either: the fix
commit's real parent is the base. PR 4c turns these off for the push and every fix-path read.

The reads the fix path makes (`cat-file`, `diff-tree` and the gates' `diff`) do not check that the stored content
hashes to its id; the receiving side of a push does. A process that writes `.git/objects` can store other content
under an id: base's copy of a changed file holding a credential line, so the secrets gate takes the line as unchanged
while the push never sends base's copy, or a planted pack whose copy of base's blob makes a delta read one way here
and another on the remote. The second gate run then reads content the remote does not get. PR 4d
(`fix/pr-fix-verified-objects`) has the recheck read only bytes it hashed against their ids. Git's fast-forward check
before the push also reads stored commit objects: a commit stored under base's id with origin's new tip added as a
parent gets a plain push past it, and the push then replaces another author's commit on origin. PR 4d's hashing does
not cover that check; PR 4e (`fix/pr-fix-push-lease`) pushes with a lease on base's id to close it.

The programs the checkout's git configuration names still run, as on main: `core.sshCommand`, `core.gitProxy`, the
credential helpers and `core.askPass`, a remote helper a `<transport>::` URL selects, `remote.origin.uploadpack` and
`remote.origin.receivepack`, clean filters at staging, the signing program at the commit, a `core.fsmonitor` program
at staging and at `commit-files`' `diff-tree`, and, when the remote offers signed pushes, the push-signing program
(`push.gpgSign`). A hook the configuration defines (`hook.<name>.command` with `hook.<name>.event`) runs whatever
`core.hooksPath` says on git 2.54: `post-index-change` in the gates and staging, `reference-transaction` when the
commit step moves HEAD, and `pre-push` and `reference-transaction` at the fix's push, as at main's. PR 4c turns
fsmonitor off for the fix path, refuses the push while the repository's config defines a hook, and passes
`--no-signed` to the push. The configuration can also change between the session and the push. PR 7
(`fix/pr-fix-config-guard`) compares it before the push, PR 7b (`fix/pr-fix-config-guard-gates`) before the gates,
staging and the commit, and PR 8 (`fix/pr-fix-config-approval`) has an operator approve it before the fix loop runs. A
`.gitattributes` the session writes in the worktree stays allowed: it can assign git's built-in conversions, such as
`working-tree-encoding`, and the drivers the configuration defines, and the second gate run reads the committed blobs.

A tree entry with mode `040000` that names an annotated tag on a tree, or a commit, is read through it (`diff-tree`
peels it to a tree), so the gates see that tree's files; the push then fails on the entry, the loop ends as
`:fix-push-failed`, and the next fix loop stops as `:fix-head-moved`.
Nothing is pushed.

A commit the fix loop refuses after building it stays where HEAD put it: the tip of the local PR branch when HEAD
names that branch. It can hold what the gates found (`:fix-commit-rejected`) or commits they never read
(`:fix-head-moved`), and the pushes that skip these checks, run in that checkout, would send it: conflict resolution,
`mf pr respond`, the policy responder and the controller's initial PR (issue #2944). Main pushed such a commit at
once. A gate that throws while it reads the commit's files ends the loop with that exception; the commit stays,
unpushed. The pushed-fix arm of `run-fix-loop` is a multi-form `do`, now a `cond` arm where main had an `if` branch: a
helper for it calls functions of its own stratum, so the pre-commit hook's stratum autofix moves it, and then its
callers, up a layer, and fix_loop.clj would pass three layers. That needs a namespace split of its own.

## Related Issues/PRs

Part of a stack of 22 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
PRs 0 to 4 are merged; each later PR is based on the one before it. The code comes from 5cded3c14, the head of
PR #2263, with review fixes added. This is PR 4b, based on main after PR 4 (#3277).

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
9. PR 4b, `fix/pr-fix-push-checked-id`: the fix commit checked, then pushed by its id (this PR).
10. PR 4c, `fix/pr-fix-pinned-objects`: the fix's push and reads pin what a commit id names; the fix path's git
    refuses ext.
11. PR 4d, `fix/pr-fix-verified-objects`: the fix's recheck reads only objects whose bytes hash to their id.
12. PR 4e, `fix/pr-fix-push-lease`: the fix's push carries a lease on the base's id, so origin takes it only at the
    base.
13. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
14. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
15. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
16. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
17. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
18. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
19. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
20. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
21. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
22. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] New assertions fail on the base branch. The head test does not load on PR 4, which lacks `fix/push-fix`,
  `fix-head/commit-files` and `release/push-commit!`; with those stood in, `one-checked-commit-is-pushed-test` and
  `push-sends-the-checked-commit-not-the-branch-test` pass, since PR 4 pushes inside `commit-fix`, and the rest fail
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
