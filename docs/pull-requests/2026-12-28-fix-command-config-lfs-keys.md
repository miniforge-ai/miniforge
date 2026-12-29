<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): the registry lists the keys git-lfs runs

## Overview

The registry of git config keys that run a program now lists the keys git-lfs runs: an extension's `clean` and
`smudge` commands (`lfs.extension.<name>.clean` and `.smudge`), and a custom transfer agent's program and its arguments
(`lfs.customtransfer.<name>.path` and `.args`). The first entry takes any subsection, since git-lfs reads the words
`extension` and `customtransfer` in more spellings than their letters' two cases. A second entry mirrors the loosest
matcher git-lfs has used for a custom transfer agent's `path`, which finds the key in any section.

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
5. git-lfs finds a custom transfer agent's `path` with a regex over every key git prints (tq/custom.go,
   `configureCustomAdapters`), and its releases used three:
   1. 1.3.1 through 3.7.1: `lfs.customtransfer.([^.]+).path`, found anywhere in the key, with each `.` matching any
      character. Through 2.7.1 the key was lowercased first. So `x.lfs.customtransfer.n.path`,
      `url.lfs.customtransfer.n.path.insteadof` and `a.LFSxcustomtransferxnxPATH.b` each define an agent there.
   2. 3.8.0: `lfs\.((?i)customtransfer\.([^.]+))\.path`, still found anywhere in the key, so
      `lfs.customtransfer.n.pathx` defines one.
   3. 3.8.1 and later: the same, anchored at both ends (62a727e7af, "use strict match for custom transfer configs").
   An extension has always been matched by the key's parts: four of them, `lfs` first and `extension` second.

## Changes in Detail

1. `config/dag-executor/command-config-keys.edn`, first entry: `lfs\..*\.(clean|smudge|path|args)`.
   1. It takes any subsection: a pattern naming the words would have to list every letter Go folds or lowercases
      to one of theirs, for each git-lfs release.
   2. The git-lfs config man page names no other key that ends in `.clean`, `.smudge`, `.path` or `.args`, so the
      entry watches no other key git-lfs reads.
   3. git 2.48.1's `git config --get-regexp` lowercases its pattern before the first `.` and after the last
      (builtin/config.c, `get_value`). Both parts of this entry are already lowercase.
2. Second entry:
   `.*[lL][fF][sS].{1,4}[cC][uU].{1,2}[tT][oO][mM][tT][rR][aA][nN].{1,2}[fF][eE][rR].{1,4}[^.]+.{1,4}[pP][aA][tT][hH].*`.
   1. It is 1.3.1's matcher, found anywhere in the key, with each letter in either case.
   2. `.{1,4}` stands where git-lfs's `.` matches one character. git reads a key's characters whole in a UTF-8 locale
      and as their bytes in the C locale, where one character is up to four bytes. `.{1,2}` stands for `s` or `ſ`,
      which is two bytes. So the entry holds no byte outside ASCII.
   3. It sits between the first and last entries, so git does not lowercase its bracket classes. The registry test
      checks that the first and last entries hold none.
   4. It takes some keys git-lfs reads as no agent, such as `lfs.cuxtomtransfer.n.path`, at the cost of a drift report
      if one changes during a run. Keys with `lfs` and `path` but no `customtransfer`, such as an upstream branch named
      `fix/lfs-xpath`, are not taken.
3. The file's header says where the git-lfs keys come from, which matcher each git-lfs release used, and why each
   entry is shaped as it is.
4. The docstrings of `host-git-guard/command-config-pattern` and the `command-config` namespace name git-lfs.

## Testing Plan

1. `command-config-test`, `test-the-registry-lists-the-keys-git-lfs-runs` (new): each key, in lowercase, camelCase or
   capitals, is listed, and so are `lfs.cuſtomtransfer.x.path`, `lfs.customtranſfer.x.args` and
   `lfs.extensİon.x.clean`.
   1. The four keys in Motivation item 5, and `lfs.cuſtomtransfer.n.pathx`, are listed.
   2. These are not: `priority`, `concurrent`, `direction`, `lfs.standalonetransferagent`, `lfs.path`,
      `lfs.x.pathx`, `branch.fix/lfs-xpath.remote` (which git writes when a branch gets an upstream) and
      `lfs.https://h.invalid/x/path/.access` (which git-lfs writes after authenticating).
   3. The registry's first and last entries hold no bracket class.
2. `host-git-guard-test`, `command-config-pattern-selects-keys-that-run-programs-test`: the joined pattern, matched in
   Java, watches five git-lfs keys, `lfs.cuſtomtransfer.x.path` among them, and none of three that run no program.
3. `host-git-guard-lfs-integration-test` (new, in projects/miniforge/test, since its best warm run of three took
   106 ms):
   1. A repository from `git init`, with no commit and so no signing.
   2. git-lfs keys appended to its own `.git/config` between two guard snapshots, which git reads with
      `git config --get-regexp` and the joined pattern.
   3. The drift is the five keys that run a program, `lfs.cuſtomtransfer.long.path` among them, as git prints them
      with their subsection's case. `concurrent` and `priority` are not drift.
4. `host-git-guard-test`, `test-git-reads-old-custom-transfer-keys-in-either-locale` (new; best warm run of three,
   47 ms): a repository from `git init` whose own config holds `x.lfs.customtransfer.n.path`,
   `x.lfs€customtransfer.n.path`, `lfs.cuſtomtransfer.n.pathx` and `a.LFSxcustomtransferxnxPATH.b`. Read with the
   joined pattern under `LC_ALL=C` and under `LC_ALL=en_US.UTF-8`, git returns all four, the last with its
   subsection's capitals, so git does not lowercase the entry's bracket classes in the middle of the pattern.
5. On the JVM, from projects/miniforge with `-M:test:integration` as CI's project test step runs it: the three
   namespaces, 22 tests, 157 assertions, 0 failures, 0 errors.
6. Under babashka 1.12.217: `command-config-test` and `host-git-guard-test`, 21 tests, 154 assertions, 0 failures,
   0 errors.
7. Ten mutants, installed in memory. Each is killed, and with the entries restored the 22 tests pass again:
   1. The first entry with the bracket classes this branch first had, which name the words; with the words in
      lowercase; with `args` or `smudge` dropped; with the last `\.` dropped; with no subsection; or dropped.
   2. The second entry dropped; with `.` for each `.{1,4}` (the locale test fails on `x.lfs€customtransfer.n.path`
      under `LC_ALL=C`); with `[sS]` for each `.{1,2}`; with `lfs` at the start of the key; with the letters in
      lowercase; with nothing after `path`; or moved to the front of the registry.
8. In a scratch file read by git 2.48.1 under `LC_ALL=C` and `LC_ALL=en_US.UTF-8`, the bracket-class entry matched
   none of `lfs.cuſtomtransfer.x.path`, `lfs.customtranſfer.y.args` and `lfs.extensİon.z.clean`, and the first entry
   matched all three.
9. git 2.48.1, git 2.54.0 and git 2.56.1 (musl) compile the second entry, `.{1,4}` and `.{1,2}` included. Under
   `LC_ALL=C` and a UTF-8 locale, each matched the five keys of item 1.1 and `x.lfs€customtransfer.n.path`, and
   neither `branch.fix/lfs-xpath.remote` nor a `lfs.<url>.access` key.
10. git-lfs's config man page (docs/man/git-lfs-config.adoc, last changed in 6300aa8e0a) lists one other key that
   names a program, `core.askpass`, which the registry already lists. `lfs.standalonetransferagent` names an agent
   that the keys above define, or git-lfs's own, so it adds no program.

## Size

108 reportable lines in three commits, under the 600-line budget.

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
