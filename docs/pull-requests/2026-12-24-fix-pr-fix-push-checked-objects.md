<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): the fix's push sends only the objects the recheck hashed

## Overview

PR 4g of 24 that replace PR #2263. It follows PR 4d (`fix/pr-fix-verified-objects`, #3295), which makes the fix's
recheck read only objects whose bytes hash to their id. PR 4d is merged, so this PR's base is main. The fix loop now
pushes its fix commit from a store of its own (`fix-head/write-store!`). The store holds a checked copy of each object
the push reads: the fix and base commits, and the fix's and base's trees and blobs on each changed path
(`fix-head/commit-files`' new `:objects`). Each object is read and hashed again as it is copied
(`fix-objects/copy-object!`). The store also has a shallow file that lists base, so git reads no parent of base. Git
runs with `GIT_OBJECT_DIRECTORY` and `GIT_SHALLOW_FILE` naming the two, and with `--no-lazy-fetch`
(`release/push-commit!`'s new `store` argument). An object forged in the repository's own store then reaches neither
the push nor git's fast-forward check, and a push that needs an object the store lacks fails.

## Motivation

PR 4d's Known Limits names two gaps left in the push, both shown with plain git against a local bare remote:

1. Known Limits 5: `pack-objects` finds the objects origin already has by walking base's trees in the shared store,
   with no hash checks. A process forges base's root tree after the check so that it no longer lists an unchanged
   directory, and forges that directory's tree to list a credential. The push then sends the forged directory tree and
   the credential's blob. Origin stores them as objects no ref reaches, and holds the credential.
2. Known Limits 1: git's fast-forward check reads base's commit object from the shared store. A base commit forged to
   name origin's new tip as a parent gets a plain push past the check, and the push replaces another author's commit.

Pushing from a store that holds only checked copies closes both. Base's trees and commit there are the ones the recheck
hashed. Origin's new tip is absent from the store, so git refuses that push ("fetch first").

## Changes in Detail

1. `release-executor`:
   1. `push-commit!` takes `store`, `{:objects :shallow}`, as a new last argument. Git runs with
      `GIT_OBJECT_DIRECTORY` naming `:objects` and `GIT_SHALLOW_FILE` naming `:shallow` (`store-env`), and with the
      global option `--no-lazy-fetch` (`store-args`), so no missing object is fetched from a promisor remote.
      `shell/run-bounded` already drops an inherited `GIT_ALTERNATE_OBJECT_DIRECTORIES`, and a new directory has no
      `info/alternates`, so git reads no other store.
   2. The shallow file makes git treat base as a commit with no parents. The store holds no parent of base, and git's
      fast-forward check parses base's parents once its walk from the fix reaches base, so without the shallow file
      every push from the store fails with "could not parse commit". Copying base's parents would not do: the check
      walks commits by date, so when a parent of base is dated after base, as two authors' clocks can make it, it
      parses commits further down, with or without `--force-with-lease`; and a clone made with `--depth` lacks base's
      parents. Both were checked with plain git. Git also tells origin that base is a shallow boundary; an origin that
      holds base on a branch records nothing for it.
   3. `validate-store` refuses the push before git runs when `:objects` is not a directory (`:push/no-object-dir`).
   4. The interface's `push-commit!` docstring names the argument.
2. `git-object`: `object-bytes` is an object's header and content, which `object-id` now hashes; `loose-object`
   compresses those bytes as a loose object file holds them.
3. `fix-objects`:
   1. `write-object!` writes an object's loose file at `<dir>/<first two hex digits>/<the rest>`.
   2. `copy-object!` reads and checks an object (`read-object`, as PR 4d checks the recheck's reads) and writes it
      there.
   3. `tree-changes` now lists the trees too. Each entry is `{:type :path :oid :base}`: first the fix tree itself, with
      `:base` the base tree at that path, then a blob entry for each added or changed file, and a changed tree's own
      entries.
4. `fix-head`:
   1. `push-objects` lists, once each, the `[type id]` of both commits and of each entry's fix and base objects.
   2. `write-store!` fills a new directory: a checked copy of each object under `objects/` (`copy-object!`), and a
      `shallow` file that lists base. It returns the store, or nil when a write or a copy fails. It sits here, not in
      `fix-objects`, which would then use four layers (SL003).
   3. `commit-changes` returns `{:entries :objects}`, and `commit-files` returns `{:files :base-texts :objects}`, its
      files read from the blob entries. `commit-changes` now calls `push-objects`, so it moves to layer 1 and
      `commit-files` to layer 2.
5. `fix-loop`: `push-fix` takes `git-env`, `base` and `objects`. It creates a temporary directory
   (`miniforge-fix-push-*`), fills it with `write-store!`, and pushes from the store. When the directory cannot be made
   or an object cannot be copied, it refuses as `:push-failed` with `:fix/objects-uncopied` and `:outcome-unknown?`
   false, and git does not run. The directory is deleted afterwards. `run-fix-loop` passes base and `commit-files`'
   `:objects`.

## Testing Plan

1. `fix-push-integration-test` (new, project), real repositories and bare remotes:
   1. `a-forged-base-tree-sends-nothing-from-the-store-test`: after the copies are made, base's root tree is forged to
      drop `dir`, and `dir`'s tree is forged to list `token.txt` with the credential. A plain push to a second bare
      remote gives it an object holding the credential; `push-commit!` from the store gives origin the fix and no such
      object.
   2. `the-fix-loop-pushes-a-fix-from-its-store-test`, through `run-fix-loop`: origin's branch becomes the fix, on
      base.
   3. `the-fix-loop-refuses-a-base-forged-before-its-push-test`, through `run-fix-loop`: the same forgery after the
      second gate run, right before the push. The copy of base's root tree fails its check, so the loop ends as
      `:fix-push-failed` with the `:fix/objects-uncopied` text, origin is unchanged, and it holds no credential. A root
      tree forged right after `commit-files` is refused by the second gate run already, as PR 4d's Known Limits 3
      says, so the test forges after that run.
   4. `a-push-missing-an-object-fails-closed-test`: a store without the fix's blob makes the push fail, and so does
      the same store with a promisor remote that holds the blob in the repository's config; git fetches nothing into
      the store, and origin is unchanged.
   5. `a-base-forged-to-reach-origin-s-tip-does-not-replace-it-test`: origin's branch moves on to another author's
      commit, then base's commit is forged to name it as a parent. A plain push to a second bare remote replaces that
      commit; the push from the store is refused with "fetch first", and origin keeps it.
   6. `a-base-dated-before-its-parent-pushes-test`: base's parent is committed after base, the case that fails a push
      whose store holds base's parents instead of the shallow file, and `push-fix` gives origin the fix.
   7. `a-shallow-clone-pushes-a-fix-test`: in a clone made with `--depth 1`, `push-fix` gives origin the fix.
2. `fix-git-integration-test/an-ext-remote-never-runs-test` passes `push-fix` the fix's objects, so the push reaches
   git, and asserts git's refusal of the `ext` transport.
3. `fix-objects-integration-test`: `commit-files`' whole-map assertions leave out `:objects`, and a new case lists
   the objects for a file changed in a directory: both commits, then the root and `src` trees and the file's blobs,
   the fix's and base's of each.
4. `fix-loop-test/commit-fix-runs-git-with-hooks-disabled-test` pushes base to origin first, then pushes the fix with
   base and `commit-files`' objects, and asserts the store is gone after the push.
5. `fix-head-test/push-objects-lists-each-object-once-test` (new): the order, and one entry each for objects two
   entries name.
6. `git-object-test/loose-object-holds-the-bytes-git-hashes-test`: an object's bytes, its id as `git hash-object`
   gives it, and its loose file inflating back to the bytes.
7. `release-executor`: `git-test/push-commit-needs-an-object-directory-test` refuses nil and a store whose `:objects`
   is absent, with no git call. `git-env-test` builds its store from the repository's own object directory, and
   `push-config-integration-test` and `push-objects-integration-test` use `git-repo-fixtures/own-store`.
8. Placement: the new tests that build a git repository are project tests under `projects/miniforge/test`; the new
   brick tests build none. `fix-loop-test/commit-fix-runs-git-with-hooks-disabled-test` builds one and was already a
   brick test on main, so it stays there; its push now also lists and copies the objects, and it takes about 850 ms
   against about 530 ms on PR 4d.
9. Under babashka, 128 namespaces from the components this stack touches: nearly all of `pr-lifecycle`'s, `gate`'s and
   `release-executor`'s test namespaces, and a selection from `dag-executor`, `cli`, `phase-software-factory` and
   `workflow`; 4 of them are test support namespaces. 1678 tests, 7301 passing. The 3 failures and 3 errors fail the
   same way on main under babashka: `fix-loop-head-test/a-fix-whose-gate-throws-is-taken-back-test` cannot build a
   `StackOverflowError` there, and four `gate.format-test` `repair-format-*` tests, one of which fails two assertions.
   On the JVM, the 13 brick test namespaces of the changed code and its callers (pr-lifecycle's `git-object-test`,
   `fix-head-test`, `fix-loop-test`, `fix-loop-head-test`, `fix-loop-stage-test`, `fix-session-worktree-test`,
   `controller-test`, `ci-fix-prompt-test` and `monitor-state-persistence-test`, and release-executor's `git-test`,
   `git-env-test`, `pr-redaction-test` and `release-write-redaction-test`): 190 tests, 810 assertions; and through
   `-M:test:integration`, the five project namespaces that push or read a fix's objects: 26 tests, 145 assertions. No
   failures or errors.
10. Mutation check, each mutant loaded over the real namespace, then the test that should catch it run, under
    babashka: all 56 killed. PR 4d's 33 run again, with OV27's edit moved to `commit-changes`' new base-tree line, and
    23 are new:
    1. The push reading the repository's own store (G1, and G2 and G3 against the forged base commit and the missing
       object).
    2. A lazy fetch allowed (G4), and no store directory refused (G5).
    3. The objects put in the store without being copied (G6, G7), a copy taken without its check (G8), and the store
       left in place (G9).
    4. The shallow file left out of the push's environment (G10), listing no commit (G21), or not written (G23); and
       base's parents copied into the store, as this PR first did, run against the shallow clone (G20).
    5. Base's side of each entry left out of the objects (G11), and the trees left out of the entries (G12, G13).
    6. A loose object written without its header (G14, G15) or at the id's full name (G16), and an object's header
       without its NUL (G17).
    7. The fix loop passing no objects (G18) or the fix as base (G22), and `commit-files` returning none (G19).

    No mutant sends a signal.

## Deployment Plan

No migration. Each fix push creates a temporary directory, writes one loose object for each object it reads (each
read starting one `git cat-file --batch` process, as in PR 4d) and a shallow file naming base, and deletes the directory
after. A push that needs an object the store does not hold fails closed where it used to read the shared store; Known
Limits lists the cases. The push needs git 2.44 or later for `--no-lazy-fetch`.

## Security Considerations

In the default local mode the session runs with the user's own rights; see PR 4 and PR 4b. This PR narrows what a
process the session left running can change in what is pushed: the push and git's fast-forward check read only
objects this process hashed and wrote, so a forged object in the repository's store no longer reaches origin.

Not changed here: the push still reads the repository's own config. A `core.sshCommand` set there runs when origin is
an ssh URL, and a `credential.helper` set there runs on an https push; either program can push whatever it likes with
the user's credentials. `remote.origin.url`, `remote.origin.pushurl` or a `url.*.insteadOf` rule there choose where
the push goes. This was so before this PR, and this PR does not address it.

## Known Limits

The threat boundary is PR 4c's: a process the session left running that survived the process-group kill, runs as the
same user, and writes the repository (the worktree, the git dir, objects included, and the repository's config). Out
of scope: a process that also races the push itself, and one that changes the user's global or system git config,
credentials or the remote.

1. The store is a temporary directory this process owns, as the same user. A process that also writes it between the
   copy and the push races the push itself, which is outside the boundary.
2. A remote branch deleted meanwhile is created again only when origin advertises a ref at a commit the store holds,
   such as base. Otherwise git sends every object the fix commit reaches down to base. When the store lacks one, the
   push fails at it ("unable to read" for a blob, "bad tree object" for a tree). When the store holds them all, as
   when every file of base is on a changed path, origin is told base is a shallow boundary it does not hold on a
   branch: by default it refuses ("shallow update not allowed"), and with `receive.shallowUpdate` set it takes the
   push and becomes a shallow repository at base. Checked with plain git and with this PR's `push-fix`. PR 4e
   (`fix/pr-fix-push-lease`) refuses these cases outright with its lease on base's id.
3. A remote branch moved back to any commit before base is absent from the store, so the push is refused ("fetch
   first"); on main it was pushed.
4. A git older than 2.44 does not know `--no-lazy-fetch` and refuses to run, so the push is refused, after the
   session, the gates and the commit have run. The refusal reads as an unreadable config, because the config listing
   runs first with the same options.
5. The tests push to local bare remotes. Over https, git runs the push's `send-pack` in its remote helper, which
   inherits the same environment; no test here covers that transport. Checked by hand over smart HTTP, with `git
   http-backend` behind a local CGI server: a store without the fix's blob fails the push ("unable to read") though
   the repository's own store holds the blob, a store without the shallow file fails it ("could not parse commit"),
   and the full store with the shallow file pushes. The same three results over ssh, through a stand-in ssh command
   that runs the remote's `git-receive-pack` locally with no git variables set, as a login would, and in a SHA-256
   repository over a local remote. These hand checks copied the objects with `git hash-object`, not
   `fix-objects/copy-object!`. No test pushes from the store in a SHA-256 repository or onto a deleted remote branch,
   and `git-env-test`'s case of a branch deleted meanwhile pushes from the repository's own object directory with no
   shallow file, which is not what `push-fix` does.
6. The copies read each object through `git cat-file --batch` with no deadline, as PR 4d's reads do, so a loose object
   replaced with a FIFO holds the fix loop at the copy. A refused copy is reported as `:fix/objects-uncopied`, which
   names neither the object nor whether it failed its check or could not be read or written.
7. After an interrupt, `push-fix` deletes the store while git may still be running from it; that git is then likely to
   fail, and the result says the outcome is unknown.

## Related Issues/PRs

Part of a stack of 24 PRs that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
The code comes from PR #2263's last head, with review fixes added. This is PR 4g; PR 4d (#3295), which it follows, is
merged, so it is based on main.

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
12. PR 4g, `fix/pr-fix-push-checked-objects`: the fix's push sends only the objects the recheck hashed (this PR).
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

- [x] The mutants G1 to G3 restore PR 4d's push from the repository's own store; the tests named fail under them.
  The control pushes in the first and fifth project tests, which show what plain git does, pass on PR 4d too.
- [x] Stratum lint, clj-kondo, commit and PR budgets pass, the PR budget with the override below
- [ ] Copilot review comments answered

MINIFORGE_PR_BUDGET_OVERRIDE: 652/600 lines; the store, its shallow file and the object lists it copies close the
push's forged-object gap only together, and 367 of the lines are tests and test fixtures, most of them the new
project tests that forge base's objects and push.
