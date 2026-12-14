<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): put role files back after a session, and stop a turn on the caller's check

## Overview

PR 2 of 18 that replace PR #2263. PR 1c merged as #2932 (5b2e27aac), so this PR is now based on main. A host session
with an explicit worktree now puts its `.miniforge/<role>.edn` files back as they were before the session, never
through a link. The implementer leaves its session checkpoint out of the files it collects, and stops a turn when
the caller's check after the session (`:execution/session-check-fn`) returns a value. These change the artifact
session and the implementer every workflow uses. No caller passes a check yet: PR 7 (`fix/pr-fix-config-guard`)
passes the fix loop's config compare, and PR 10 (`fix/pr-fix-monitor-guard`) exports the checkpoint path from the
agent interface for the monitor's guard. Which role files a session wrote is now decided by main's #2939; this PR's
own check for that was dropped when main was merged in (change 2).

## Motivation

PR #2263's monitor reuses the PR's worktree for every fix. An earlier fix's `implement.edn` was read as the next
fix's result; main's #2939 now fixes that. In a repo that does not ignore `.miniforge/`, a role-file submission and
the implementer's session checkpoint stayed behind as changes the fix collected, or that left the worktree dirty. A
session could replace a role file or `.miniforge/` with a link, so putting it back wrote outside the worktree. And
the implementer ran `git status` to collect a fix before its caller could check what the session did to the git
config.

## Changes in Detail

1. The implementer's session checkpoint no longer reaches a fix. After each session the implementer writes its
   Claude session id to `.miniforge/session-id` in its working directory, a path only miniforge's own repository
   ignores. In any other repository git reports it as a changed file, and the fix loop wrote, committed and pushed
   it with the fix. The path is now one public constant, `implementer.session/session-checkpoint-path`.
   `implementer.collect/collect-session-artifact` drops that one path from the files it collects, locally and in a
   capsule, and returns nil when no other file is left. Other files under `.miniforge/` are still collected. Main's
   #2929 made `collect-session-artifact` collect a failed call's files only when the session wrote some
   (`collect-written-artifact`); the merge keeps that rule after the session check, and drops the checkpoint from
   either artifact. The filter sits in the implementer, not beside `file-artifacts`' own manifest filter, because
   `file_artifacts.clj` spans 6 layers and a commit touching it fails stratum-lint (SL003). The synthetic artifact's
   `:code/summary` ("N files collected ...") is built there and still counts the checkpoint. PR 10
   (`fix/pr-fix-monitor-guard`) keeps the checkpoint from making the worktree dirty.
2. Dropped in the merge of main: this PR's own check for which role files a session wrote. Main's #2939 reads each
   role file's content before and after the session and parses only those that changed
   (`readers/session-written-roles`), on host and capsule sessions. This PR had recorded each role file's time and
   size in `create-session!` (`readers/role-file-stamps`) and skipped the ones still unchanged
   (`readers/stale-roles`). The merge drops `role-file-stamps`, `stale-roles`, `create-session!`'s
   `:pre-session-role-files`, the arguments this PR added to `collect-worktree-artifacts` and
   `any-worktree-files-exist?` (#2939 removed both), the test of `stale-roles`
   (`a-role-file-rewritten-in-place-is-not-stale-test`), and the `stale-roles` assertion in
   `a-committed-role-link-is-put-back-test`. Nine `with-session` tests in `artifact-session-test` and
   `artifact-session-error-test` wrote their role file before the session as a shortcut for an agent writing it;
   this PR and #2939 both changed them to write it in the session body, and the merge keeps this PR's `writing-plan`
    helper.
3. Host session cleanup puts the `.miniforge/<role>.edn` files back as they were before the session
   (`readers/restore-role-files!`, from the bytes `readers/role-file-bytes` takes in `create-session!`): a role file
   the session created is deleted, and one it rewrote gets its old bytes back. In a repo that does not ignore
   `.miniforge/`, an `implement.edn` submission stayed untracked: the fix committed only the files it listed, and
   the guard then refused every later fix as `:worktree-dirty`. `run-session` calls `cleanup-session!` in its
   `finally`, after #2939's second read (`read-roles`), so a restored file never reads as written. Only host
   sessions restore: `create-capsule-session!` records no role files, and `role-file-bytes` reads the host's file
   system. A role file the snapshot cannot read is recorded as `::unread`, logged (`:warn/role-file-unread`) and left
   alone at cleanup; the read's exception had made `create-session!` fail, so the turn failed before its session ran
   (pre-push review). After Copilot's review of cc488632d, the snapshot reads attributes without following links, so
   only a missing path counts as no file; a path it cannot read (under a `.miniforge/` with no search permission) and
   a directory are recorded as `::unread` too. Cleanup deletes a directory at a role file path without following
   links. It deletes a regular file with no original, or one it cannot read, without reading it; the saved bytes
   then go to a new file, which does not take the unreadable file's mode (`replace-file!` copies the mode of a file
   it replaces).
4. Session cleanup no longer follows a link when it puts a role file back. A session could replace `implement.edn`,
   or `.miniforge/`, with a link, so the restore wrote the saved bytes, or deleted a file, outside the worktree.
   `readers/restore-role-files!` now leaves a role file alone when any entry on its path below the worktree is a
   link (`readers/linked-entry`, read without following links) and returns those links; it writes through a temp
   file in the same directory moved over the role file (`readers/replace-file!`), which replaces a link rather than
   writing through it.
5. A link at `.miniforge/` or at a role file when the session starts is recorded as the link and its target
   (`fs/read-link`), and `role-file-bytes` never reads its target (review thread 4893733098). `fs/regular-file?`
   follows links, so such a file was saved as its target's bytes, and a session that deleted the link had cleanup
   write those bytes back as a regular role file, where fallback collection could take them into the task artifact.
   Cleanup now puts the same link back, to the same target, when the session deleted it or put a file, a directory
   or another link in its place, or deleted all of `.miniforge/`; what the session left is deleted first, without
   following links, and a missing `.miniforge/` is made again. A repository that commits a role file or
   `.miniforge/` as a link keeps it, and its `git status` stays clean.
6. The role restore follows PR 1b's config-root check: when the worktree was moved or swapped for a link since the
   session started (`config-root-moved?`), cleanup touches no role file, and returns the refusal. Without it, a
   worktree swapped for a link sent the restore into the link's target.
7. A context's `:execution/session-check-fn` is called right after each agent session, before any git command reads
   what the session wrote (`implementer.collect/session-stop`). When it returns a value, the implementer collects
   nothing, starts no recovery session, and fails the turn with `:error/session-stopped` and the check's result. A
   session can write the repository's git config, and the implementer collects its files with `git status` and `git
   diff` (`file-artifacts`), which run the fsmonitor hook and the filters the config names. Without a check nothing
   changes.

## Testing Plan

1. `implementer.collect-test`: in a temporary repository that does not ignore `.miniforge/`, a session that writes
   its checkpoint and one file collects only that file, locally and through a capsule executor; a session that
   writes only its checkpoint collects nothing.
2. `artifact-session-restore-test`: role files are put back as they were; a linked role file or a linked
   `.miniforge/` is left alone and the outside file is never touched; `replace-file!` replaces a link at its path.
   `a-committed-role-link-is-put-back-test`, through `create-session!` and `cleanup-session!`, in a repository that
   commits the link: a role file linked to an outside file and replaced by a file, `.miniforge/` linked to an
   outside directory and replaced by a directory, and a role file linked to a file in the repository and replaced by
   a file or by another link, and a role file linked to an outside file with all of `.miniforge/` deleted. In each
   case the snapshot holds exactly the link and its target, the link and its target are the same after cleanup, the
   linked files keep their bytes, and `git status --porcelain`, with the host's global excludes off, exits 0 with no
   output; the setup's git commands must exit 0.
   `a-linked-role-directory-is-left-alone-test` adds a role file recorded as a link while `.miniforge/` is now a
   link to an outside directory: nothing is deleted or linked through it.
   `a-moved-worktree-gets-no-role-restore-test`: the worktree, with and without a role file of its own, swapped for
   a link to a directory with its own role file: that file keeps its bytes and cleanup returns the refusal.
   `an-unreadable-role-file-is-left-alone-test`: a role file with mode 000 is recorded as unread, and after cleanup
   it has its mode and bytes (skipped when the test runs as a user that reads every file).
   `a-session-without-a-worktree-records-no-role-files-test`: a session with no worktree records no role files.
   `a-role-file-the-snapshot-cannot-reach-is-left-alone-test`: `.miniforge/` at mode 000 during the snapshot,
   restored by the session: the role file keeps its bytes. `a-role-file-made-unreadable-is-still-put-back-test`: a
   role file the session writes and sets to mode 000 is deleted when there was none, and gets the saved bytes back
   when there was one, readable. `a-directory-at-a-role-file-path-test`: a saved role file the session replaced with
   a directory comes back, a directory the session created is deleted, and one from before the session is kept; a
   link in that directory to an outside directory is deleted, not followed. The
   mode 000 tests check nothing when run as a user that reads every file.
3. `artifact-session-restore-test/a-session-role-file-is-read-before-it-is-put-back-test`: a session that rewrites
   an earlier `implement.edn` gets the new file in `:worktree-artifacts`, and cleanup then puts the old bytes back.
4. `implementer-session-check-test`: a stopped turn collects nothing, starts no recovery session, and fails with the
   check's result. `the-check-is-called-after-the-session-test`: a check that stops only once the session's LLM call
   has run still stops the turn, with nothing collected and no recovery.
5. `artifact-session-test` and `artifact-session-error-test`: the `with-session` tests write their role file in the
   session body. `artifact-session-error-test/with-session-warn-when-both-absent-test` starts with a `plan.edn` from
   before the session: it is not in `:worktree-artifacts`, and the no-artifact warning still prints.
6. `cursor-refusal-terminal-test/a-refused-role-returns-the-refusal-test` (PR 1b) writes its role files once the
   session has started, inside the refusal check, so they read as written (`session-written-roles`) and only the
   refusal keeps them unread.
7. Every agent test namespace, with PR 1's review fixes merged in: 664 tests, 3228 assertions, 0 failures. With PR
   1b, PR 1c and the role-link fix: 677 tests, 3355 assertions, 0 failures, with main merged in. With main merged in
   (through e1f4133cb) and #2939's check taken: 694 tests, 3483 assertions, 0 failures. After the pre-push review's
   fixes: 697 tests, 3496 assertions, 0 failures. After Copilot's review of cc488632d: 700 tests, 3506 assertions, 0
   failures.
8. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), rerun after
   the merges of main, 17 mutants, all killed: collection after a stopping check (S1); a stopped turn that is not an
   error (S2) or gets a recovery session (S3); a role-file restore that ignores links on the path (N7b) or writes
   through a link (N8); the checkpoint collected (XC10), or a checkpoint-only session giving an artifact (XC10b);
   cleanup putting role files back before `run-session` reads them (XO1); the snapshot reading through links (R1);
   the role restore ignoring a moved worktree (R2), or not checking a session with only role files (R3) or with an
   empty role snapshot (R9); the recorded link not put back (R4); a link the session put at the recorded path left
   in place (R5); a directory the session put at the link's path not removed (R6); the recorded link not put back
   when the session deleted `.miniforge/` (R7); a recorded link restored through another link on its path (R8). Run
   in PR 12, whose tests reach it: collection after a stopping check through the CLI's generate-fn (S1b). Dropped
   with `stale-roles`: F3, XS13, R10, XS14 and XS15. Pre-push review fixes, 7 mutants, all killed: an
   unreadable role file failing the session (U1); role files recorded with no worktree (W1); the check called before
   the session (T1); cleanup that puts no role file back (XR17b, which
   `a-session-role-file-is-read-before-it-is-put-back-test` now reaches, so it no longer waits for PR 12);
   `run-session` reading the session and the worktree after a refusal (N1), or the worktree alone (N1d), against
   item 6's test; and R1 again, as `role-file-bytes` changed. `restore-role-file!`'s explicit skip of an unread
   record is mutated as V6 below. The review
   also reported no test of the failed-call branch's checkpoint removal; that branch calls the same `written` thunk
   that XC10b covers, so no test was added. It reported the restore's write (`replace-file!`) untested;
   `role-files-are-put-back-test` rewrites a role file and gets the saved bytes back through it. Three docstrings that
   said a role file outlives its session, or named the PR monitor's check, were corrected. Copilot review fixes, 11
   mutants, all killed: a failed read throwing out of the snapshot (U1, replacing the earlier U1); a path the
   snapshot cannot read recorded as no file (V1); a file read before it is deleted (V2); an unreadable file with
   saved bytes read instead of deleted (V3), or caught and replaced, keeping its mode 000 (V3b); a directory at a
   role file path not deleted (V4), or deleted following links (V7); a directory from before the session recorded
   as no file (V5); a path recorded as unread restored anyway (V6); the snapshot following a link at `.miniforge/`
   (R1a) or at the role file (R1b), replacing R1.

## Deployment Plan

No migration. A host session with an explicit worktree now deletes a role file it created and puts back one it
rewrote, after `run-session` has read them. A role file a session left behind before this change is
now kept: cleanup puts back what was there when each session started. In a repository that does not ignore
`.miniforge/`, such a file has to be removed by hand once.

## Security Considerations

A process the session starts can outlive it. The agent CLI runs in a session of its own (`setsid`, through
`agent-processes`), but when it exits normally nothing in miniforge stops what it started. Stopping such processes
is a separate PR, `fix/agent-session-tree-on-exit`. Such a process can swap a role file for a link between the
cleanup's link check and its move. It can also swap `.miniforge/` for a link to an outside directory between that
check and the delete of a directory at a role file path; the delete then follows that link. While cleanup deletes
what the session left at a recorded link's path, such a
process can also swap a directory inside it for a link between the walk's check and its read of that directory, and
the delete then follows the link.

## Known Limits

The link check and the move are not one step (see Security Considerations). A session that writes through a
committed role-file link, rather than replacing it, leaves the link's target changed: cleanup never writes through a
link, so it does not put that target back, as on main. Putting back a target inside the repository is a follow-up
after this stack, issue #2849. Reading role files follows links, as on main: #2939's check reads every role file
before and after the session through any link on its path, and `read-worktree-artifact` reads the ones the session
wrote the same way; only the restore snapshot (`role-file-bytes`) does not. Miniforge itself writes no role file;
its session setup writes no agent CLI config file through a link (`linked-config?`, PR 1), and PR 2b keeps the
implementer's session checkpoint from being written through one. Capsule sessions do not restore their role files:
`create-capsule-session!` records none, and `role-file-bytes` reads the host's file system. #2939's check of which
role files a session wrote covers capsule sessions too. This PR's review found four ways the session check could be
bypassed or ignored: a `false` result, a second call, a recovery session it stopped, and the phase's curator. PR 2b
(`fix/pr-fix-session-check-once`) fixes them. Main has no session check at all. A role file or `.miniforge/` that
the session replaced with a link is left in place, and `restore-role-files!` returns those links, but
`cleanup-session!` reports nothing: in a repository that does not ignore `.miniforge/`, the worktree stays dirty and
PR 10's guard refuses the next fix. A role path the snapshot could not read is left alone at cleanup; under a
`.miniforge/` with no search permission that is every role, so a role file the session creates there stays. Restore
failures are silent: a directory the session left at a role file path with contents cleanup cannot read or delete
stays, partly deleted; a `.miniforge/` the session replaced with a regular file stays, and the saved role files are
not put back; a fifo the session left is kept. On JDK 21 every role under a `.miniforge/` that is a regular file is
recorded as unread, where a newer JDK reports no file.

## Related Issues/PRs

Part of a stack of 18 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR
budget. Each PR is based on the one before it; the code comes from PR #2263's head, 5cded3c14, with review fixes
added. This is PR 2. Main's #2939 (a session reports only the role files it wrote) replaces this PR's own check of
that, and main's #2929 changed `collect-session-artifact` (changes 1 and 2).

1. PR 0, `refactor/pr-fix-recovery-strata`: the hook's stratum autofix of submission_recovery.clj, alone.
2. PR 1, `fix/pr-fix-agent-config-files`: agent CLI config files restored byte for byte, never through a link.
3. PR 1b, `fix/pr-fix-cursor-launch-dir`: Cursor runs only where a session installed its allowlist; calls outside a
   session refuse it.
4. PR 1c, `fix/pr-fix-tester-workdir`: the tester's agent CLI starts in the task worktree.
5. PR 2, `fix/pr-fix-agent-role-files`: role files put back after a session; the caller's check after each session
   (this PR).
6. PR 2b, `fix/pr-fix-session-check-once`: the session check runs once per session and any result stops the turn; no
   curator for it.
7. PR 3, `fix/pr-fix-gates-and-head`: fix gates read the PR worktree; a session that moves HEAD is refused.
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
