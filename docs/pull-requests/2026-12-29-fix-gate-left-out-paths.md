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
      more than one link, and `L` for anything else. `kinds` maps the letters. It and `absent-script` read the working
      directory with the same `x` sentinel as each resolved path, so a checkout whose name ends in a line break is
      read as itself.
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
   3. `test-a-working-directory-whose-name-ends-in-a-line-break-is-read-as-itself` (new): in a directory named `r`
      and a line break, a file is in place and a deleted path absent.
   4. `test-a-linter-is-given-no-path-text-cannot-name`: the file named with a byte that is not UTF-8 now denies as
      misnamed. macOS refuses such a name, so these rows run only where `undecodable-names?` holds (Linux), and the
      test prints a SKIP line elsewhere; the row that the unchanged U+FFFD file is not rewritten runs everywhere. In
      CI on Linux, at 7ef8f80bcc, the polylith suite ran `path-check-test` (7 tests, 52 assertions) and `format-test`
      (14 tests, 55 assertions) with 0 failures and 0 errors in each of the three projects; the same counts on macOS
      had 6 and 4 failures, all in these rows.
2. `format-test`: the same rows for the :format gate, with its own SKIP line.
3. `git-failed-read-test`: its stand-in for `in-place` returns the new shape.
4. `left-out-paths-integration-test` (new, projects/miniforge/test, real git), for each gate, the lint not required:
   1. `test-a-changed-file-with-a-second-link-denies`: a new `src/b.clj` that is a second link to `.git/config` is
      named and denies, and `.git/config` is unchanged; a new `notes.md` linked the same way, which no command covers,
      is not named.
   2. `test-a-changed-file-git-names-in-another-case-denies`: on a file system that ignores case, `src/Case.clj` at
      the base, changed on disk as `src/case.clj`, is named as misnamed and is unchanged. It runs only where the file
      system ignores case, such as macOS by default.
   3. `test-a-changed-symbolic-link-passes-with-a-warning`: a new symbolic link passes with the left-out warning.
5. Under babashka, 15 mutants, all killed: a hard-linked file marked in place; a file resolving to another name taken
   as its own; a symbolic link taken as a regular file; each of the four refusals dropped; a refusal naming paths no
   entry covers; a hard-linked file also named as left out; an unknown letter taken as in place; a U+FFFD path handed
   to the script; the working directory read without the sentinel, in each of the two scripts; and the not-UTF-8
   rows run without the guard, in each of the two tests (they then fail on macOS).
6. Under babashka, on macOS, the gate's 62 component and project test namespaces: 558 tests, 2648 assertions, 0
   failures and 1 error, with the two SKIP lines. The error is
   `test-a-capsule-read-passes-on-an-interrupt-or-error-an-exec-carries`, which errs under babashka on main too and
   which this PR does not change.
7. On the JVM, on macOS, `*warn-on-reflection*` on and no warning in the changed namespaces. `path-check-test`,
   `format-test` and `git-failed-read-test`: 29 tests and 133 assertions on the first pass, 0 failures, 0 errors,
   with the two SKIP lines. The new component tests' best warm passes were 1 ms or less and 36 ms. The project
   namespace, six passes in one JVM: 3 tests and 12 assertions on the first pass, 18 tests and 72 assertions in all,
   0 failures, 0 errors; its tests' best warm passes were 637 to 657 ms, so they are project tests.

## Size

377 reportable lines from main (67efd83b76), under the 600-line budget: 169 source, 208 test. Five commits change
code, of 105 (the in-place check sorts each path, with what the gates do unchanged), 141 (the refusals and their
messages), 85 (the project test), 21 (the working directory read with the sentinel) and 51 (the not-UTF-8 rows run
only where the file system takes such a name).

## Deployment Plan

No migration. A change with a hard-linked or misnamed file that a declared linter or formatter covers now denies at
that gate, with a message naming the files and the fix.

## Related Issues/PRs

Follows #3669 (`fix/gate-checkout-below-top`), merged.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
