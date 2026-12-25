<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the fix's push carries a lease on the base's id

## Overview

PR 4e of 25 that replace PR #2263. Stacked on PR 4g (`fix/pr-fix-push-checked-objects`, #3298, merged), which pushes
the fix from a store of checked copies with base listed as shallow; this PR's base is now main. `release/push-commit!`
takes the commit the push expects origin's branch at, and pushes with
`--force-with-lease=refs/heads/<branch>:<expected>`. The fix loop passes base, the tip it pinned when it started. Git
then refuses the push ("stale info") unless origin reports the branch at base, so a branch moved, rewound or deleted
meanwhile is refused.

## Motivation

1. PR 4g's Known Limits 2: a remote branch deleted meanwhile was created again when origin advertised a ref at base.
   When the store held every object the fix reaches down to base, origin was told base is a shallow boundary, and a
   remote that takes shallow updates (`receive.shallowUpdate`) took the push and became a shallow repository at base.
2. A base commit forged to name origin's new tip as a parent: PR 4g already refuses that push, because origin's tip
   is not in the store ("fetch first"). The lease refuses it on its own too, from origin's report alone, whatever
   the store holds.
3. A remote branch moved back to a commit before base: PR 4g refused it ("fetch first"); the lease refuses it as well.

## Changes in Detail

1. `release-executor`:
   1. `push-commit!` takes `expected`, a full commit id, as a new last argument (`validate-commit-sha`), and adds
      `--force-with-lease=refs/heads/<branch>:<expected>` (`lease-arg`) to the push. Git compares the value origin
      reports for the branch with `expected` before it sends anything, and refuses the push when they differ or the
      branch is absent. A branch already at the pushed commit is reported up to date and left alone, whatever the
      lease says.
   2. At `expected` the lease turns off git's own fast-forward checks: git replaces the branch even with a commit
      that does not descend from `expected`, and even when the store lacks `expected` (a plain push's "fetch
      first"). The docstrings say so. The fix loop pushes only a commit whose one parent is base
      (`fix-head/unpushable-commits`), and passes that parent as the lease.
   3. The interface's `push-commit!` docstring names the argument.
2. `fix-loop`: `push-fix` passes `base` as the lease, and its docstring says the push is refused once the branch has
   left base.
3. `git-object`, from PR 4g's review: `object-id` feeds the digest the header (`object-header`) and then the content,
   and `loose-object` writes the two to the compressor in turn, so neither copies the object into a second array;
   `object-bytes`, used by nothing else, is gone. A read still holds `cat-file`'s whole output for the object and
   copies the content out of it (`batch-record`).

## Testing Plan

1. `fix-push-integration-test` (project):
   1. `a-branch-deleted-meanwhile-is-not-created-again-test` (new): origin's branch is deleted after the loop read
      its tip, on a remote with `receive.shallowUpdate` set and a store that holds every object the fix reaches. The
      push is refused ("stale info"), origin has no branch, and it is not a shallow repository. On PR 4g the same
      push creates the branch and makes origin shallow (mutant E1).
   2. `a-base-forged-to-reach-origin-s-tip-does-not-replace-it-test` now finds the refusal as "stale info".
   3. The other pushes pass base as the lease.
2. `git-env-test/push-commit-sends-the-named-commit-test`: each push names the tip origin holds. A lease naming
   another commit is refused ("stale info"), an abbreviated lease is refused before git runs, and a branch deleted on
   the remote meanwhile is refused and stays deleted, where it used to be created again.
3. `git-test/push-commit-needs-an-object-directory-test`, `push-config-integration-test` and
   `push-objects-integration-test` pass a lease; `fix-loop-test` reads the store from its argument position.
4. Under babashka, 128 namespaces from the components this stack touches: nearly all of `pr-lifecycle`'s, `gate`'s and
   `release-executor`'s test namespaces, and a selection from `dag-executor`, `cli`, `phase-software-factory` and
   `workflow`; 4 of them are test support namespaces. On this head with main merged: 1681 tests, 7328 passing. The 3
   failures and 3 errors fail the same way on main under babashka:
   `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a `StackOverflowError` there, and four
   `gate.format-test` `repair-format-*` tests, one of which fails two assertions. On the JVM, on this head with main
   merged, the 7 brick test namespaces of the changed code and its callers (pr-lifecycle's `git-object-test`,
   `fix-head-test`, `fix-loop-test`, `fix-loop-head-test` and `fix-loop-stage-test`, and release-executor's `git-test`
   and `git-env-test`): 112 tests, 590 assertions; and through `-M:test:integration`, the five project namespaces that
   push or read a fix's objects: 27 tests, 148 assertions. No failures or errors.
5. Mutation check, each mutant loaded over the real namespace, then the test that should catch it run, under
   babashka, on this head with main merged: all 63 killed. PR 4d's 33 and PR 4g's 23 run again except G2, G14 and
   G15, and 10 are new. E1 to E4: the push sent with no lease (E1, and E2 against `git-env-test`), a lease that is not
   a full commit id taken (E3), and the fix loop leasing the fix instead of base (E4). S1 to S6, for item 3 of the
   changes: `object-id` without the header (S1) or the content (S2), `loose-object` without the header (S3, and S6
   against a push) or the content (S4), and a header without the size (S5). G2, PR 4g's store edit run against the
   forged base commit, is not run: the lease refuses that push before the store matters, so the test cannot fail
   under it. G14 and G15 dropped the header from `loose-object`'s call to `object-bytes`, which is gone; S3 and S6
   drop the header write instead. No mutant sends a signal.

## Deployment Plan

No migration. The push adds one option; `--force-with-lease` with an explicit value needs no remote-tracking ref.

## Security Considerations

The lease narrows what the push can do: origin takes it only while its branch is at base, the commit the fix loop
measured from. It reads only origin's own report, not the local object store. What PR 4g's Security Considerations
says about the repository's config (`core.sshCommand`, `credential.helper`, the URL keys) still holds.

## Known Limits

The threat boundary is PR 4c's: a process the session left running that survived the process-group kill, runs as the
same user, and writes the repository (the worktree, the git dir, objects included, and the repository's config). Out
of scope: a process that also races the push itself, and one that changes the user's global or system git config,
credentials or the remote.

1. The lease is checked against the value origin advertises when the push starts. A branch that moves between that
   advertisement and the ref update is the remote's race; git's receive-pack checks the old value again under its ref
   lock.
2. At base, the lease turns off git's fast-forward checks, so git would replace the branch with a commit that does not
   descend from base. `push-commit!` does not check descent itself; its one production caller, the fix loop, pushes
   only a commit whose one parent is base, and leases that parent. A caller that read origin's tip again after a
   refusal and leased it would replace another author's commit; no caller does.
3. A PR branch deleted on purpose while a fix runs is not created again; the loop reports the push as failed. The
   refusal reaches the loop as `:fix/push-failed` holding git's "stale info" line; miniforge's own message does not
   say that the branch left base.
4. `validate-commit-sha`, from PR 4b, takes 40 or 64 hex digits whatever the repository's object format. In a
   SHA-256 repository git reads a 40-hex value as a ref name or an abbreviation, so a 40-hex lease there can match
   through a ref of that name. The fix loop's base comes from `git ls-remote`, which prints 64 hex digits for a
   SHA-256 origin.

## Related Issues/PRs

Part of a stack of 25 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
The code comes from PR #2263's last head, with review fixes added. This is PR 4e, stacked on PR 4g (#3298, merged).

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
    base (#3300, this PR).
14. PR 4f, `fix/pr-fix-bounded-git`: the fix path's local git calls run with a deadline, and an interrupt kills what
    they started.
15. PR 4h, `fix/pr-fix-bounded-gates`: the gates' git and pr-lifecycle's gh calls run with a deadline.
16. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
17. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
18. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
19. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
20. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
21. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
22. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
23. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
24. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
25. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] The new test fails on PR 4g: there the push creates the deleted branch and makes origin shallow (mutant E1).
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
