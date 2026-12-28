<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): the git config keys that run a program, as data

## Overview

Moves the host git guard's list of git config keys that make git run a program, or load config that can, from code
into `config/dag-executor/command-config-keys.edn`, checked against a malli schema. Adds a configured hook's command
(`hook.<name>.command`, `hook.command`, git 2.54 and later) to the list. Part of the stack that replaces PR #2263.

## Motivation

The guard held these regexes inside `command-config-pattern`. Data in a checked EDN file can be read by other checks
without a second list, and the schema stops a malformed entry at load. A configured hook runs a command as a hooks
directory's hook does, so the guard reports a change to one.

## Changes in Detail

1. `config/dag-executor/command-config-keys.edn`: the guard's regexes, unchanged, plus `hook\.(.*\.)?command`. Each
   is a regex over the whole key, lowercase, in the syntax POSIX extended regexes and Java share.
2. `command-config` (new, Layers 0 to 2): `KeyPatterns`, the schema (a closed map with a non-empty vector of
   non-empty regexes without whitespace); `checked-keys`, which reads EDN text, compiles each regex as Java does, and
   throws when the text does not fit or an entry does not compile; and `key-patterns`, the shipped file's regexes,
   read once.
3. `host-git-guard/command-config-pattern` joins `command-config/key-patterns` into one anchored regex. Its docstring
   names configured hooks.
4. A regex Java compiles can still be one git refuses. On git 2.54.0, `git config --get-regexp` exits 6 ("invalid key
   pattern") for `(?i)`, a lazy `*?`, a `(?:...)` group and an empty group, all of which Java compiles. The file keeps
   to the syntax POSIX extended regexes and Java share, and the guard's tests that run git hand the shipped list to
   `git config --get-regexp`, so a shipped entry git refuses fails them.

## Testing Plan

1. `command-config-test`, `test-the-key-file-is-checked-against-its-schema`: the shipped file loads; no list, an
   empty list, an empty or whitespace-only regex, a regex Java cannot compile (`[` after a valid entry, and
   `core\.(pager`), and another key each throw.
2. `host-git-guard-test`, `command-config-pattern-selects-keys-that-run-programs-test`: `hook.lint.command` and
   `hook.command` are watched. A new case searches for keys as `git config --get-regexp` does, unanchored, and finds
   none of `include.pathx`, `x.alias.st`, `core.pagerx` and `my.credential.helper.y`: the joined regex is anchored.
3. Under babashka, `command-config-test` and `host-git-guard-test`: 19 tests, 121 assertions passed.
4. Under babashka, 9 mutants, all killed, with the restored namespaces' 19 tests and 121 assertions passing: an empty
   list (K1), an empty regex (K2), a regex with whitespace (K3) or another key (K4) accepted; the configured hook's
   command (K5) or aliases (K7) left out of the file; the joined regex not anchored (K6); a regex Java cannot compile
   accepted (K8); a `(?:x)` entry, which Java compiles and git refuses, added to the shipped file, which
   `host-git-guard-test/hooks-path-set-inside-a-linked-worktree-is-drift-test` fails on (K9).
5. On the JVM, `command-config-test` with `host-git-guard-test`, `*warn-on-reflection*` on and no warning in
   `command-config` or `host-git-guard`: 19 tests, 121 assertions, 0 failures, 0 errors. Six passes in one JVM, each
   even pass in reverse order: 114 tests, 726 assertions. The tests this PR adds or changes had a best warm pass of 0 ms
   (`test-the-key-file-is-checked-against-its-schema`, first pass 135 ms) and 0 ms
   (`command-config-pattern-selects-keys-that-run-programs-test`, first pass 1 ms).

## Size

97 reportable lines, under the 600-line budget: 71 source with the EDN file, 26 test. Two commits, of 93 and 12
lines, and a merge of main that adds none.

## Deployment Plan

No migration. The guard watches the same keys as before, plus a configured hook's command.

## Security Considerations

The guard reports a change to a configured hook's command between its snapshots, as it does for the other keys in the
list. The file is read from the component's resources only.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget. The
registry first appeared in #3436 (`fix/pr-fix-helper-rules`); this PR carries it alone, based on main. The fix loop's
helper checks, in later PRs, read this registry.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
