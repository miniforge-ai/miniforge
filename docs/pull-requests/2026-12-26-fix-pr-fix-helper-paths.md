<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): find the file a helper's bare name runs, as git does

## Overview

Adds `fix-helper-paths`, which finds the file a helper program's bare name runs, looked up as git looks it up, and
tells whether the worktree or one of its git dirs could change that file. Part of the stack that replaces PR #2263.
It adds no caller: the fix loop's helper check, in the next PR of this stack, calls `context` and `program-path`.

## Motivation

A program a git config value names runs from git's exec path or PATH. Before the fix loop accepts such a value, it
needs the file that name runs, and it must know that the worktree and its git dirs cannot change that file. A link
can lead there, an entry the lookup skips today can become the one it runs, and so can a PATH entry that is empty or
relative.

## Changes in Detail

1. `fix-helper-paths` (new, Layers 0 to 2):
   1. `real-path`, `under?` and `followed-paths`: a path's real path, whether it lies under a root by whole path
      components, and every path a path's resolution passes through, its root included, each link followed one hop
      at a time, up to a link limit. Every absolute path lies under the root `/`.
   2. `inside?`: a path is inside when any path its resolution passes through resolves into the worktree or a git
      dir. A relative path, a path with `..`, and a chain that loops, leads to no file or passes the link limit count
      as inside too.
   3. `context`: the real paths of the worktree and its git dirs, the PATH entries, git's exec path and the link
      limit. PATH and the exec path are unsafe when an entry is nil, empty, relative or inside, and both are unsafe
      when the worktree or a git dir is not an absolute path that exists. The exec path is also unsafe when it holds
      a `:`: git puts it before PATH as one entry, so a `:` in it starts another entry, which can be relative.
   4. `program-path`: the exec path, then PATH, searched for the first regular file with its owner execute bit, which
      git runs, when it is also the first this process may execute, which the shell runs. It returns that file as
      found (`:program/path`) and its real path (`:program/real-path`). It returns nil in these cases:
      1. the name holds a `/`;
      2. PATH or the exec path is unsafe;
      3. no file is found, or the two lookups pick different files;
      4. any entry of that name on the exec path or PATH is inside, including a link or file the lookups skip. A
         shell that cannot execute the file it finds, as when the interpreter its first line names is missing, can
         go on to a later entry: dash and zsh do, bash stops.
2. Only where a file is gets judged. A PATH directory or program outside the worktree and git dirs is safe here,
   whoever can write it; whether its owner could change it is for the caller to judge.
3. The link limit is a parameter. The caller's configuration supplies it.

## Testing Plan

1. `fix-helper-paths-test`, in temp layouts:
   1. `test-git-reads-the-owner-execute-bit`.
   2. `test-a-link-chain-is-followed-hop-by-hop`: two hops, a relative link, a `..` after a link; a loop, a link to
      no file and a chain past the limit give nil.
   3. `test-a-path-is-inside-by-where-it-is-written`: these are inside:
      1. paths in the worktree or a git dir, also missing ones or ones reached through a link;
      2. links either way between them and outside;
      3. relative paths, `..`, loops and dangling links.
      A file outside, a sibling whose name has the worktree's as a prefix, and a chain that stays outside are not.
   4. `test-a-name-resolves-as-git-finds-it`: exec path before PATH, the first PATH directory, a directory or a
      non-executable file skipped, a link's found path and real path; no file and a name with a `/` give nil.
   5. `test-an-entry-the-worktree-could-change-refuses-the-name`: these give nil:
      1. the file found leading into the worktree, also when the worktree is given through a link;
      2. a dangling link ahead of it, or a link to a non-executable file there;
      3. an exec path entry of that name leading into the worktree;
      4. lookups that pick different files;
      5. an entry of that name leading into the worktree after the file found.
   6. `test-an-unsafe-path-or-exec-path-refuses-every-name`: these make PATH or the exec path unsafe, and no name
      resolves:
      1. an empty, relative or missing PATH, or a PATH entry in the worktree or a git dir, also not there yet or
         through a link;
      2. an exec path in the worktree, empty, unknown, or holding a `:` (`<dir>:rel` and `<dir>:<dir>`);
      3. a relative or missing git dir;
      4. the worktree given through a link.
   7. `test-the-file-system-root-as-a-root-holds-every-path`: with `/` as a root, `/` and paths below it are inside;
      `/ab` is not below `/a`; a context whose worktree is `/` makes PATH and the exec path unsafe and resolves no
      name.
2. Under babashka: 7 tests, 77 assertions passed. With a temp directory that is not behind a link: the same counts.
3. Under babashka, 29 mutants, all killed, with the restored namespace's 7 tests and 77 assertions passing. Among
   them: roots compared without resolving (killed also with a temp directory not behind a link), a root's name taken
   as a prefix, one link past the limit, a relative target or `..` after a link resolved wrongly, a dangling link
   followed, relative or `..` paths walked, only the final real path judged, entries ahead of the found file or
   behind it not judged, the two lookups not compared, the exec path not searched, an unresolved or relative git dir
   accepted, a root of `/` given a second `/`, the root itself not followed, an exec path holding a `:` taken as
   safe, and a `:` judged only in PATH entries.
4. On the JVM, `fix-helper-paths-test`, `*warn-on-reflection*` on and no warning in `fix-helper-paths`: 7 tests, 77
   assertions, 0 failures, 0 errors. Six passes in one JVM, each even pass in reverse order: 42 tests, 462 assertions.
   The slowest best warm pass was 9 ms (`test-a-name-resolves-as-git-finds-it`, first pass 18 ms).

## Size

310 reportable lines, under the 600-line budget: 134 source, 176 test. Five commits, of 130 lines (Layers 0
and 1, with their tests), 175 (Layer 2, with its tests), 16 (a name refused when any entry of that name is inside),
31 (a root of `/`) and 16 (an exec path holding a `:`). The last three change lines of the first two, which the PR
count takes once, where they end up.

## Deployment Plan

No migration. Nothing calls the namespace yet.

## Security Considerations

The namespace reads the file system and runs no program. A path counts as inside the worktree when any hop of its
link chain leads there, so the worktree cannot redirect a lookup through a link, and an entry the lookups skip today
cannot become the one that runs.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget. The
lookup first appeared in #3436 (`fix/pr-fix-helper-rules`); this PR carries the part the next PR's helper check
uses. Follows `fix/pr-fix-command-config-keys` (#3623), which is merged; this PR is based on main.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
