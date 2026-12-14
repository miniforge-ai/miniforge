<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): put role files back after a session, and stop a turn on the caller's check

## Overview

PR 2 of 17 that replace PR #2263. Based on PR 1c (`fix/pr-fix-tester-workdir`). A host session with an explicit
worktree now reads only the `.miniforge/<role>.edn` files it wrote, and its cleanup puts them back as they were,
never through a link. The implementer leaves its session checkpoint out of the files it collects, and stops a turn
when the caller's check after the session (`:execution/session-check-fn`) returns a value. These change the
artifact session and the implementer every workflow uses. No caller passes a check yet: PR 7
(`fix/pr-fix-config-guard`) passes the fix loop's config compare, and PR 10 (`fix/pr-fix-monitor-guard`) exports
the checkpoint path from the agent interface for the monitor's guard.

## Motivation

PR #2263's monitor reuses the PR's worktree for every fix. An earlier fix's `implement.edn` was read as the next
fix's result. In a repo that does not ignore `.miniforge/`, a role-file submission and the implementer's session
checkpoint stayed behind as changes the fix collected, or that left the worktree dirty. A session could replace a
role file or `.miniforge/` with a link, so putting it back wrote outside the worktree. And the implementer ran
`git status` to collect a fix before its caller could check what the session did to the git config.

## Changes in Detail

1. The implementer's session checkpoint no longer reaches a fix. After each session the implementer writes its
   Claude session id to `.miniforge/session-id` in its working directory, a path only miniforge's own repository
   ignores. In any other repository git reports it as a changed file, and the fix loop wrote, committed and pushed
   it with the fix. The path is now one public constant, `implementer.session/session-checkpoint-path`.
   `implementer.collect/collect-session-artifact` drops that one path from the files it collects, locally and in a
   capsule, and returns nil when no other file is left. Other files under `.miniforge/` are still collected. The
   filter sits in the implementer, not beside `file-artifacts`' own manifest filter, because `file_artifacts.clj`
   spans 6 layers and a commit touching it fails stratum-lint (SL003). The synthetic artifact's `:code/summary`
   ("N files collected ...") is built there and still counts the checkpoint. PR 10 (`fix/pr-fix-monitor-guard`)
   keeps the checkpoint from making the worktree dirty.
2. A session reads only the role files it wrote. `create-session!` records the modification time and size of each
   `.miniforge/<role>.edn` already in an explicit worktree (`readers/role-file-stamps`), and `run-session` skips
   a role file that still has them (`readers/stale-roles`). The monitor reuses the PR's worktree, and with
   `.miniforge/` ignored the guard passes, so the previous fix's `implement.edn` (an old `:already-implemented`, or
   old code) was read as the next fix's result, ahead of its collected files. The check covers every host session
   with an explicit worktree, so an implement repair turn that does not rewrite `implement.edn` no longer gets the
   previous turn's. Nine `with-session` tests in `artifact-session-test` and `artifact-session-error-test` wrote
   their role file before the session as a shortcut for an agent writing it; they now write it in the session
   body. `artifact_session_error_test.clj` had no stratum metadata, so a separate mechanical commit first adds what
   `stratum-lint --fix` gives it.
3. Host session cleanup puts the `.miniforge/<role>.edn` files back as they were before the session
   (`readers/restore-role-files!`, from the bytes `readers/role-file-bytes` takes in `create-session!`): a role
   file the session created is deleted, and one it rewrote gets its old bytes back. `run-session` has read them
   by then. In a repo that does not ignore `.miniforge/`, an `implement.edn` submission stayed untracked: the fix
   committed only the files it listed, and the guard then refused every later fix as `:worktree-dirty`.
   Change 2 still keeps a role file that was there before the session from being read as its result.
4. Session cleanup no longer follows a link when it puts a role file back. A session could replace
   `implement.edn`, or `.miniforge/`, with a link, so the restore wrote the saved bytes, or deleted a file, outside
   the worktree. `readers/restore-role-files!` now leaves a role file alone when any entry on its path below the
   worktree is a link (`readers/linked-entry`, read without following links) and returns those links; it writes
   through a temp file in the same directory moved over the role file (`readers/replace-file!`), which replaces a
   link rather than writing through it.
5. A role file counts as an earlier session's leftover (`readers/stale-roles`) only when both its size and time and
   its bytes are unchanged. A rewrite that kept the size and the time was taken as stale, so the session's result
   was skipped and cleanup put the old bytes back.
6. A link at `.miniforge/` or at a role file when the session starts is recorded as the link and its target
   (`fs/read-link`), and its target is never read (review thread 4893733098). `fs/regular-file?` follows links, so
   such a file was saved as its target's bytes, and a session that deleted the link had cleanup write those bytes
   back as a regular role file, where fallback collection could take them into the task artifact. Cleanup now puts
   the same link back, to the same target, when the session deleted it or put a file, a directory or another link in
   its place, or deleted all of `.miniforge/`; what the session left is deleted first, without following links,
   and a missing `.miniforge/` is made again. A repository that commits a role
   file or `.miniforge/` as a link keeps it, and its `git status` stays clean. `stale-roles` compares the records
   with `=` on their seqs, so a link record and a byte array compare without a cast.
7. The role restore follows PR 1b's config-root check: when the worktree was moved or swapped for a link since the
   session started (`config-root-moved?`), cleanup touches no role file, and returns the refusal. Without it, a
   worktree swapped for a link sent the restore into the link's target.
8. A context's `:execution/session-check-fn` is called right after each agent session, before any git command
   reads what the session wrote (`implementer.collect/session-stop`). When it returns a value, the implementer
   collects nothing, starts no recovery session, and fails the turn with `:error/session-stopped` and the check's
   result. A session can write the repository's git config, and the implementer collects its files with `git
   status` and `git diff` (`file-artifacts`), which run the fsmonitor hook and the filters the config names.
   Without a check nothing changes.

## Testing Plan

1. `implementer.collect-test`: in a temporary repository that does not ignore `.miniforge/`, a session that writes
   its checkpoint and one file collects only that file, locally and through a capsule executor; a session that
   writes only its checkpoint collects nothing.
2. `artifact-session-restore-test`: role files are put back as they were; a linked role file or a linked
   `.miniforge/` is left alone and the outside file is never touched; `replace-file!` replaces a link at its path.
   `a-committed-role-link-is-put-back-test`, through `create-session!` and `cleanup-session!`, in a repository that
   commits the link: a role file linked to an outside file and replaced by a file, `.miniforge/` linked to an outside
   directory and replaced by a directory, and a role file linked to a file in the repository and replaced by a file
   or by another link, and a role file linked to an outside file with all of `.miniforge/` deleted. In each case
   the snapshot holds exactly the link and its target, `stale-roles` counts the unchanged link as an earlier
   session's, the link and its target are the same after cleanup, the linked files keep their bytes, and `git
   status --porcelain` exits 0 with no output. `a-linked-role-directory-is-left-alone-test` adds a role file
   recorded as a link while `.miniforge/` is now a link to an outside directory: nothing is deleted or linked
   through it. `a-moved-worktree-gets-no-role-restore-test`: the worktree, with and without a role file of its
   own, swapped for a link to a directory with its own role file: that file keeps its bytes and cleanup returns
   the refusal.
3. `artifact-session-restore-test/a-role-file-rewritten-in-place-is-not-stale-test`: an untouched role file is
   stale; one rewritten with the same size and time, or with the same bytes and a new time, is not.
4. `implementer-session-check-test`: a stopped turn collects nothing, starts no recovery session, and fails with
   the check's result.
5. `artifact-session-test` and `artifact-session-error-test`: the `with-session` tests write their role file in
   the session body.
6. Every agent test namespace, with PR 1's review fixes merged in: 664 tests, 3228 assertions, 0 failures. With PR
   1b, PR 1c and the role-link fix: 677 tests, 3355 assertions, 0 failures, with main merged in.
7. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run), 10
   mutants, 9 killed here: collection after a stopping check (S1); a stopped turn that is not an error (S2) or
   gets a recovery session (S3); a role-file restore that ignores links on the path (N7) or writes through a link
   (N8); a role file judged stale by size and time alone (F3); the checkpoint collected (XC10), or a
   checkpoint-only session giving an artifact (XC10b); every role file read as this session's (XS13). Run in PR
   12, whose tests reach them: cleanup that does not put role files back (XR17), and collection after a stopping
   check through the CLI's generate-fn (S1b). Role links, 10 mutants, all killed: the snapshot reading through links
   (R1); the role restore ignoring a moved worktree (R2), or not checking a session with only role files (R3) or
   with an empty role snapshot (R9); the recorded link not put back (R4), or not put back when the session deleted
   `.miniforge/` (R7); a link the session put at the recorded path left in place (R5); a directory the session put
   at the link's path not removed (R6); a recorded link restored through another link on its path (R8); a link
   record compared as bytes (R10).

## Deployment Plan

No migration. A host session with an explicit worktree now deletes a role file it created and puts back one it
rewrote, after `run-session` has read them. A role file a session left behind before this change stays until a
session rewrites it; until then it is not read as a later session's result.

## Security Considerations

A process the session starts can outlive it. The agent CLI runs in a session of its own (`setsid`, through
`agent-processes`), but when it exits normally nothing in miniforge stops what it started. Stopping such processes
is a separate PR, `fix/agent-session-tree-on-exit`. Such a process can swap a role file for a link between the
cleanup's link check and its move. While cleanup deletes what the session left at a recorded link's path, such a
process can also swap a directory inside it for a link between the walk's check and its read of that directory,
and the delete then follows the link.

## Known Limits

The link check and the move are not one step (see Security Considerations). A session that writes through a
committed role-file link, rather than replacing it, leaves the link's target changed: cleanup never writes through
a link, so it does not put that target back, as on main. Putting back a target inside the repository is a follow-up
after this stack, issue #2849. Reading the session's role files follows links, as on main: a role file the session
itself
replaced with a link is read through it (`read-worktree-artifact`), and so is a file fallback collection takes.
`stale-roles` compares a link's record and its target's time and size, not the target's bytes, so a rewrite
through the link that keeps the size and the time counts as an earlier session's file. Miniforge itself writes no
role file; its session setup writes no agent CLI config file through a
link (`linked-config?`, PR 1), and PR 2b keeps the implementer's session checkpoint from being written through
one. Capsule sessions do not restore their
role files. This PR's review found four ways the session check could be bypassed or ignored: a `false` result, a
second call, a recovery session it stopped, and the phase's curator. PR 2b (`fix/pr-fix-session-check-once`) fixes
them. Main has no session check at all.

## Related Issues/PRs

Part of a stack of 17 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR
budget. Each PR is based on the one before it; the code comes from PR #2263's head, 5cded3c14, with review fixes
added. This is PR 2.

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
10. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read
    (library).
11. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the commit and
    push.
12. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its
    config.
13. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are
    digested.
14. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix
    lock.
15. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
16. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
17. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and
    --approve-config.

## Checklist

- [x] New assertions fail on the base branch
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
