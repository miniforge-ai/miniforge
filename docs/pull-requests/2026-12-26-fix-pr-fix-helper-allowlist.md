<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(pr-lifecycle): check a worktree's git helpers against an allowlist

## Overview

Adds the fix loop's helper allowlist and `fix-helpers/check`, which lists a worktree's git config and refuses each
value of a key that runs a program unless the allowlist approves that exact value. Part of the stack that replaces
PR #2263. It follows #3623 (`fix/pr-fix-command-config-keys`, merged), which made the registry of such keys data,
and #3624 (`fix/pr-fix-helper-paths`, merged), which finds the file a helper's name runs. It adds no caller: a later
PR of this stack runs `check` before the fix loop's git commands.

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
   1. `judged?`: a key is judged when it matches the registry (`dag/command-config-keys`, added to the dag-executor
      interface) and no exempt key, or when more than one registry regex matches it (`several-readings?`). Such a key is
      refused whatever its value, even when an exemption or an allowlist entry matches it: neither is tied to one
      registry regex, so neither is taken to cover every reading. `matches?` and `credential-key?` compile their
      patterns with `(?s)`, so `.` also matches the carriage return, U+0085, U+2028 and U+2029 that git takes in a
      subsection name.
   2. `allowed`: the exact texts an entry allows for a key, each the prefix, a program form and the args, joined by
      single spaces. The program forms are its bare name, the file that name is found as, and each of its paths.
      A found file or a path is accepted only when `path-status` accepts its spelling: absolute, with ASCII letters,
      digits and `.`, `_`, `+`, `,`, `@`, `-` and `/` only, which the shell git runs the value through reads as one
      word, as written, and which holds no `%` for git to replace.
      Under a credential helper key an entry with no prefix gives instead of its bare name the name after
      `git-credential-`, which git runs as `git credential-<name>` through the shell.
   3. `verdict`: nil when the value equals an allowed text whose program resolves, or is an empty credential helper.
      Otherwise `{:reason}`:
      1. `:not-allowed`: no entry allows that text;
      2. `:program-unresolved`: an entry does, but its program is not found by `fix-helper-paths/program-path`, or
         an absolute form is not a regular file with its owner execute bit outside the worktree and its git dirs;
      3. `:program-path-not-literal`, with `:path`: an entry does and its program is found, but at a path
         `path-status` does not accept;
      4. `:git-not-in-exec-path`: a credential short name, and the `git` the shell would find is not the one in
         git's exec path.
4. `fix-helpers` (new): `check` runs `git --exec-path`, `git rev-parse` for the top level and git dirs, and `git config
   --show-origin --show-scope --includes --list -z` under the fix path's deadline. It takes a relative worktree path
   from the directory this process runs in, git's exec path as git prints it less the newline it ends with, and the top
   level and git dirs as lines of git's output split on newlines only, so a path ending in a carriage return keeps it. A
   key that more than one registry regex matches is refused as not on the allowlist whatever its value. It returns nil
   when every judged value is allowed, else `:fix-helper-refused`, whose message names each refused key, without the
   user and password a URL in it can hold (`checkout-config/without-userinfo`, which this PR makes public), with its
   scope, origin and reason, and the path a `:program-path-not-literal` refusal names, and leaves the value out. It
   returns `:fix-helper-unreadable` when any of the three cannot be read. includeIf conditions are met as the checkout
   is now, so the caller runs `check` on the HEAD, branch and remotes of the command it guards, right before it. An
   interrupt of these reads, returned by `bounded-git/run` with the thread's flag set or thrown, throws
   InterruptedException with the flag set, and an Error is rethrown, so a cancelled fix loop does not read as an
   unreadable config.
5. Seven messages in `messages/system.edn` for the refusals.
6. `fix-helper-paths/inside?`, from #3624: its docstring now names a limit, that a hard link is not seen, so a file
   outside with a second name in the worktree or a git dir is outside, and why whether its owner could change it
   stays with the caller. The commit changes only that docstring. It is in this PR, not #3624, so that #3624's CI
   run is not restarted.

Keys in the registry with no entry and no exemption, such as `core.pager` and `core.editor`, are refused with any
value. Among them are the keys git-lfs runs, which the registry lists since #3666: an extension's `clean` and
`smudge`, and a custom transfer agent's `path` and `args`, in the spellings git-lfs reads.

The limit of `path-status`: a helper installed at a path holding any other character, such as a space, a letter
outside ASCII, `~` or `%`, is refused even when that path is safe, with a message that says the program is found
there and which characters the check accepts. Such a helper passes when the value names it by its bare name and
PATH finds it, or when it is installed at a path spelled with the accepted characters.

## Testing Plan

1. `fix-helper-rules-test`:
   1. `test-the-allowlist-file-is-checked-against-its-schema`: the shipped file loads, the default link limit
      applies, and 11 malformed variants throw.
   2. `test-each-pinned-key-is-set-by-the-fix-loop-git-options`: each pinned key's pin is a `-c` key of
      `git-dir/hooks-disabled-args`.
2. `fix-helper-match-test`, in temp layouts:
   1. `test-exempt-and-unregistered-keys-are-not-judged`: also a registry key, and a credential helper key, whose
      subsection holds a carriage return, U+0085, U+2028 or U+2029.
   2. `test-an-approved-value-is-accepted-in-each-form`: short names, absolute paths, `!gh` by name and path, an
      empty helper, git-lfs with its args, gpg, and a program at one of an entry's paths.
   3. `test-a-value-that-is-not-exactly-an-entry-is-refused`: extra, missing or doubled spaces, a tab, other args, a
      `!` the entry lacks, a helper's full program name under a credential key, the wrong key, a program at a path
      the entry does not name, a key without a value, and a credential entry with no `git-credential-` program by
      its bare name.
   4. `test-a-value-whose-program-does-not-resolve-is-refused-as-such`: a program PATH or the exec path lacks, a
      PATH in the worktree, a `:paths` file that is not executable, is a directory or is in the worktree, and a
      shell `git` outside the exec path.
   5. `test-a-path-the-shell-would-not-read-as-written-is-refused`: a program found in a PATH directory, or an
      entry's `:paths` file, whose path holds `$( )`, a space, a `;` or a `%` is refused as
      `:program-path-not-literal` with its path; the bare name is still accepted.
   6. `test-the-keys-git-lfs-runs-are-judged`: an extension's `clean` and `smudge` keys and a custom transfer
      agent's `path` and `args` keys, also in another case, with İ for i, with ſ for s, and an agent's `path` in
      another section, are judged; git-lfs keys that run nothing are not.
   7. `test-a-key-two-registry-entries-match-is-judged-whatever-one-exempts`:
      `alias.lfs.customtransfer.agent.path`, which the alias and custom transfer regexes match, is judged and read
      two ways; `alias.st` is not judged; `credential.helper` is read one way; with a second registry regex for
      `alias.x`, which concerns no git-lfs key, `alias.x` is judged.
3. `fix-helpers-test`:
   1. `test-a-listing-is-read-as-scope-origin-key-and-value`: values with newlines, empty values, keys without
      values, and malformed output.
   2. `test-a-listing-refuses-each-judged-value-the-allowlist-does-not-approve`: refusals carry key, scope, origin
      and reason but no value, and the message names them; a refused credential helper key whose URL holds a user
      and a token is named without them in the refusals and the message, and the token is nowhere in the result.
   3. `test-git-output-is-read-only-from-a-run-that-succeeds`: a run that exits 1, or throws an ex-info, gives nil.
   4. `test-an-interrupt-of-a-git-read-is-rethrown-with-the-flag-set`: an interrupted result with the flag set or
      not, a timed-out result with the flag set, and an InterruptedException as an ex-info's cause each make
      `check` throw InterruptedException with the flag set; an Error is rethrown.
   5. `test-the-check-reads-git-and-judges-with-its-roots`: with git's answers stubbed, a PATH entry in a git dir
      refuses the value, and a missing exec path, wrong root count or missing listing is unreadable.
   6. `test-the-exec-path-keeps-each-character-but-the-newline`: an exec path ending in a space that links into the
      worktree is refused, beside the same path without the space outside it, which is accepted.
   7. `test-a-relative-worktree-path-is-judged-from-where-it-points`: with the worktree path `.`, an approved helper
      on a PATH outside it is accepted.
   8. `test-a-program-found-at-a-path-the-check-does-not-accept-is-named`: a program found at a path with a space
      gives a refusal naming the path, and a message saying the program is found there, not that it is not found.
   9. `test-a-root-keeps-a-carriage-return-git-prints`: a git dir whose path ends in a carriage return, beside the
      same path without it, and a PATH entry in the first: the value is refused.
   10. `test-a-command-git-lfs-runs-is-refused`: each of those commands, also under the İ and ſ spellings, is refused
       as not on the allowlist.
   11. `test-a-value-one-reading-of-a-key-approves-is-refused-under-another`: an empty helper under
       `credential.lfs.customtransfer.agent.path.helper` and `./run.sh` under `alias.lfs.customtransfer.agent.path`
       are refused; an empty `credential.helper` is not. With a second registry regex for `credential.x.helper`, an
       empty helper there is refused, and with the shipped registry it is not.
4. `fix-helpers-integration-test` (miniforge project, real git):
   1. `test-the-check-judges-every-scope-and-an-included-file`: approved helpers pass; refused values in the global
      config, an included file and the command scope (`GIT_CONFIG_COUNT`) are each named by key, scope and origin;
      a credential short name passes when git's exec path holds `git`; a directory that is no repository is
      unreadable.
   2. `test-the-commands-git-lfs-runs-are-refused-under-the-keys-git-lists`: commands set with the section and name
      in capitals, a subsection in mixed case, İ for i, ſ for s, and an agent's `path` in another section are each
      refused, under the key git lists.
   3. `test-a-never-read-key-runs-nothing-on-the-fix-loop-subcommands`: every never-read key, and an alias named
      for each subcommand, set to a script that leaves a marker; each of the 16 subcommands the fix loop runs
      succeeds and leaves no marker, while the same script run as an alias does.
5. Under babashka: the three component namespaces, 20 tests, 151 assertions passed; the project namespace, 3 tests,
   80 assertions passed.
6. Under babashka, 80 mutants, all killed, with the restored namespaces passing.
   Among them: each schema constraint loosened, regexes matched in part, args joined without spaces, an absolute
   path not checked for its place, file type or execute bit, a credential full name accepted as a short name, the
   shell's `git` not compared, the unresolved reason dropped, exempt keys judged, the listing's framing not
   checked, values kept in refusals, a failed or throwing git run read, an interrupt (returned, flagged or
   thrown) or an Error not rethrown, roots not counted or not passed, and includes turned off. Then 11 for the four
   fixes: `(?s)` dropped from `matches?` and from `credential-key?`; the exec path trimmed of whitespace; a relative
   worktree path kept; any absolute path accepted, `%` accepted, the found file's path or an entry's path not
   checked, a path not accepted read as unresolved, the refusal or its message without the path. Then 2 for the
   next two fixes: a refused key kept whole, and the roots split on any line ending. Then 7 for the git-lfs rows: the
   registry's git-lfs entry dropped, its custom transfer `path` entry dropped, and the git-lfs entry taken only in
   its two lowercase spellings. Then 5 for a key read two ways: `judged?` without its `several-readings?` branch
   (killed by both new tests), `refusals` without it, and `several-readings?` counting from one regex or from three.
7. On the JVM, the three component namespaces, `*warn-on-reflection*` on and no warning in the new namespaces: 20 tests,
   151 assertions, 0 failures, 0 errors. Six passes in one JVM, each even pass in reverse order: 120 tests, 906
   assertions. The slowest best warm pass was 15 ms (`test-a-path-the-shell-would-not-read-as-written-is-refused`);
   the four new component tests took 1 ms or less. The project namespace, six passes in one JVM: 3 tests and 80
   assertions on the first pass, 18 tests and 480 assertions in all, 0 failures, 0 errors; the git-lfs test's best
   warm pass was 349 ms.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 809 of 600 reportable lines (295 source, 514 test), counted from main (2e7c7ee414). The PR
was at 596 when Copilot's review found four defects in code it adds: a key whose subsection holds a line terminator not
matched, git's exec path trimmed of its whitespace, a relative worktree path refusing every bare helper, and a program
path inserted into a value the shell would not read as written. Each is fixed here, with its tests, so that none reaches
main through this PR. A later review found two more, fixed here the same way: a refused key named with the user and
password a URL in it can hold, and a root git prints ending in a carriage return read without it. A third found the
commands git-lfs runs not judged: #3666 added their keys to the registry, and the rows here show them refused. A
fourth found that an exemption or allowlist entry for one regex of the registry also approved a key that another
regex matches; such a key is now refused whatever its value.

Commits: 99 lines (the allowlist file, its schema and the registry in the dag-executor interface), 188
(`fix-helper-match`), 178 (`fix-helpers` and its messages), 102 (the project test), 43 (an interrupt of `check`'s git
reads rethrown), 20 (`(?s)`), 25 (the exec path), 24 (a relative worktree path), 105 (`path-status`), 18 (a refused key
named without the user and password in its URL), 26 (a root keeps a carriage return), 7 (the `inside?` docstring), 38
(the git-lfs rows) and 60 (a key read two ways). Each is under the 200-line commit budget; merges add no lines to the
count.

## Deployment Plan

No migration. Nothing calls `check` yet.

## Security Considerations

`check` runs only `git --exec-path`, `git rev-parse` and `git config --list`, which run no program the config names.
Values are compared whole as strings and never parsed. Refusals name keys, without the user and password a URL in a key
can hold, scopes and origins, and for `:program-path-not-literal` the program path the check found on PATH or in the
allowlist; never values, so a credential in a value does not reach a log.

## Related Issues/PRs

Part of the stack that replaces PR #2263 (`fix/pr-monitor-cli-wiring`), which was over the 600-line PR budget.
Follows #3623 (`fix/pr-fix-command-config-keys`), #3624 (`fix/pr-fix-helper-paths`) and #3666
(`fix/command-config-lfs-keys`), all merged. Replaces the helper check of #3436 (`fix/pr-fix-helper-rules`).

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
