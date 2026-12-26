<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(lint): the lint gate checks bb task classpaths and names the entries to add

## Overview

`bb check:bb-classpaths` loads the entry namespaces of every `bb.edn` task that
declares `:extra-paths`. Until now only CI ran it, so a miniforge run never saw
it, and a run started with `--no-pr` opens no pull request for CI to check. The
`:lint` gate now runs it. When a namespace is missing, the report names the
`:extra-paths` entries that would put it on the task's classpath.

## Motivation

In a dogfood run that ended on 2026-12-26, the first task added a new component
and listed it in `deps.edn`. Later tasks wired code that requires the
component's interface into the CLI's doctor command. JVM tests passed, but the
`miniforge` task in `bb.edn` does not list the component under `:extra-paths`,
and the spec's scope did not include `bb.edn`.

Two dependent tasks then failed an end-to-end hook test that runs `bb`. Each saw
only `Could not locate ai/miniforge/tech_version_predicates/interface.bb ... on
classpath`. Each replaced the require with `requiring-resolve` and a catch for
the missing file, which rule 212 forbids. Policy review flagged the workaround,
the fixes that followed used up the remaining redirects, and both tasks failed
at the redirect limit.

On the round where the doctor command still required the component directly,
`bb check:bb-classpaths` fails with the same error.

## Changes in Detail

1. **A `:bb-classpaths` linter** in `.miniforge/config.edn`. It runs
   `bb --config tasks/lint/bb.edn lint:bb-classpaths` when a change touches a
   `.clj`, `.cljc`, `.bb` or `.edn` file. The task ignores the file arguments and
   checks every task, because a new require anywhere in a task's load chain can
   break it. The time limit is 120 s. It is declared `:scope :repository`
   (item 6) and prints the report of item 7.
2. **`tasks/lint/bb.edn`** gets the `lint:bb-classpaths` task and puts the
   component's `src` and `resources` on its `:paths`.
3. **The report names the entries to add.** A new `remedy` namespace reads the
   classpath path Babashka could not locate and finds the brick under
   `components/` or `bases/` whose `src` holds it. `failure-lines` then adds
   `Add to the :extra-paths of task <task> in bb.edn: "<brick>/src"
   "<brick>/resources"`, without entries the task already lists, and without
   `resources` for a brick that has none.
4. **Paths in the report are relative to the checkout.** Babashka prints
   absolute file paths. The gate compares the report with the base tree's run
   (item 6), and the base tree is a different directory, so the checkout's
   path is taken out of the captured output.
5. **The report's lines come from a system-locale catalog.** The component gets
   `messages.clj` and `resources/config/bb-task-classpath/messages/system.edn`.
   Its `deps.edn` adds the `messages` component and `resources`, and the root
   `deps.edn` adds the `resources` path.
6. **A linter of the whole repository gets its own base comparison.** The
   gate's existing comparison excuses only `path:line:message` findings on
   changed files, and a classpath report has none. Without this item, a
   classpath failure already on main would deny every task that touches a
   Clojure or EDN file. A linter may now declare `:scope :repository` (the
   default is `:changed-files`). For such a linter, `lint.base/repository-outcome`
   runs it again in the base tree and warns instead of denying when that run
   also fails and prints each of the change's lines, unchanged, at least as
   often. Otherwise the denial shows the lines the base run lacks, then the
   lines it shares. A base run that passes, or a change's run that a signal
   ended, still denies with the whole report. The existing comparison and its
   messages are unchanged; `base-warning` and `base-noted` now take their
   message key.
7. **The gate's report lists only what fails.** `check-all!` takes
   `:report :findings`, which `lint:bb-classpaths` passes. A task that loads
   prints nothing. A failed task prints its header, the lines of Babashka's
   report that start with `Message:`, and the remedy line. The source
   positions and stack trace are left out, because an edit to any file in the
   require chain moves them, and a failure already on main would then differ
   from the base run's. A passing task's line is left out for the same
   reason: a change that fixes one of two failing tasks, or adds a task that
   loads, would otherwise print a line the base lacks. With neither, the gate
   compares lines exactly, so a different missing namespace is a new failure
   even when it differs only in a digit. `bb check:bb-classpaths` still
   prints the whole report (`:report :full`, the default), and its line for a
   task that loads now comes from the catalog too.
8. **Each cause line names its task.** Under `:findings`, a `Message:` line
   follows the task's name. Without it, one task's failure at the base could
   excuse another task's failure with the same message: a change that fixes
   `server` and breaks `cli` the way `server` was broken would pass with a
   warning.
9. **A check a signal ended keeps its exit code.** `check-all!` returned 1
   whenever a task failed, so a child Babashka killed with exit 137 looked
   like a finished check. If the same child was killed in both trees, the
   gate excused the identical header and passed with a warning, though
   neither check finished. `exit-code` now returns the highest exit of 128 or
   more, and the gate treats that run as unfinished and denies it.
10. **A deletion runs a linter of the whole repository.** The gate lists
    changed files with `--diff-filter=ACMRT`, which leaves deletions out, so
    a change that only deleted a namespace a task requires never ran the
    classpath check. `declaration/deleted-paths` lists the deleted files,
    with rename detection off so that a file moved to another extension is
    listed where it was, and a `:scope :repository` linter now runs when a
    deleted file matches its extensions. A `:changed-files` linter is still
    given only files that exist.

CI still runs `bb check:bb-classpaths` as before; its failures now carry the
same remedy line.

## Testing Plan

- Component tests under Babashka
  (`bb -cp <component src, resources, test; messages src, resources>`):
  7 tests, 27 assertions, 0 failures. New tests cover the missing-namespace
  pattern, the brick search (component with and without `resources`, a base, an
  absent namespace), the remedy line, entries the task already lists, relative
  paths, the `:findings` report's lines for a failed task, two tasks with the
  same cause, a task that loads, which only the full report names, and the
  exit code of a check a signal ended. With the task name taken off the cause
  line, or the killed exit turned back into 1, a new test fails.
- The failing round's tree with this change applied: `lint:bb-classpaths` exits
  1 and prints
  `Add to the :extra-paths of task miniforge in bb.edn:
  "components/tech-version-predicates/src"
  "components/tech-version-predicates/resources"`, with no absolute paths in the
  output. With those two entries added to that tree's `bb.edn`, it exits 0.
- A copy of this branch's tree whose `cli/color.clj` requires a namespace no
  brick holds: `lint:bb-classpaths` exits 1 and prints two lines, the
  `miniforge` task's header and Babashka's `Message:` line, with no line for
  the tasks that load. `bb check:bb-classpaths` prints the whole report.
- A fresh copy of this branch's tree: `lint:bb-classpaths` exits 0 in 4.9 s.
- `bb check:bb-classpaths` in the workspace exits 0.
- A new gate test runs a repository-wide stand-in linter. With a base that
  already fails and an unrelated edit, the gate passes with a warning, and so
  it does when the base fails two ways and the change fixes one. With a
  passing base, the gate denies. With a failing base and a failure that
  differs from it only in a digit, the gate denies. With a failing base and
  one more failure, the denial shows only the new line, and lists the shared
  line after it. A change that only deletes a file a task requires is
  denied, as is one that renames it to an extension no linter covers, and
  so is a check killed in both trees after the same lines. A
  `:changed-files` linter is not given a deleted file.
- stratum-lint and clj-kondo report nothing on the changed files.
- The pre-commit hook's test run.

## Deployment Plan

The gate reads `:lint/linters` at a task's base commit, so the linter applies to
runs whose base includes this change. Nothing else to deploy.

The check resolves `bb.edn`'s own `:deps`. Like stratum-lint, it needs GitHub
access or a cached copy of the git dependency where the checkout is. When the
base tree fails the same way (main itself broken), the gate warns instead of
denying.

A linter declaration is a closed map, so a miniforge built before this change
rejects the `:scope` key and denies every task whose base includes it. Run
miniforge from a checkout that includes this change.

## Related Issues/PRs

- The `:lint` gate's base comparison for changed files, which excuses findings
  the base tree also reports. Item 6 adds the repository-wide counterpart.

## Checklist

- [x] Linter entry and lint task
- [x] Remedy line, with entries already listed left out
- [x] Paths relative to the checkout
- [x] Report lines from the system catalog
- [x] Base comparison for a linter of the whole repository, with a regression
      test
- [x] Gate report of failures only, compared line for line, with regression
      tests
- [x] Cause lines named by task, killed checks unfinished, and deletions
      checked, each with a regression test
- [x] Tests for each new function
- [x] Reproduction against the failing round
