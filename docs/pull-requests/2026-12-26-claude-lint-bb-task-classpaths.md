<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(lint): the lint gate checks bb task classpaths and says what to add

## Overview

`bb check:bb-classpaths` loads the entry namespaces of every `bb.edn` task that
declares `:extra-paths`. Until now only CI ran it, so a miniforge run never saw
it. A run started with `--no-pr` opens no pull request for CI to check. The
`:lint` gate now runs it. When a namespace is missing, the gate's report says
what the task's `:extra-paths` need. `bb check:bb-classpaths` names the
entries that would put it on the classpath.

It builds on #3482, merged, which lets a linter declare that it checks the
whole repository and gives such a linter its own base comparison. It also
builds on #3510 and #3517, merged. #3510 raised the minimum Babashka to one
that resolves dependencies without Java. #3517 moved the component's report
lines into a catalog and kept a killed check's exit code.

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
   and it prints the report of item 6. Its comment says that the processes it
   starts resolve `bb.edn`'s `:deps`, without Java from Babashka 1.13.221,
   which is below the minimum `bb.edn` declares.
2. **`tasks/lint/bb.edn`** gets the `lint:bb-classpaths` task and puts the
   component's `src` and `resources` on its `:paths`.
3. **The full report names the entry to add; the gate's report says what to
   add.** A new `remedy` namespace reads the classpath path Babashka could not
   locate and finds the brick under `components/` or `bases/` whose `src`
   holds it.
   - The path is read from the causes in the child's failure map, and from
     the whole output only when the child printed no map. Load code can log
     a handled `Could not locate` error and go on. If the whole output were
     read, that line would add a hint to a failure the base already has. The
     gate would then deny the change for the hint alone.
   - In `bb check:bb-classpaths`, `failure-lines` adds the catalog's
     `:log/extra-paths-remedy` line. It names `"<brick>/src"`, the entry the
     missing namespace needs, and says to add the brick's `resources`
     directory with it if there is one. Once the task lists `src`, the line
     is left out.
   - In the gate's report, it adds the `:log/extra-paths-hint` line instead.
     That line names no directory. It says to add the `src` and `resources`
     directories of each brick holding the namespace, and that
     `bb check:bb-classpaths` lists them.
   - The gate denies any line the base's run did not print. A line that named
     the brick would change when a change adds the brick, a `resources`
     directory or the task's `src` entry. A change that adds the brick but not
     the entry would then be denied although it broke nothing new. The hint
     reads the same in each case, so only the cause lines decide.
4. **Paths in the report are relative to the checkout.** Babashka prints
   absolute file paths. The gate compares the report with the base tree's run
   (#3482), and the base tree is a different directory. So the checkout's
   path is taken out of the captured output. It is also taken out of each
   cause before the cause is escaped onto one line. A message that names a
   file then reads the same whatever backslashes the checkout's path holds,
   as a Windows path does.
5. **Three report lines join the system-locale catalog.** The component's
   `system.edn` gets the cause line, the remedy line and the hint line.
6. **The gate's report lists only what fails.** `check-all!` takes
   `:report :findings`, which `lint:bb-classpaths` passes. A task that loads
   prints nothing. A failed task prints its header, its cause lines and, for
   a namespace it cannot locate, the hint of item 3.
   - The cause lines come from data, not from Babashka's printed report. The
     child runs its steps in one `try`. Its `catch` prints a line break, so
     output a require left without a line end does not run into the map. It
     then prints the exception and each of its causes to stderr as one EDN
     map under `:bb-task-classpath/failure`, and exits 1.
   - The `catch` binds the printer's settings, as code the require loaded may
     have set their roots. With `*print-dup*` set, the map would print as
     `#=(...)`, which EDN cannot read.
   - Each cause in that map is its message and, as text, the `:file` its data
     names. A file held as an object, such as a `java.io.File`, would print
     as a tagged literal that EDN cannot read.
   - A new `failure` namespace reads the map. The cause lines are each
     distinct message and file in the chain, the file relative to the
     checkout.
   - A message that spans lines becomes one line, with `\n` between its lines
     and each of its own backslashes doubled. A change to any of them, or to
     where they break, changes the line.
   - Nothing is cut from a message, so a line inside it that reads like a
     report field or section rule stays in it.
   - Source positions and stack traces are left out, because an edit to any
     file in the require chain moves them. A failure already on main would
     then differ from the base run's.
   - A read error's data names the file it is in, so the same message from
     another file is another failure.
   - For a namespace no classpath entry holds, the first cause names the file
     whose require failed, which the `:sci/error` catch has Babashka add. The
     cause under it names no file.
   - The child can fail before its program runs and print no failure map.
     Each non-blank output line is then shown instead, so two such failures
     are never taken for the same one.
   - A passing task's line is left out. Otherwise a change that fixes one of
     two failing tasks, or adds a task that loads, would print a line the
     base lacks.
   - The gate compares lines exactly. A different missing namespace is a new
     failure even when it differs only in a digit.
   - `bb check:bb-classpaths` (`:report :full`, the default) prints the
     output's non-blank lines, with the failure map shown as its cause lines.
7. **Each cause line names its task.** Under `:findings`, each cause line
   follows the task's name. Without it, one task's failure at the base could
   excuse another task's failure with the same message. A change that fixes
   `server` and breaks `cli` the way `server` was broken would then pass with
   a warning.

CI still runs `bb check:bb-classpaths` as before; its failures now carry the
remedy line of item 3.

## Testing Plan

- Component tests under Babashka
  (`bb -cp <component src, resources, test; messages src, resources>`):
  10 tests in two namespaces, 60 assertions, 0 failures.
- The new tests cover these cases:
  - the missing-namespace pattern
  - the brick search: a component's `src` without its `resources`, any
    extension, a base, an absent namespace
  - the full report's remedy line, left out once the task lists `src`
  - the gate's hint line, the same when the task lists `resources` or `src`,
    the brick lacks `resources`, or no brick holds the namespace
  - relative paths, and a message that names a file under a checkout path
    holding a backslash
  - the child program's single `try`
  - the `:findings` report's lines for a failed task, and two tasks with the
    same cause
  - a read error's message and the file its data names
  - the failure map among other output, printed twice, or after output a
    require left without a line end, and output with no failure map
  - the failure map after loaded code set the printer's roots
  - a logged `Could not locate` error before a failure map that names no
    namespace, which adds no remedy or hint line
  - a message that spans lines or spells out a `\n` on one line
  - message lines that read like a report section rule or a `Data:` or
    `Location:` field, with a change after or inside them
  - a task that loads, which only the full report names
  - three checks that start a real `bb` child
    - a namespace no classpath entry holds
    - a file the child cannot read
    - an exception whose data holds its file as a `java.io.File`
- Each of these changes to the code makes a test fail:
  - the task name taken off the cause line
  - a message cut to its first line
  - a message's own backslashes left as they are
  - the checkout's path taken out after the message is escaped
  - the file left out of the causes
  - the brick's `resources` named again
  - the fallback to the whole output removed
  - the child's other output left out of the full report
  - the child's `:file` printed as it is rather than as text
  - the remedy kept once the task lists `src`
  - the failure map ignored
  - the line break before the failure map removed
  - the gate's report naming the brick's `src` again
  - the missing namespace read from the whole output when the child printed
    a failure map
- The failing round's tree with this change applied: `lint:bb-classpaths`
  exits 1. It prints the `miniforge` task's header, two cause lines and the
  hint line. `bb check:bb-classpaths` names
  `"components/tech-version-predicates/src"` in its remedy line. Neither
  output holds an absolute path. With only the `resources` entry added to
  that tree's `bb.edn`, the gate's output is the same byte for byte. With
  only the `src` entry added, or both, it exits 0.
- A copy of this branch's tree whose `cli/color.clj` requires a namespace no
  brick holds: `lint:bb-classpaths` exits 1. It prints four lines: the
  `miniforge` task's header, two cause lines after the task's name, the
  first naming `color.clj`, and the hint line. It prints no line for the
  tasks that load. `bb check:bb-classpaths` prints the header and the two
  cause lines, with no remedy line.
- A fresh copy of this branch's tree: `lint:bb-classpaths` exits 0 in 5.0 s.
- After the merge of main, the component tests, the `failure` tests and
  `lint_gate_commands_test` pass under the JVM: 11 tests, 66 assertions.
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

Hosts that run the gate need Babashka 1.13.229 or later, the minimum #3510
set. An older one only
prints a warning, and the check then starts Java in each fresh checkout. The
Homebrew `mf` launcher takes its floor from `:min-bb-version`. After the next
release it refuses an older Babashka and says to run `brew upgrade babashka`.
The `borkdude/brew` tap and the `scoop-clojure` bucket carry 1.13.232.

A linter declaration is a closed map, so a miniforge built before #3482
rejects the `:scope` key. It then denies every task whose base includes this
change. Run miniforge from a checkout that includes #3482.

## Related Issues/PRs

- #3482: the `:lint` gate's base comparison for a linter of the whole
  repository, which this linter declares. Merged.
- #3510: the minimum Babashka raised to 1.13.229. Merged.
- #3517: the component's report lines from a catalog, and a killed check's
  exit kept. Merged.
- The `:lint` gate's base comparison for changed files, which excuses findings
  the base tree also reports.

## Checklist

- [x] Linter entry and lint task
- [x] Full report's remedy line naming the brick's `src`, left out once the
      task lists `src`
- [x] Gate hint that reads the same whether a brick holds the namespace,
      with regression tests
- [x] Failure map on its own line after output with no line end, with a
      regression test
- [x] Failure map readable after loaded code set the printer's roots, with
      a regression test
- [x] Paths relative to the checkout
- [x] Report lines from the system catalog
- [x] Gate report of failures only, compared line for line, with regression
      tests
- [x] Causes read from the child's failure map and named by task, each
      with a regression test
- [x] Messages kept whole on one line, and the files the failure's data
      names kept as text, each with a regression test
- [x] Output with no failure map shown whole, with a regression test
- [x] Tests for each new function
- [x] Reproduction against the failing round
