<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): the registry lists the keys git-lfs runs

## Overview

The registry of git config keys that run a program now lists the keys git-lfs runs: an extension's `clean` and
`smudge` commands (`lfs.extension.<name>.clean` and `.smudge`), and a custom transfer agent's program and its arguments
(`lfs.customtransfer.<name>.path` and `.args`). Each entry matches the word `extension` or `customtransfer` in any
case.

## Motivation

1. git runs git-lfs as a filter, and git-lfs runs the programs these keys name. It expands a custom transfer agent's
   `args` in a shell.
2. Those words sit in the key's subsection, which keeps its case. On git-lfs's main branch (70ab27b719), tq/custom.go's
   `configureCustomAdapters` matches `customtransfer` in any case, and config/git_fetcher.go's `readGitConfig`
   matches `extension` in lowercase. git-lfs 2.0.0 and earlier lowercased the whole key first, so they matched
   `extension` in any case too. git-lfs's config man page spells the key `lfs.customTransfer.myAdapter.path`.

## Changes in Detail

1. `config/dag-executor/command-config-keys.edn`: two entries,
   `lfs\.[eE][xX][tT][eE][nN][sS][iI][oO][nN]\..*\.(clean|smudge)` and
   `lfs\.[cC][uU][sS][tT][oO][mM][tT][rR][aA][nN][sS][fF][eE][rR]\..*\.(path|args)`. A bracket class is in the
   syntax POSIX extended regexes and Java share, which every entry keeps to.
2. The file's header says where the git-lfs keys come from, and where a bracket class may sit. git 2.48.1's
   `git config --get-regexp` lowercases its pattern before the first `.` and after the last (builtin/config.c,
   `get_value`). The guard hands git the joined list, so a bracket class sits between an entry's first and last `.`.
3. The docstrings of `host-git-guard/command-config-pattern` and the `command-config` namespace name git-lfs.

## Testing Plan

1. `command-config-test`, `test-the-registry-lists-the-keys-git-lfs-runs` (new): each key, in lowercase, camelCase or
   capitals, is listed. These are not: `priority`, `concurrent`, `direction`, `lfs.extensions.x.clean`,
   `lfs.customtransfers.x.path`, a three-part `lfs.extension.clean`, and `lfs.standalonetransferagent`.
2. `host-git-guard-test`, `command-config-pattern-selects-keys-that-run-programs-test`: the joined pattern, matched in
   Java, watches four git-lfs keys and none of four near misses.
3. `host-git-guard-lfs-integration-test` (new, in projects/miniforge/test, since its best warm run of three took
   106 ms):
   1. A repository from `git init`, with no commit and so no signing.
   2. git-lfs keys appended to its own `.git/config` between two guard snapshots, which git reads with
      `git config --get-regexp` and the joined pattern.
   3. The drift is the four keys that run a program, as git prints them with their subsection's case. `concurrent`,
      `priority` and `lfs.extensions.near.clean` are not drift.
4. On the JVM, from projects/miniforge with `-M:test:integration` as CI's project test step runs it: the three
   namespaces, 21 tests, 145 assertions, 0 failures, 0 errors.
5. Under babashka 1.12.217: `command-config-test` and `host-git-guard-test`, 20 tests, 142 assertions, 0 failures,
   0 errors.
6. Five mutants of the shipped entries, installed in memory. Each is killed, and with the entries restored the 21
   tests pass again:
   1. The words in lowercase only: all three tests fail.
   2. `args` dropped: all three fail.
   3. The `\.` after `extension` dropped: all three fail.
   4. Both entries dropped: all three fail.
   5. The custom transfer entry moved last and written with no `.` after its word, so its bracket classes sit after
      the joined pattern's last `.`. The Java rows pass and the integration test fails: git's lowercasing shows only
      there. The registry test also fails, on `lfs.customtransfers.x.path`.
7. In a scratch repository with git 2.48.1 and the key `lfs.Abc.path`, the patterns `lfs\.Abc` and `Abc\.path` match
   nothing, and `lfs\.Abc\.` and `lfs\.[A]bc\.path` match it.
8. git-lfs's config man page (docs/man/git-lfs-config.adoc, last changed in 6300aa8e0a) lists one other key that
   names a program, `core.askpass`, which the registry already lists. `lfs.standalonetransferagent` names an agent
   that the keys above define, or git-lfs's own, so it adds no program.

## Size

73 reportable lines in one commit, under the 600-line budget.

## Deployment Plan

No migration.

## Related Issues/PRs

1. #3623 (merged): moved this list into the registry.
2. Follow-up: pr-lifecycle's `branch-rebase.checkout-config` keeps its own list of keys that run a program, git-lfs's
   included. Reading it from this registry is left to a later PR.

## Checklist

1. Every new assertion fails under at least one mutant.
2. clj-kondo, cljfmt, stratum lint, and the commit and PR budgets pass.
3. Copilot review comments answered.
