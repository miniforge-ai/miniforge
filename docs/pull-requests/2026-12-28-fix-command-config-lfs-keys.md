<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): the registry lists the keys git-lfs runs

## Overview

The registry of git config keys that run a program now lists the keys git-lfs runs: an extension's `clean` and
`smudge` commands (`lfs.extension.<name>.clean` and `.smudge`), and a custom transfer agent's program and its arguments
(`lfs.customtransfer.<name>.path` and `.args`). The entry takes any subsection, since git-lfs reads the words
`extension` and `customtransfer` in more spellings than their letters' two cases.

## Motivation

1. git runs git-lfs as a filter, and git-lfs runs the programs these keys name. It expands a custom transfer agent's
   `args` in a shell.
2. Those words sit in the key's subsection, which keeps its case. On git-lfs's main branch (70ab27b719), tq/custom.go's
   `configureCustomAdapters` matches `customtransfer` with Go's `(?i)`, and config/git_fetcher.go's `readGitConfig`
   matches `extension` in lowercase. git-lfs's config man page spells the key `lfs.customTransfer.myAdapter.path`.
3. Go's `(?i)` folds `ſ` (U+017F) to `s` (unicode/tables.go, `caseOrbit`), so `lfs.cuſtomtransfer.x.path` is a custom
   transfer agent too.
4. git-lfs 2.7.1 and earlier lowercased the whole key with Go's `strings.ToLower` before matching `extension`
   (`ReadGitConfig`), and 2.7.2 and later do not (`caseFoldKey`). `strings.ToLower` turns `İ` (U+0130) into `i`, so
   those releases also read `lfs.extensİon.x.clean`.

## Changes in Detail

1. `config/dag-executor/command-config-keys.edn`: one entry, `lfs\..*\.(clean|smudge|path|args)`.
   1. It takes any subsection: a pattern naming the words would have to list every letter Go folds or lowercases
      to one of theirs, for each git-lfs release.
   2. The git-lfs config man page names no other key that ends in `.clean`, `.smudge`, `.path` or `.args`, so the
      entry watches no other key git-lfs reads.
   3. git 2.48.1's `git config --get-regexp` lowercases its pattern before the first `.` and after the last
      (builtin/config.c, `get_value`). Both parts of this entry are already lowercase.
2. The file's header says where the git-lfs keys come from and why the entry takes any subsection.
3. The docstrings of `host-git-guard/command-config-pattern` and the `command-config` namespace name git-lfs.

## Testing Plan

1. `command-config-test`, `test-the-registry-lists-the-keys-git-lfs-runs` (new): each key, in lowercase, camelCase or
   capitals, is listed, and so are `lfs.cuſtomtransfer.x.path`, `lfs.customtranſfer.x.args` and
   `lfs.extensİon.x.clean`. These are not: `priority`, `concurrent`, `direction`, `lfs.standalonetransferagent`,
   `lfs.path` and `lfs.x.pathx`.
2. `host-git-guard-test`, `command-config-pattern-selects-keys-that-run-programs-test`: the joined pattern, matched in
   Java, watches five git-lfs keys, `lfs.cuſtomtransfer.x.path` among them, and none of three that run no program.
3. `host-git-guard-lfs-integration-test` (new, in projects/miniforge/test, since its best warm run of three took
   106 ms):
   1. A repository from `git init`, with no commit and so no signing.
   2. git-lfs keys appended to its own `.git/config` between two guard snapshots, which git reads with
      `git config --get-regexp` and the joined pattern.
   3. The drift is the five keys that run a program, `lfs.cuſtomtransfer.long.path` among them, as git prints them
      with their subsection's case. `concurrent` and `priority` are not drift.
4. On the JVM, from projects/miniforge with `-M:test:integration` as CI's project test step runs it: the three
   namespaces, 21 tests, 147 assertions, 0 failures, 0 errors.
5. Under babashka 1.12.217: `command-config-test` and `host-git-guard-test`, 20 tests, 144 assertions, 0 failures,
   0 errors.
6. Seven mutants of the shipped entry, installed in memory. Each is killed, and with the entry restored the 21 tests
   pass again:
   1. The bracket-class entries this branch first had, which name the words: all three tests fail, the integration
      test on `lfs.cuſtomtransfer.long.path`.
   2. The words named in lowercase: all three fail.
   3. `args` dropped, or `smudge` dropped: all three fail.
   4. The last `\.` dropped: the registry test and the Java rows fail, on `lfs.path`.
   5. No subsection (`lfs\.(clean|smudge|path|args)`), or the entry dropped: all three fail.
7. In a scratch file read by git 2.48.1 under `LC_ALL=C` and `LC_ALL=en_US.UTF-8`, the bracket-class entry matched
   none of `lfs.cuſtomtransfer.x.path`, `lfs.customtranſfer.y.args` and `lfs.extensİon.z.clean`, and this entry
   matched all three.
8. git-lfs's config man page (docs/man/git-lfs-config.adoc, last changed in 6300aa8e0a) lists one other key that
   names a program, `core.askpass`, which the registry already lists. `lfs.standalonetransferagent` names an agent
   that the keys above define, or git-lfs's own, so it adds no program.

## Size

73 reportable lines in two commits, under the 600-line budget.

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
