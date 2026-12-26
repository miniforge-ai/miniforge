<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: a rebase takes the programs git runs from the operator's config

## Overview

The rebase of a stale pull request runs git in the checkout. The programs that git
starts for it now come only from the operator's config, which is git's global or system
config.

## Motivation

A rebase signs with the program and the key that the checkout's config names (#3454).
The key can stay there. Which program runs is the operator's choice, so it belongs in
the operator's config.

## Layer

Application: the `pr-lifecycle` component.

## Changes in Detail

1. `branch_rebase/checkout_config.clj` is new. It lists the checkout's settings with the
   scope of each. The rebase is refused when the repository's own config sets one that
   names a program. That is the local and worktree scopes, with the files they include.
2. The programs are those that a rebase's git commands could run: to reach origin, to
   ask for a credential, to list or keep objects, to filter a file, or to sign. The
   settings that Git LFS reads for its extensions and transfer programs count too, as do
   a transfer program's arguments, which it passes through a shell.
3. `branch_rebase/origin_config.clj` is new. Git reaches an address like `foo::x` or
   `foo://x` with an installed program, `git-remote-foo`. The rebase is refused when a
   remote's address needs one, unless the operator's config sets `protocol.foo.allow` to
   `always` or `user`. The repository's own config must then leave that key alone, since
   git would use its value. `foo` can be empty: git runs `git-remote-` for `::x`. URL
   rewrites count. Git is asked for each remote's address by name, since one can come from a
   file under `.git/remotes`. The first lookup that fails ends the check.
   `remote_address.clj`, also new, reads the addresses.
4. The checks come right before each git command in the checkout that could run a program:
   the lookup of each branch, the fetches, the moves of the branch and files, and the
   push. `branch_rebase.clj` and `replay.clj` call them, and the check for hooks that was
   there, as one.
5. A push to a repository on the same machine runs that repository's hooks there. The
   rebase refuses one unless the operator's config sets `protocol.file.allow` to `always`
   or `user`. The addresses that origin is pushed to are read right before the push.
6. The code that passes the signing settings to the replay moves to the new file. It
   reads them from the listing that was checked, and passes 12 settings by name. Only a
   key's path is still looked up in the checkout.
7. The replay's commits reach the checkout as a pack file on stdin. They were fetched by
   path, and git applies the checkout's URL rewrites to a path too. Git keeps the pack
   whole. As a file for each object, 36,100 of them took three minutes on a busy Mac,
   and a git call here may take one.
8. The files of the worktree move with `--no-recurse-submodules`. A submodule has a
   config of its own.
9. The two checks that a commit is in the checkout run with `GIT_NO_LAZY_FETCH`. In a
   partial clone, git would otherwise ask a remote for a commit that is missing.
10. A refusal names the settings without a user or password that an address in a
    setting's name holds.
11. `fix_stage.clj` adds an empty `fetch.bundleURI` to the options of the component's git
    calls. With a bundle set, as `git clone --bundle-uri` leaves it, git reads it before a
    fetch and makes refs from it. In a partial clone, a command that writes files can
    fetch too.
12. The name of a remote, or of a partial clone's remote, is refused when it starts with
    `-`. `promisor.acceptFromServerUrl`, by which a server can add remotes, is refused in
    the repository's own config.
13. The push runs with `push.negotiate=false`. To negotiate, git starts a fetch, for which
    it applies URL rewrites to origin's address a second time.
14. The rebase is refused before its push when the config, in any scope, sets
    `remotes.origin`. From 2.55 on, git pushes to a group of remotes before a remote of
    the same name.
15. The replay's repository names a promisor, a remote that is not there. Git then
    accepts that a file it does not write is missing, as in a partial clone. Without
    that, git 2.56 stopped the replay when any file of the base was missing. Lazy
    fetching is off there, so nothing is fetched.

### Decisions

1. **The rebase is refused, not run without the setting.** Without its filter, a file
   would be written with the wrong text. Without its signing program, a commit might not
   be signed.
2. **Any such setting is refused, whatever its value.** That includes a
   `core.sshCommand` or a Git LFS filter that someone set for one repository. The
   message names the settings. It says to use `includeIf` in the global config, which
   can still limit one to a repository.
3. **Only an empty `credential.helper` is accepted.** It is the usual way to clear git's
   list of helpers. Git can still run a program when another of these keys is empty.
4. **Every remote's address is checked, not only origin's.** Git can ask any remote that
   the config calls a promisor for an object it lacks.
5. **The config is read again before each command.** The rebase makes no copy of it.
6. **The replay's objects are not checked as fetched ones are.** With
   `transfer.fsckObjects`, git checks what it receives. The pack holds only what git
   itself wrote in the replay, which a plain `git rebase` does not check either.

### Known Limits

1. With `submodule.recurse` on, a rebase used to move the submodules' files too. They
   now stay at their commit until `git submodule update`, as they do without that
   setting.
2. In a partial clone, a rebase fails when git lacks a version of a file that both sides
   changed, or one that a commit of the pull request wrote and a later one replaced.
   Nothing has moved by then. This was so before: the replay has a repository of its own,
   which fetches nothing.
3. A signing program that the global config names by a path in the checkout, such as
   `./sign`, is not found. The rebase fails before anything moves. Name one by its full
   path or by a name on `PATH`.

## Testing Plan

`branch_rebase_integration_test.clj`, on real repositories:

1. Each of 25 settings in the repository's own config stops the rebase before anything
   moves, and its program does not run. Each is tried with a program and with a blank.
   A setting in the worktree's config or an included file stops it too, as does the
   name in `extensions.partialClone`.
2. A filter named while origin is asked, during the replay, before the push or after it
   does not run. Nor does a hook, also when it is defined just before the base is fetched.
3. A signing program that the global config names for that checkout alone signs with the
   checkout's key, in three forms.
4. Addresses that need a transport helper stop the rebase in 11 forms. Only the global
   config can allow one, and a stub helper shows when git runs it. The same goes for a
   push to a local origin, whose hook shows when it runs. A group named `origin` stops
   the push.
5. A submodule's own filter does not run.
6. A rewrite of the replay's path changes nothing. A commit that the checkout lost is not
   asked of a promisor.
7. A replay larger than the operator's limit for one pack still reaches the checkout, and
   adds no file per object there.
8. A config that names a bundle to fetch leaves no ref of it, in a partial clone that
   lacks a file of the base. That file is in a folder that the pull request changes, where
   git 2.54 needs the promisor too. A config that has a push fetch first, and rewrites
   origin's address twice, runs no transport helper.
9. Weakened versions of the checks each failed a test. Git LFS's own use of the arguments
   was read in its documentation, not run.

## Deployment Plan

Merge to main. A repository whose own config names such a program must move that setting
to the global config before its pull requests are rebased again. Until then the rebase
is refused with the message above.

An origin that is a path or a `file://` address needs `protocol.file.allow` in the global
config. Nothing changes for one on GitHub.

## Related Issues/PRs

1. #3422: the rebase.
2. #3454: signing in the rebase.

## Checklist

- [x] Added or updated tests.
- [x] The refusal has its own message.
