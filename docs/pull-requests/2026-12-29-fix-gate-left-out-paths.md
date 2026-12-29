<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): deny a changed file with a second link or another name on disk

## Overview

The :lint and :format gates give a declared command only the changed files it may rewrite in place: regular files
with one link, found on disk under the name git lists. They left every other changed file out with a warning. They
now deny, in every mode, when a file a declared command covers is left out because it has more than one link, or
because the name git lists is not its own name on disk. A symbolic link, a directory, a submodule or a vanished path
is still left out with a warning, as before.

## Motivation

A linter or formatter that rewrites a file with a second link changes it under its other names too, so the gate does
not give it one. A file found on disk under another name (a linked directory on the way, a name in another case on a
file system that ignores case, another Unicode form, or a name that is not UTF-8) may not be the file git listed, so
the gate does not give it one either. Either way no declared command checks the file, and a warning let the change
pass unchecked. The gates now say which files these are and how to give each a single link or its own name.

## Changes in Detail

1. `gate.lint.path-check`:
   1. `in-place-script` prints, for each path, a letter and the path, NUL-ended: `I` for a file a command may rewrite
      in place, `N` for a regular file `realpath` resolves to another name, `H` for one that resolves to itself and has
      more than one link, and `L` for anything else. `kinds` maps the letters.
   2. `in-place` returns `{:in-place :misnamed :hard-linked}`, each in the order of the paths given, or nil when the
      check cannot run. A path holding U+FFFD is not handed to the script; it, a path the script does not print back
      as handed, and a path with an unknown letter are misnamed. `L` paths are in none of them.
   3. `accounted`: the paths a command is given or a gate refuses. `refused-entries`: one error per kind, naming the
      paths of that kind that a declared entry covers.
2. `gate.lint.check`: `refused-entries` adds `:lint-hard-linked` and `:lint-misnamed` errors for the linters of the
   changed files, whether or not the lint is required. A linter of the whole repository checks those files either
   way. The left-out warning names only what `accounted` leaves.
3. `gate.format.check`: the same with `:format-hard-linked` and `:format-misnamed`.
4. `messages/en-US.edn`: `:lint/hard-linked`, `:lint/misnamed`, `:format/hard-linked` and `:format/misnamed`, each
   saying why the files were not given to a command and how to fix them. `:lint/left-out`, `:lint/required-left-out`
   and `:format/left-out` now name only symbolic links and files that are not regular.

## Testing Plan

1. `path-check-test`:
   1. `test-the-in-place-check-sorts-paths-by-the-letter-printed` (new): `git-change/run` stubbed to print each
      letter, a path changed, a path left out, an unknown letter and a U+FFFD path; the sorting, the order, the paths
      handed to the script, and nil when the script cannot run.
   2. `test-a-linter-is-given-no-linked-path`: on the host and in the capsule, the hard-linked file now denies for a
      linter of the changed files and passes for one of the repository.
   3. `test-a-linter-is-given-no-path-text-cannot-name`: the file named with a byte that is not UTF-8 now denies as
      misnamed. macOS refuses such a name, so these rows run on Linux only.
2. `format-test`: the same rows for the :format gate.
3. `git-failed-read-test`: its stand-in for `in-place` returns the new shape.
4. `left-out-paths-integration-test` (new, projects/miniforge/test, real git), for each gate, the lint not required:
   1. `test-a-changed-file-with-a-second-link-denies`: a new `src/b.clj` that is a second link to `.git/config` is
      named and denies, and `.git/config` is unchanged; a new `notes.md` linked the same way, which no command covers,
      is not named.
   2. `test-a-changed-file-git-names-in-another-case-denies`: on a file system that ignores case, `src/Case.clj` at
      the base, changed on disk as `src/case.clj`, is named as misnamed and is unchanged. It runs only where the file
      system ignores case, such as macOS by default.
   3. `test-a-changed-symbolic-link-passes-with-a-warning`: a new symbolic link passes with the left-out warning.
5. Under babashka, 11 mutants, all killed: a hard-linked file marked in place; a file resolving to another name taken
   as its own; a symbolic link taken as a regular file; each of the four refusals dropped; a refusal naming paths no
   entry covers; a hard-linked file also named as left out; an unknown letter taken as in place; a U+FFFD path handed
   to the script.
6. Under babashka, at the merge of main 67efd83b76, the gate's 62 component and project test namespaces: 557 tests, 2648
   assertions, 10 failures and 1 error. The failures are the ten rows whose file name is not UTF-8, as on the JVM: macOS
   refuses such a name, so they cannot run on macOS, and they run in CI on Linux. The error is
   `test-a-capsule-read-passes-on-an-interrupt-or-error-an-exec-carries`, which errs under babashka on main too and
   which this PR does not change.
7. On the JVM, `*warn-on-reflection*` on and no warning in the changed namespaces. `path-check-test`, `format-test`
   and `git-failed-read-test`: 28 tests and 143 assertions on the first pass, 0 errors, and 10 failures, all in the
   rows whose file name is not UTF-8, which macOS refuses to create; 6 of them fail on main too. The new component
   test's best warm pass was 1 ms or less. The project namespace, six passes in one JVM: 3 tests and 12 assertions on
   the first pass, 18 tests and 72 assertions in all, 0 failures, 0 errors; its tests' best warm passes were 637 to
   657 ms, so they are project tests.

## Size

327 reportable lines from main (67efd83b76), under the 600-line budget: 165 source, 162 test. Three commits, of 105 (the
in-place check sorts each path, with what the gates do unchanged), 141 (the refusals and their messages) and 85 (the
project test).

## Deployment Plan

No migration. A change with a hard-linked or misnamed file that a declared linter or formatter covers now denies at
that gate, with a message naming the files and the fix.

## Related Issues/PRs

Follows #3669 (`fix/gate-checkout-below-top`), merged.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
