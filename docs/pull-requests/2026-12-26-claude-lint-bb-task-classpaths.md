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

It builds on #3482, merged, which lets a linter declare that it checks the
whole repository and gives such a linter its own base comparison.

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
   (#3482), so a classpath failure already on main warns instead of denying,
   and it prints the report of item 6.
2. **`tasks/lint/bb.edn`** gets the `lint:bb-classpaths` task and puts the
   component's `src` and `resources` on its `:paths`.
3. **The report names the entry to add.** A new `remedy` namespace reads the
   classpath path Babashka could not locate and finds the brick under
   `components/` or `bases/` whose `src` holds it. `failure-lines` then adds
   `Task <task> in bb.edn needs these in its :extra-paths, each with its
   brick's resources directory if it has one: "<brick>/src"`. The line names
   `src` alone, the entry the missing namespace needs, so a `resources`
   directory added to the brick or to the task prints the line the base
   printed, and the gate does not deny it. Once the task lists `src`, the
   line is left out.
4. **Paths in the report are relative to the checkout.** Babashka prints
   absolute file paths. The gate compares the report with the base tree's run
   (#3482), and the base tree is a different directory, so the checkout's
   path is taken out of the captured output before its lines are picked. A
   message that names a file then reads the same whatever backslashes the
   checkout's path holds, as a Windows path does.
5. **The report's lines come from a system-locale catalog.** The component gets
   `messages.clj` and `resources/config/bb-task-classpath/messages/system.edn`.
   Its `deps.edn` adds the `messages` component and `resources`, and the root
   `deps.edn` adds the `resources` path.
6. **The gate's report lists only what fails.** `check-all!` takes
   `:report :findings`, which `lint:bb-classpaths` passes. A task that loads
   prints nothing. A failed task prints its header, its cause lines, and the
   remedy line. Its cause lines are one line for each message in Babashka's
   report, and the file each `Location:` line names. A message that spans
   lines is joined into one line, with `\n` between its lines and each
   backslash of its own doubled, so a change to any of them, or to where
   they break, changes the line. It runs to the report's next section, less
   the `Data:`, `Location:` and `Phase:` fields Babashka prints after it,
   which are taken off its end, so a line of the message that starts like a
   field stays in it. The file is kept without its line and
   column, so the same message from another file is another failure. The
   source positions and stack trace are left out, because an edit to any
   file in the require chain moves them, and a failure already on main would
   then differ from the base run's. When the output has no message and no
   location, as when the child fails before Babashka's report, each of its
   non-blank lines is shown instead, so two such failures are never taken
   for the same one. A passing task's line is left out: a change that fixes
   one of two failing tasks, or adds a task that loads, would otherwise
   print a line the base lacks. The gate compares lines exactly, so a
   different missing namespace is a new failure even when it differs only in
   a digit. `bb check:bb-classpaths` still prints the whole report
   (`:report :full`, the default), and its line for a task that loads now
   comes from the catalog too.
7. **Each cause line names its task.** Under `:findings`, each cause line
   follows the task's name. Without it, one task's failure at the base could
   excuse another task's failure with the same message: a change that fixes
   `server` and breaks `cli` the way `server` was broken would pass with a
   warning.
8. **A check a signal ended keeps its exit code.** `check-all!` returned 1
   whenever a task failed, so a child Babashka killed with exit 137 looked
   like a finished check. If the same child was killed in both trees, the
   gate excused the identical header and passed with a warning, though
   neither check finished. `exit-code` now returns the highest exit of 128 or
   more, which the gate treats as unfinished and denies (#3482).
9. **The minimum Babashka is 1.13.229.** For each task, the check starts a
   child `bb -e` in the checkout, and that child resolves `bb.edn`'s `:deps`.
   Babashka 1.13.221 and later resolve dependencies without Java. Before that
   release, each child in a fresh checkout started Java to resolve them,
   inside the linter's 120 s limit. A resolved `:local/root` dependency is
   cached by its full path, so every new checkout did it again. `bb.edn`'s
   `:min-bb-version` goes from 1.12.215 to 1.13.229, the version CI pins;
   CI's minimum-version job then runs on it. `docs/platform-support.md`
   follows, and two comments that called 1.12.215 the minimum drop that
   phrase. Babashka 1.13.229 resolves `StackOverflowError` in a catch clause,
   which 1.12.215 does not, so the three places that match it by name could
   now catch it by class. That is left to a separate change.
10. **The test that refuses Java also sets `JAVA_CMD`.**
   `lint_gate_commands_test` put a `java` that fails first on `PATH`.
   Babashka takes Java from `JAVA_CMD` before `PATH`, so with `JAVA_CMD`
   exported the test passed on 1.12.215 while each child started Java.

CI still runs `bb check:bb-classpaths` as before; its failures now carry the
same remedy line.

## Testing Plan

- Component tests under Babashka
  (`bb -cp <component src, resources, test; messages src, resources>`):
  7 tests, 41 assertions, 0 failures. New tests cover the missing-namespace
  pattern, the brick search (a component's `src` without its `resources`, any
  extension, a base, an absent namespace), the remedy line, a task that lists
  `resources` or `src`, a brick without `resources`, relative paths, a message
  that names a file under a checkout path holding a backslash, the
  `:findings` report's lines for a failed task, two tasks with the same cause,
  the same message from another file, a moved position, output with no
  message, a message that spans lines or spells out a `\n` on one line, a
  message line that starts like a report field or section rule, a task that
  loads, which only the full report names, and the exit code of a check a
  signal ended. With the task name taken off the cause line, the killed exit
  turned back into 1, the location lines left out, the position kept, a
  multi-line message cut to its first line, a message cut at its first line
  that starts like a field, a message's own backslashes left as they are, the
  checkout's path taken out after the lines are picked, the brick's
  `resources` named again, the fallback to the whole output removed, or the
  remedy kept once the task lists `src`, a new test fails.
- The failing round's tree with this change applied: `lint:bb-classpaths` exits
  1 and prints
  `Task miniforge in bb.edn needs these in its :extra-paths, each with its
  brick's resources directory if it has one:
  "components/tech-version-predicates/src"`, with no absolute paths in the
  output. With only the `resources` entry added to that tree's `bb.edn`, it
  prints the same output byte for byte. With only the `src` entry added, or
  both, it exits 0.
- A copy of this branch's tree whose `cli/color.clj` requires a namespace no
  brick holds: `lint:bb-classpaths` exits 1 and prints three lines, the
  `miniforge` task's header, Babashka's `Message:` line and the `Location:`
  file without its position, with no line for the tasks that load.
  `bb check:bb-classpaths` prints the whole report.
- A fresh copy of this branch's tree: `lint:bb-classpaths` exits 0 in 5.7 s.
- Java starts, counted by a `JAVA_CMD` that logs each start, in two fresh
  copies of the tree: 4 in each on Babashka 1.12.215, none in either on
  1.13.229. With `JAVA_CMD` and `JAVA_HOME` pointing at no working Java and
  an empty dependency cache, `bb check:bb-classpaths` passes in 7 s on
  1.13.229 and fails on 1.12.215.
- `lint_gate_commands_test` with `JAVA_CMD` exported to a working Java: on
  1.12.215 it fails on `:bb-classpaths` (the test before this change passes
  there), and on 1.13.229 it passes.
- `bb check:bb-classpaths` in the workspace exits 0.
- stratum-lint and clj-kondo report nothing on the changed files.
- The pre-commit hook's test run.

## Deployment Plan

The gate reads `:lint/linters` at a task's base commit, so the linter applies to
runs whose base includes this change. Nothing else to deploy.

The check resolves `bb.edn`'s own `:deps`. Like stratum-lint, it needs GitHub
access or a cached copy of the git dependency where the checkout is. When the
base tree fails the same way (main itself broken), the gate warns instead of
denying.

Hosts that run the gate need Babashka 1.13.229 or later. An older one only
prints a warning, and the check then starts Java in each fresh checkout. The
Homebrew `mf` launcher takes its floor from `:min-bb-version`, so after the
next release it refuses an older Babashka and says to run
`brew upgrade babashka`. The `borkdude/brew` tap and the `scoop-clojure`
bucket carry 1.13.232.

A linter declaration is a closed map, so a miniforge built before #3482
rejects the `:scope` key and denies every task whose base includes this
change. Run miniforge from a checkout that includes #3482.

## Related Issues/PRs

- #3482: the `:lint` gate's base comparison for a linter of the whole
  repository, which this linter declares. Merged.
- The `:lint` gate's base comparison for changed files, which excuses findings
  the base tree also reports.

## Checklist

- [x] Linter entry and lint task
- [x] Remedy line naming the brick's `src`, unchanged when the task or the
      brick gains `resources`, left out once the task lists `src`
- [x] Paths relative to the checkout
- [x] Report lines from the system catalog
- [x] Gate report of failures only, compared line for line, with regression
      tests
- [x] Cause lines named by task, messages joined across lines, location
      files kept, output with no message shown whole, and killed checks
      keeping their exit, each with a regression test
- [x] Tests for each new function
- [x] Reproduction against the failing round
- [x] Minimum Babashka raised to the first pinned version that resolves
      dependencies without Java, with the no-Java test covering `JAVA_CMD`
