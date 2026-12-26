<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): check a worktree's git helpers against an allowlist

## Overview

Adds the fix loop's helper allowlist and `fix-helpers/check`, which lists a worktree's git config and refuses each
value of a key that runs a program unless the allowlist approves that exact value. Part of the stack that replaces
PR #2263. It follows `fix/pr-fix-command-config-keys`, which made the registry of such keys data, and
`fix/pr-fix-helper-paths`, which finds the file a helper's name runs. It adds no caller: a later PR of this stack
runs `check` before the fix loop's git commands.

## Motivation

A git config value can name a program for git to run: a credential helper, a filter, a signing program. Before the
fix loop runs git in a worktree, it needs to know that every such value in every scope is one it has approved, and
that the program the value names is a file the worktree cannot change.

## Changes in Detail

1. `config/pr-lifecycle/fix-helpers.edn` (new): the link limit, the credential helper key, the entries that allow a
   value, and the exempt keys.
   1. Each entry names the keys it applies to, a program name, a prefix (`""` or `"!"`), its args and, optionally,
      absolute paths the program may also be installed at. The shipped entries cover the osxkeychain, store, cache,
      libsecret and manager credential helpers, `gh auth git-credential`, the three git-lfs filter commands, and
      gpg, gpg2, gpgsm and ssh-keygen for signing.
   2. An exempt key is `:pinned` (the fix loop's git commands set it with `-c`), `:expanded` (`include.path` and
      `includeIf.*.path`, whose files the listing expands) or `:never-read` (read by none of the git subcommands
      the fix loop runs).
2. `fix-helper-rules` (new): `HelperRules`, a closed malli schema for that file, and `rules`, the file checked
   against it when the namespace loads, with a default link limit of 40. A bad file, or a key regex that does not
   compile, throws.
3. `fix-helper-match` (new):
   1. `judged?`: a key is judged when it matches the registry (`dag/command-config-keys`, added to the
      dag-executor interface) and no exempt key.
   2. `allowed`: the exact texts an entry allows for a key, each the prefix, a program form and the args, joined by
      single spaces. The program forms are its bare name, the file that name is found as, and each of its paths.
      Under a credential helper key an entry with no prefix gives instead of its bare name the name after
      `git-credential-`, which git runs as `git credential-<name>` through the shell.
   3. `verdict`: nil when the value equals an allowed text whose program resolves, or is an empty credential helper.
      Otherwise the reason:
      1. `:not-allowed`: no entry allows that text;
      2. `:program-unresolved`: an entry does, but its program is not found by `fix-helper-paths/program-path`, or
         an absolute form is not a regular file with its owner execute bit outside the worktree and its git dirs;
      3. `:git-not-in-exec-path`: a credential short name, and the `git` the shell would find is not the one in
         git's exec path.
4. `fix-helpers` (new): `check` runs `git --exec-path`, `git rev-parse` for the top level and git dirs, and
   `git config --show-origin --show-scope --includes --list -z` under the fix path's deadline. It returns nil
   when every judged value is allowed, else `:fix-helper-refused`, whose message names each refused key with its
   scope, origin and reason and leaves the value out. It returns `:fix-helper-unreadable` when any of the three
   cannot be read. includeIf conditions are met as the checkout is now, so the caller runs `check` on the HEAD,
   branch and remotes of the command it guards, right before it. An interrupt of these reads, returned by
   `bounded-git/run` with the thread's flag set or thrown, throws InterruptedException with the flag set, and an
   Error is rethrown, so a cancelled fix loop does not read as an unreadable config.
5. Six messages in `messages/system.edn` for the refusals.

Keys in the registry with no entry and no exemption, such as `core.pager` and `core.editor`, are refused with any
value.

## Testing Plan

1. `fix-helper-rules-test`:
   1. `test-the-allowlist-file-is-checked-against-its-schema`: the shipped file loads, the default link limit
      applies, and 11 malformed variants throw.
   2. `test-each-pinned-key-is-set-by-the-fix-loop-git-options`: each pinned key's pin is a `-c` key of
      `git-dir/hooks-disabled-args`.
2. `fix-helper-match-test`, in temp layouts:
   1. `test-exempt-and-unregistered-keys-are-not-judged`.
   2. `test-an-approved-value-is-accepted-in-each-form`: short names, absolute paths, `!gh` by name and path, an
      empty helper, git-lfs with its args, gpg, and a program at one of an entry's paths.
   3. `test-a-value-that-is-not-exactly-an-entry-is-refused`: extra, missing or doubled spaces, a tab, other args, a
      `!` the entry lacks, a helper's full program name under a credential key, the wrong key, a program at a path
      the entry does not name, a key without a value, and a credential entry with no `git-credential-` program by
      its bare name.
   4. `test-a-value-whose-program-does-not-resolve-is-refused-as-such`: a program PATH or the exec path lacks, a
      PATH in the worktree, a `:paths` file that is not executable, is a directory or is in the worktree, and a
      shell `git` outside the exec path.
3. `fix-helpers-test`:
   1. `test-a-listing-is-read-as-scope-origin-key-and-value`: values with newlines, empty values, keys without
      values, and malformed output.
   2. `test-a-listing-refuses-each-judged-value-the-allowlist-does-not-approve`: refusals carry key, scope, origin
      and reason but no value, and the message names them.
   3. `test-git-output-is-read-only-from-a-run-that-succeeds`: a run that exits 1, or throws an ex-info, gives nil.
   4. `test-an-interrupt-of-a-git-read-is-rethrown-with-the-flag-set`: an interrupted result with the flag set or
      not, a timed-out result with the flag set, and an InterruptedException as an ex-info's cause each make
      `check` throw InterruptedException with the flag set; an Error is rethrown.
   5. `test-the-check-reads-git-and-judges-with-its-roots`: with git's answers stubbed, a PATH entry in a git dir
      refuses the value, and a missing exec path, wrong root count or missing listing is unreadable.
4. `fix-helpers-integration-test` (miniforge project, real git):
   1. `test-the-check-judges-every-scope-and-an-included-file`: approved helpers pass; refused values in the global
      config, an included file and the command scope (`GIT_CONFIG_COUNT`) are each named by key, scope and origin;
      a credential short name passes when git's exec path holds `git`; a directory that is no repository is
      unreadable.
   2. `test-a-never-read-key-runs-nothing-on-the-fix-loop-subcommands`: every never-read key, and an alias named
      for each subcommand, set to a script that leaves a marker; each of the 16 subcommands the fix loop runs
      succeeds and leaves no marker, while the same script run as an alias does.
5. Under babashka: the three component namespaces, 11 tests, 95 assertions passed; the project namespace, 2 tests,
   79 assertions passed.
6. Under babashka, 47 mutants, all killed, with the restored namespaces' 13 tests and 174 assertions passing.
   Among them: each schema constraint loosened, regexes matched in part, args joined without spaces, an absolute
   path not checked for its place, file type or execute bit, a credential full name accepted as a short name, the
   shell's `git` not compared, the unresolved reason dropped, exempt keys judged, the listing's framing not
   checked, values kept in refusals, a failed or throwing git run read, an interrupt (returned, flagged or
   thrown) or an Error not rethrown, roots not counted or not passed, and includes turned off.
7. On the JVM, the three component namespaces, `*warn-on-reflection*` on and no warning in the new namespaces: 11 tests,
   95 assertions, 0 failures, 0 errors. Six passes in one JVM, each even pass in reverse order: 66 tests, 570
   assertions. The slowest best warm pass was 10 ms (`test-a-value-that-is-not-exactly-an-entry-is-refused`, first pass
   14 ms). The project namespace, as `bb test:integration` runs it: 2 tests, 79 assertions, 0 failures, 0 errors.

## Size

596 reportable lines, under the 600-line budget: 247 source, 349 test, counted from the merge of
`fix/pr-fix-command-config-keys` into `fix/pr-fix-helper-paths`. Five commits, of 99 lines (the allowlist file, its
schema and the registry in the dag-executor interface), 188 (`fix-helper-match`), 178 (`fix-helpers` and its
messages), 102 (the project test) and 43 (an interrupt of `check`'s git reads rethrown).

## Deployment Plan

No migration. Nothing calls `check` yet.

## Security Considerations

`check` runs only `git --exec-path`, `git rev-parse` and `git config --list`, which run no program the config names.
Values are compared whole as strings and never parsed. Refusals name keys, scopes and origins and never values, so a
credential in a value does not reach a log.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
Follows `fix/pr-fix-command-config-keys` and `fix/pr-fix-helper-paths`, and opens after both merge. Replaces the
helper check of #3436 (`fix/pr-fix-helper-rules`).

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
