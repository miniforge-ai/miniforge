<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the fix's push and reads pin what a commit id names; the fix path's git refuses ext

## Overview

PR 4c of 24 that replace PR #2263. It follows PR 4b (`fix/pr-fix-push-checked-id`, #3286), which checks the fix commit
and pushes it by its id; PR 4b is merged, so this PR's base is main. One definition, `release/pinned-object-args` with
`release/pinned-object-env`, turns off four git switches that change what an object id names, or which objects a walk
from it reaches, without changing the id: replace refs, grafts, the commit-graph file and pack bitmaps (`.git/shallow`
and alternates stay on; see Known Limits). The fix's push, the fix loop's reads of the commit (`fix-head`) and the
commit step (`fix-stage`) all run with it, so they see one set of objects. The fix path's git and the task worktree's
persist calls also refuse the `ext::` transport, and the fix path's git runs no fsmonitor hook. The fix's push is
refused while the repository's own config defines a hook, which runs whatever `core.hooksPath` says, and runs no
signing program.

Main releases on every green push, so this PR ships alone; it keeps main's exposure the same or narrows it: it only
adds git options and refusals to calls PR 4b and main already make.

## Motivation

PR 4b pushes the commit its gates read, by its id. An id names one object, but git has switches that change what it
reads for that id, or which objects a walk from it reaches, while the id stays the same. A process the session left
running that can write the git dir can set any of them, so the push could send objects the gates never read. Fixing
each switch where a review found it left the others open; this PR puts them in one place, used by the push and the
reads, and tests them as a set.

## Changes in Detail

1. `release/pinned-object-args` is `--no-replace-objects -c core.commitGraph=false -c pack.useBitmaps=false -c
   advice.graftFileDeprecated=false`, and `release/pinned-object-env` is `GIT_GRAFT_FILE=/dev/null`. Each was checked
   against git 2.54 and 2.48 (`push-commit-sends-only-the-commit-s-own-parents-test`) with the fix commit given a
   second parent the gates do not read:
   1. a replace ref (`refs/replace/<sha>`, made with `git replace --graft`): `--no-replace-objects`, which also sets
      `GIT_NO_REPLACE_OBJECTS` for git's own child processes;
   2. a `.git/info/grafts` line: `GIT_GRAFT_FILE=/dev/null`. The advice option keeps git's grafts-deprecation advice,
      which git prints whenever it reads a graft file, `/dev/null` included, out of a failed push's error;
   3. a rewritten commit-graph file: `core.commitGraph=false`. The file also records each commit's root tree, which a
      revision walk and `git diff <commit>` take from it in place of the commit object;
   4. a pack bitmap written while a graft gave the commit that parent, after the graft was removed:
      `pack.useBitmaps=false`.

   Without the definition, the push sent the second parent for a graft, the commit-graph file and a bitmap. A replace
   ref changed only git's own history walk: `pack-objects` ignores replace refs by itself, and the push's
   `--no-replace-objects` matters to how it resolves `<sha>^{commit}` (PR 4b's named-commit test).
2. `release/push-commit!` runs with the definition, in place of PR 4b's `--no-replace-objects` alone.
   `fix-head/git-out`, through which the fix loop reads HEAD, the commit, its parents, the commits it names and its
   files, runs with it in place of `--no-replace-objects` alone, so no graft, commit-graph file or bitmap shortens the
   list of commits a `:fix-head-moved` refusal at the commit names (a `.git/shallow` line still can; Known Limits).
   Every `fix-stage` git call but the one that finds the git dir, so staging and the commit steps, runs with it too
   (`fix-stage/fix-git-args`), so HEAD's tree is the one the push sends.
3. Every fix-path git call that reads the index or reaches a remote (`git-dir/hooks-disabled-args`) and the task
   worktree's persist calls (`worktree/hook-free-git-args`) pass `-c protocol.ext.allow=never`, as the gates do since
   change 4 of PR 3 (`fix/pr-fix-gates-and-head`), so an `ext::` remote or `insteadOf` rule never runs its command,
   whatever the configuration allows. `git-dir/hooks-disabled-args` also passes `-c core.fsmonitor=false` next to `-c
   core.hooksPath=/dev/null`, so the fix loop's commit, push and reads run no fsmonitor hook the configuration names,
   and its `ls-files` reads the index with them. The persist calls reach a remote only to fetch objects a partial
   clone lacks, and the option covers that fetch too.
4. The `ls-remote` that pins the PR branch's tip before any session (`fix-head/remote-tip`) passes these args through
   `release/remote-branch-sha!`, which takes optional git args; the release path passes none, as before. Three other
   callers get the new options too: the policy responder's git calls (`policy-eval.git/git-sh`, its add, commit and
   push), the review monitor's (`review-scheduler/git-sh`: `fetch origin pull/<n>/head`, `worktree add` and `worktree
   remove`) and the workflow release's staging (`workflow.release/stage-files!`, through
   `pr-lifecycle/hooks-disabled-git-args`). All three now run no fsmonitor and refuse `ext::`.
5. Git 2.54 runs a hook the configuration defines (`hook.<name>.command` with `hook.<name>.event`) whatever
   `core.hooksPath` says, and no option turns every such hook off. During the push one can run on
   `reference-transaction`, as the push updates the remote-tracking ref, with the push's environment: the fix's push
   passes no token of its own (`fix-loop/push-fix` gives nil), so that is the monitor's environment, with any
   credential the operator set in it. `release/push-commit!` lists the configuration first (`git config --list
   --show-scope --name-only -z`, includes followed) and refuses to push while the repository's own scopes, local and
   worktree, define a hook command, event or enabled key (`release-executor.git/config-hooks-failure`), a hook with no
   name (`hook.command`) included; a hook from the user's global or system config, or the command line, does not stop
   it. An event or enabled key alone also stops it, since the command could come from another scope, and so does a
   listing git cannot produce. The listing runs through `release-executor.shell/run-bounded` with a 30-second deadline
   (`release-executor.git/config-list-timeout-ms`): the configuration, or a file it includes, can be a FIFO no process
   writes, and git would wait on it with no end. A listing stopped at its deadline, or interrupted, refuses the push
   with a message that says which; an interrupt also sets the thread's interrupt flag again. Neither refusal carries
   `:timed-out?` or `:interrupted?`, which on a push result mean the push may have reached origin (`fix-loop/push-fix`
   reports such a push as of unknown outcome): no push has started. The push also passes `--no-verify`, so a pre-push
   hook from a hooks directory does not run when a caller leaves `core.hooksPath` alone. `--no-verify` also skips a
   pre-push hook the user's global or system config defines.
6. The push passes `--no-signed`, so `push.gpgSign` set in the configuration does not run the signing program when the
   remote offers signed pushes.

## Testing Plan

1. `release-executor.push-objects-integration-test/push-commit-sends-only-the-commit-s-own-parents-test` tests the
   definition as a set.
   For each of a replace ref, a graft, a rewritten commit-graph file and a pack bitmap, it gives the fix commit a
   second parent, then checks that git's history walk sees it, that a walk with the definition does not, and that the
   push does not send it. The walk assertion carries the replace ref, a graft and the commit-graph file, and the push
   assertion a graft, the commit-graph file and the bitmap: a plain walk reads no bitmap, and `pack-objects` ignores
   replace refs. `push-objects-integration-test/push-commit-sends-the-commit-s-own-tree-test`: the fix commit's real
   tree is one the remote holds, and its commit-graph record names a tree with a credential blob: the push succeeds and
   the remote has no such blob, while git's own push of the same commit to a second remote sends it.
2. `release-executor.git-env-test/push-commit-sends-the-named-commit-test`: a rejected non-fast-forward push's error
   has no graft hint. In `release-executor.push-config-integration-test`:
   1. `push-commit-runs-no-pre-push-hook-or-signer-test`: a pre-push hook in the hooks directory the repository's
      config names, which exits 1, does not run and the push succeeds. With `push.gpgSign=true`, a signing program
      that writes a marker and exits 1, and a remote that offers signed pushes (`receive.certNonceSeed`), the push
      succeeds and the marker is absent.
   2. `push-commit-refuses-a-config-that-defines-hooks-test`: with `hook.marker.command` and
      `hook.marker.event=reference-transaction` in the repository's config, the push is refused, naming the key, the
      hook's marker file is never written and the remote is unchanged. A hook key given with `-c` (`hook.cl.command`),
      outside the repository's config, does not stop the push. A hook in the worktree's own config
      (`extensions.worktreeConfig`), in a file the config includes, a hook with no name (`hook.command` and
      `hook.event`), an enabled key alone or an event key alone is refused, naming the key. Git itself refuses a push
      when an event key has no command, naming the key, so for that case the test also checks the push's own
      message.
   3. `push-commit-refuses-a-config-it-cannot-list-test`: a config listing that fails, or cannot start (its
      `run-bounded` redefined), stops the push with the listing's error text, and no push starts after a start
      failure. An interrupt during the listing refuses the push with the interrupted listing's message and no
      `:interrupted?`, starts no push, and sets the interrupt flag again. The remote branch never moves.
   4. `push-commit-refuses-a-config-that-includes-a-fifo-test`: with `include.path` naming a FIFO no process writes and
      a 1-second deadline, the push is refused with the deadline's message and no `:timed-out?`, and the remote branch
      never moves. If the push has not returned after 30 seconds the test opens the FIFO itself, so a listing with no
      deadline fails the test instead of hanging it.
3. `fix-loop-head-test/a-graft-does-not-hide-commits-test`: commits before the fix commit, hidden by a
   `.git/info/grafts` line naming the recorded head as its parent: the refusal names the hidden commits.
4. `pr-lifecycle.fix-git-integration-test/commit-fix-reads-head-without-replace-refs-test`: a replace ref gives HEAD
   an empty tree and the index is emptied to match it: the fix is refused as `:stage-failed` and HEAD stays. On PR 4b
   staging reads the empty tree, and the fix commit drops the files HEAD holds.
   `pr-lifecycle.fix-git-integration-test/commit-fix-runs-no-fsmonitor-the-config-names-test`: with `core.fsmonitor`
   naming a program that writes a marker and exits 1, the fix is committed and the marker is absent. Then `git status`
   in the same repository runs the program, so the marker was absent because the fix path ran none, not because the
   program could not run. On PR 4b the fix path runs it.
5. `pr-lifecycle.fix-git-integration-test/an-ext-remote-never-runs-test`: with `protocol.ext.allow=always` in the
   checkout and an `ext::` origin, an `ls-remote` through `fix-head/git-out`, the fix loop's `ls-remote` through
   `fix-head/remote-tip` as the fix loop pins the tip, and the fix's push (`fix-loop/push-fix`) fail, and the command
   has not run after each call. `git-change-test`
   and `worktree-persist-commit-test` check that the gate's and the persist commit's git calls carry the option.
6. Every test this PR adds is a project test under `projects/miniforge/test`, which `bb test:integration` runs, since
   the standards' polylith rule puts a test of 100 ms or more in a project and each of these builds real repositories:
   `release-executor.push-config-integration-test`, `release-executor.push-objects-integration-test` and
   `pr-lifecycle.fix-git-integration-test`, with their repository setup in one namespace,
   `ai.miniforge.git-repo-fixtures`. Under babashka each of their tests takes 0.3 to 2.8 seconds on this machine, more
   under load. The three brick tests this PR changes, `push-commit-sends-the-named-commit-test`,
   `a-graft-does-not-hide-commits-test` and `persist-commit-disables-signing-test`, gain one assertion each and stay
   where main has them; the first two take over 100 ms on main too.
7. Under babashka, 126 namespaces from the components this stack touches: nearly all of `pr-lifecycle`'s, `gate`'s and
   `release-executor`'s test namespaces, and a selection from `dag-executor`, `cli`, `phase-software-factory` and
   `workflow`; 4 of them are test support namespaces. 1661 tests, 7155 passing. The 3 failures and 3 errors fail the
   same way on main under babashka: `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a
   `StackOverflowError` there (for that run, one head-test throw of `AccessDeniedException`, which babashka cannot
   build either, is swapped for `IOException`), and four `gate.format-test` `repair-format-*` tests, one of which
   fails two assertions. On the JVM, the 9 test namespaces of the changed code (`fix-loop-head-test`,
   `fix-loop-stage-test`, `fix-loop-test`, `controller-test`, `policy-eval-responder-test`, release-executor's
   `git-env-test`, `git-test` and `release-write-redaction-test`, and `worktree-persist-commit-test`): 190 tests, 812
   assertions, no failures or errors. The three project test namespaces, through the miniforge project's test aliases
   as `bb test:integration` runs them: 9 tests, 66 assertions, no failures or errors. They pass under babashka too.
8. Mutation check (each mutant loaded over the real namespace, then the test that should catch it run, the project
   tests from `projects/miniforge/test`), under babashka, 33 of 34 killed: the definition without
   `--no-replace-objects` (RO2), `GIT_GRAFT_FILE` (GE0), `core.commitGraph=false` (CG1) or `pack.useBitmaps=false`
   (BM1), or printing git's graft hint (AD1); the push reading root trees from the commit-graph file (CG2); the push
   without `pinned-object-env` (GR1); `fix-head` without the definition's args (N5) or its environment (GF1); staging
   and the commit without its args (RO1); the task worktree's git (H13c), the fix path's git (H13) without
   `protocol.ext.allow=never`, or the fix's push without the fix path's git args, `protocol.ext.allow=never` among
   them (X1); the fix loop's `ls-remote` without the fix path's git args (H13d); the push not checking the
   configuration for hooks (CH1), a hook from any configuration scope stopping it (CH2), a hook in the worktree's
   config not counted (CH3), an event key alone not counted (CH4), a config git cannot list taken as hook-free (CH5),
   a hook with no name (CH6) or an enabled key (CH7) not counted, the push running a pre-push hook (NV1) or a
   push-signing program (NS1); the config listing run through `exec!`, with no deadline (CH8), an interrupted listing
   not setting the interrupt flag again (CH9) or reported as an unreadable config (CH10), a listing stopped at its
   deadline reported as an unreadable config (CH11), a listing that cannot start (CH14) or an interrupted one (CH15)
   taken as hook-free, or a refused listing marked as a push of unknown outcome after a deadline (CH12) or an
   interrupt (CH13); `fix-head`'s git without the fix path's args (EX1); the fix path's git without
   `core.fsmonitor=false` (R9a). Mutant FE1, the commit step without `pinned-object-env`, survives: grafts change a
   commit's parents in a history walk, and the commit step walks no history, so no test can tell. It stays so that
   every fix-path git call reads objects one way.

## Deployment Plan

No migration. A fix-path git call in a checkout whose config sets `core.fsmonitor` no longer starts that program, and
one whose remote or `insteadOf` rule uses `ext::` fails, the review monitor's fetch included. A fix is not pushed from
a checkout whose own config defines a hook (`hook.<name>.command`, `.event` or `.enabled`, or `hook.command`); the
refusal names the keys. The check needs `git config --show-scope`, git 2.26 or later: on an older git every fix push
is refused as unreadable config. A fix push is also refused when listing the configuration takes more than 30 seconds.
A pre-push hook from the user's global or system config no longer runs at the fix's push, and nor does a
`push.gpgSign` signing program; a remote that requires signed pushes rejects the fix's push.

## Security Considerations

In the default local mode the session runs with the user's own rights; see PR 4 and PR 4b. This PR narrows what a
process the session left running can change in what is pushed, within the boundary under Known Limits.

## Known Limits

The threat boundary. These checks defend against a process the session left running that survived the
process-group kill, runs as the same user, and writes the repository: the worktree, the git dir (the index and its
lock, refs, objects, and `info/` files such as grafts) and the repository's config. Out of scope: a process that also
races the push itself, for example by rewriting objects while `git push` reads them, and one that changes the user's
global or system git config, credentials or the remote. The review of this PR checks the code against that boundary.

Within it, these stay on, by choice:

1. `.git/shallow`. A shallow file can only remove parents, so a push from it sends fewer objects or the remote rejects
   it; it cannot add an object. Turning it off would break pushes from shallow clones. A shallow line naming the fix
   commit does shorten the walk that lists the commits a `:fix-head-moved` refusal names (and `fix-head/new-commits`),
   so that list can leave out commits that landed; the refusal itself reads the parents from the commit object.
2. Alternates (`objects/info/alternates`). They supply objects, and git reads a forged copy from them as it reads
   one from the repository's own object store: `cat-file` and `pack-objects` do not check stored content against its id.
   PR 4d (`fix/pr-fix-verified-objects`) has the recheck hash every object it reads, wherever git found it. A forged
   copy of the base commit, stored under the base's id with origin's new tip added as a parent, also gets the push past
   git's fast-forward check, which walks the fix commit's history through stored objects: the push then replaces
   another author's commit on origin, unless origin refuses non-fast-forwards (git 2.54, with this PR's push args).
   PR 4d does not change that check; PR 4e (`fix/pr-fix-push-lease`) pushes with a lease on the base's id to
   close it.
3. Configuration the push reads, such as `remote.origin.pushurl`, `url.<base>.insteadOf` and `push.*`, and the
   `GIT_CONFIG_GLOBAL`, `GIT_CONFIG_SYSTEM` and `GIT_CONFIG_NOSYSTEM` in the monitor's environment (the fix path
   removes `GIT_CONFIG_PARAMETERS` and `GIT_CONFIG_COUNT`). Some of it runs a program at the push with the fix path's
   args: `remote.origin.receivepack`, `core.sshCommand` for an ssh remote, `core.gitProxy`, the credential helpers and
   `core.askPass`, and a remote helper a `<transport>::` URL selects; refusing `ext::` closes one such path, not
   these. PR 7 (`fix/pr-fix-config-guard`) compares the configuration after each session and before the push, PR 7b
   (`fix/pr-fix-config-guard-gates`) before staging and the commit, and PR 8 (`fix/pr-fix-config-approval`) has an
   operator approve it before the fix loop runs.

Hooks are not part of the definition. The fix path's git calls run with `core.hooksPath=/dev/null`
(`git-dir/hooks-disabled-args`; the gates through `gate.git-change/git-argv`), apart from `fix-stage/index-paths`,
`policy-eval.git-dir/metadata`, the `git remote get-url` calls and the `git config --get remote.origin.url` that
resolves a comment thread after the push, which run no hook, so no hook from a hooks directory runs, and the push also
passes `--no-verify`. A hook the configuration defines still runs in staging (`post-index-change`) and the commit
(`reference-transaction`, at `update-ref`), with the monitor's environment; only the push refuses one. PR 7b compares
the configuration before staging and the commit, and PR 5 (`fix/pr-fix-helper-rules`) counts `hook.<name>.command`
among the programs a configuration names, so the approval of PR 8 covers it. A hook the configuration defines also
runs in the gates' `git add -A` snapshot. `pack.useBitmaps=false` does not stop `git rev-list --use-bitmap-index` from
reading a bitmap; no fix-path read passes that option.

The gates' own git calls (`gate.git-change/git-argv`) pass `--no-replace-objects` but not the rest of the definition.
Their walk of the commits since the base follows a graft or a rewritten commit-graph file, and their `git diff <base>`
calls follow the commit-graph file: a commit-graph record naming another root tree for the base changes the files
`gate.git-change/changed-paths` lists for the syntax gate (and `base-diff`, which the fix loop does not use). Their
reads of a file at the base (`base-text`, from which the secrets gate's diff reads the old version) take the root tree
from the commit object, not the commit-graph file (git 2.54 and 2.48), and a graft changes no tree. They still read
the base's contents through git, which shows whatever is stored under an id, at the time of the gate run: PR 4d
(`fix/pr-fix-verified-objects`) passes the base contents the fix loop read and checked into the gates, for `base-text`
alone: `changed-paths`, the secrets gate's walk of the commits since the base and its diff of the checkout against the
base still read through git. Whether the fix is pushed does not rest on them: the second gate run checks every file
the commit changes, which PR 4d's `fix-head/commit-files` reads from objects it checked.

`-c protocol.ext.allow=never` does not hold against `GIT_ALLOW_PROTOCOL` in the monitor's own environment: when the
operator sets it and names `ext`, git allows the transport. Nor does `core.commitGraph=false` hold against
`GIT_TEST_COMMIT_GRAPH=1` there: git then reads the commit-graph file anyway (git 2.54 and 2.48). A session cannot set
either; the fix path passes them on as it does the rest of the operator's environment.
`fix-git-integration-test/commit-fix-runs-no-fsmonitor-the-config-names-test` runs an fsmonitor the configuration
names through the commit step (mutant R9a); `git-dir/tracked-exactly?` reading the index without these args has no
mutant run.

Of the fix path's local git calls, only the push's configuration listing has a deadline. The push itself and the
`ls-remote` that pins the tip (`release/remote-branch-sha!`) run through `release-executor.shell/run-bounded` with its
5-minute default. The rest run without one, as on main: `fix-head/git-out`, the calls of `fix-stage` and `git-dir`,
`remote-branch-sha!`'s two `git remote get-url` calls, the gates' git, and, after the push, the `git config --get
remote.origin.url` in `github-review-threads/repository-coordinates`. A FIFO as the configuration, or in a file it
includes, therefore blocks the fix loop before it reaches the push. PR 4f (`fix/pr-fix-bounded-git`), not yet written,
is to run them with a deadline. An interrupt during the listing returns at once but leaves the listing's git process
running, and nothing kills it afterwards, so a listing blocked on a FIFO stays blocked; an interrupt does the same to
every `run-bounded` call on main.

## Related Issues/PRs

Part of a stack of 24 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
PRs 0 to 4b are merged; each later PR is based on the one before it. The code comes from 5cded3c14, the head of
PR #2263, with review fixes added. This is PR 4c; PR 4b (#3286) is merged, so it is based on main.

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
    refuses ext (this PR).
11. PR 4d, `fix/pr-fix-verified-objects`: the fix's recheck reads only objects whose bytes hash to their id.
12. PR 4g, `fix/pr-fix-push-checked-objects`: the fix's push sends only the objects the recheck hashed.
13. PR 4e, `fix/pr-fix-push-lease`: the fix's push carries a lease on the base's id, so origin takes it only at the
    base.
14. PR 4f, `fix/pr-fix-bounded-git`: the fix path's local git calls run with a deadline.
15. PR 5, `fix/pr-fix-helper-rules`: fix-helpers: rules for the helper commands a config names (library).
16. PR 6, `fix/pr-fix-helper-files`: fix-helpers: implicit programs, remote helpers and the files they read (library).
17. PR 7, `fix/pr-fix-config-guard`: a git config snapshot, compared after each session and before the push.
18. PR 7b, `fix/pr-fix-config-guard-gates`: the git config compared again before a later session, the gates, staging,
    the commit and the gates' read of it.
19. PR 8, `fix/pr-fix-config-approval`: approved config, quarantine and admission; a new monitor approves its config.
20. PR 9, `fix/pr-fix-helper-wiring`: helpers that run checkout files are refused; the files helpers run are digested.
21. PR 10, `fix/pr-fix-monitor-guard`: the monitor's fix guard: the PR's branch at its head, a clean tree, a fix lock.
22. PR 11, `fix/pr-fix-reply-commit`: a fix's reply names the pushed commit.
23. PR 12, `fix/pr-fix-monitor-agent`: the CLI's monitor generate-fn (pr-monitor-agent), called by nothing yet.
24. PR 13, `fix/pr-fix-cli-wiring`: `mf pr monitor` uses that generate-fn, with trusted authors and --approve-config.

## Checklist

- [x] New assertions fail on PR 4b, apart from those listed here, which pass there.
  `push-config-integration-test` and `push-objects-integration-test` do not load on PR 4b, which lacks the definition
  and the listing's deadline. Their entries come from a run with PR 4b's `release-executor.git` and test-only stand-ins
  for those three names. Mutants CH1 to CH15, CG1, CG2, BM1, RO2, GE0, GR1, NV1 and NS1 stand in for the assertions that
  fail there.
  1. `git-env-test/push-commit-sends-the-named-commit-test`'s check that a rejected push's error has no graft hint,
     since PR 4b sets no `GIT_GRAFT_FILE`.
  2. In the parents test, the four walk assertions, which read through the definition itself, so the stand-ins supply
     it: RO2, GE0 and CG1 fail the replace ref's, the graft's and the commit-graph file's, and the bitmap's passes
     without the definition too (Testing Plan 1). Also the push assertion for the replace ref, and the setup and
     outcome checks: git's own walk sees the second parent, the push succeeds and the remote names the fix.
  3. In the tree test, the checks that the push succeeds, that the remote names the fix, and that git's own push to a
     second remote sends the blob.
  4. In `push-config-integration-test`:
     1. the check that a hook key given with `-c` does not stop the push, since PR 4b checks no config;
     2. the event-key case's check that the error names `hook.ev.event`, since git's own refusal names it too;
     3. the FIFO test's `mkfifo` check, and its check for no `:timed-out?`, since on PR 4b the push has not returned
        when the test reads it (CH12 fails it);
     4. the interrupt test's check of the interrupt flag, which also passes with the listing removed, since the push
        sets the flag again (only CH9 and CH10 fail it).
  5. In `fix-git-integration-test`, the fsmonitor test's checks that the fix is committed and that `git status` runs
     the program, and the ext test's checks that each call fails, which an `ext::` command that speaks no protocol
     also fails on PR 4b.
- [x] Stratum lint, clj-kondo and the commit budget pass; the PR budget passes through the override below
- [ ] Copilot review comments answered

MINIFORGE_PR_BUDGET_OVERRIDE: 726/600 lines; the fixes for three review comments (a deadline on the push's config
listing, a test that the fix path runs no fsmonitor, and this PR's slow tests moved to project tests, with one shared
repository setup) took the PR 126 lines over, and 471 of the lines are tests and test fixtures.
