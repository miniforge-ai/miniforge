<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(lint): a linter of the whole repository gets its own base comparison

## Overview

The `:lint` gate runs each declared linter over the changed files it names
and excuses findings the task's base commit already reports. That works for
a linter that prints `path:line:message` findings on the files it is given.
A linter may now declare `:scope :repository` for a check of the whole
repository, whose report names no changed file, and the gate gives such a
linter a base comparison of its own. A linter run that a signal ended is now
marked as a check that never finished.

## Motivation

miniforge-ai/miniforge#3472 adds the bb task classpath check to the `:lint`
gate. It checks every task in `bb.edn`, whatever files changed, and its
report has no `path:line:message` findings. Under the existing comparison, a
classpath failure already on main would deny every task that touches a
Clojure or EDN file. A change that only deletes a namespace a task requires
would never run the check, because the gate gives a linter only files that
exist.

A process a signal ended, such as an out-of-memory kill, exits 128 plus the
signal. The base comparison already read such a run as one that did not
finish, but its gate error did not carry `:check/unfinished`. The next
implement round was then asked to fix code the check never finished reading.

This is the gate part of #3472, moved here so that each PR stays within the
size budget. #3472 declares the first `:scope :repository` linter.

## Changes in Detail

1. **`:scope` in the linter declaration.** `lint.declaration/Linter` takes an
   optional `:scope`, `:changed-files` (the default) or `:repository`. For a
   `:repository` linter the paths only decide that it runs, and it prints
   only what fails, without source positions or timings.
2. **A base comparison for a linter of the whole repository.**
   `lint.base/repository-outcome` runs the linter again in the base tree.
   The gate warns instead of denying when that run also fails and prints
   each of the change's lines, unchanged, at least as often. Otherwise the
   denial shows the lines the base run lacks, then the lines it shares
   (`:lint/repository-base-shared`). A base run that passes, or a change's
   run that did not end on its own, still denies with the whole report. The
   base run is given only the changed files the base holds, and runs when
   there are none, since the paths do not limit what it checks.
3. **Lines compare exactly.** The existing comparison reads every run of
   digits as the same number, so `version2/interface` would match the base's
   `version1/interface`. A `:repository` linter's lines are compared
   unchanged.
4. **A deletion runs a linter of the whole repository.** The gate lists
   changed files with `--diff-filter=ACMRT`, which leaves deletions out.
   `declaration/deleted-paths` lists the deleted files with rename detection
   off, so a file moved to an extension no linter covers is still listed
   where it was. `declared-result` gives a `:repository` linter the deleted
   paths too. A `:changed-files` linter is still given only files that
   exist. When git cannot list the deleted files, the declared check cannot
   run and the gate denies, as when it cannot list the changed ones.
5. **A run a signal ended is unfinished.** `finding/ended-by-signal?` is true
   for an exit of 128 or more, the reading `lint.base` already used, and
   `lint.base`'s `finished?` now calls it. `run-error` gives such a run the
   `:lint/killed` message, which names the exit, and `:check/unfinished`, so
   no phase asks the implementer to fix it (`phase.interface.gate`).
6. **The existing comparison is unchanged.** `base-warning` and `base-noted`
   take their message key, and `base-output` becomes `base-run`, which
   returns the run; its caller keeps the check that there are base files.
7. **Three new gate messages.** `:lint/repository-base-failed` tells the
   implementer that the check fails the same way at the task's base, so the
   failure does not block. `:lint/repository-base-shared` follows a denial's
   own lines with the ones the base run shares, which do not block.
   `:lint/killed` says that a signal ended the check, and with which exit,
   so the reader knows the denial says nothing about the code.

The linters declared on main, stratum-lint and clj-kondo, declare no scope
and keep the existing comparison. For them, only item 5 changes what the
gate does. The gate runs one more `git diff` per check.

## Testing Plan

- The gate's lint tests (`check-test`, `finding-test`, `base-test`,
  `command-test`, `capsule-test`): 46 tests, 156 assertions, 0 failures.
- Gate tests with a stand-in linter of the whole repository:
  - With a base that already fails and an unrelated edit, the gate passes
    with a warning. It also passes when the base fails two ways and the
    change fixes one.
  - With a passing base, the gate denies. It also denies when the failure
    differs from the base's only in a digit.
  - With one more failure than the base, the denial shows only the new line
    and lists the shared line after it.
  - A change that only deletes a file a task requires is denied, as is one
    that moves it to an extension no linter covers.
  - A check a signal ends in both trees, after the same lines, is denied as
    unfinished.
  - A `:changed-files` linter is not given a deleted file.
- `finding-test`: an exit of 137 is marked unfinished, with the exit in the
  reason and without the linter's output. An exit of 127 is not marked.
- With `killed?` taken out of the clause that marks a run unfinished, two
  assertions fail and two throw. With `--no-renames` taken out of
  `deleted-paths`, the move test fails.
- stratum-lint and clj-kondo report nothing on the changed files.
- The pre-commit hook's test run.

## Deployment Plan

The gate reads `:lint/linters` at a task's base commit. No linter on main
declares `:scope`. A linter declaration is a closed map, so a miniforge built
before this change rejects one that does. Once #3472 declares one, run
miniforge from a checkout that includes this change.

## Related Issues/PRs

- miniforge-ai/miniforge#3472, which declares the first linter of the whole
  repository and depends on this change.

## Checklist

- [x] `:scope` in the linter declaration
- [x] Base comparison for a linter of the whole repository, compared line for
      line, with regression tests
- [x] Deleted and moved files run such a linter, with regression tests
- [x] A run a signal ended is unfinished, with regression tests
- [x] Linters that declare no scope keep the existing comparison
