<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): fail implement when a written namespace does not load

## Overview

Adds a `:load` gate and runs it on every implement. It requires each
Clojure namespace the implementer wrote, in a JVM on the checkout's
`clojure -Spath -A:dev:test` classpath, and fails with the JVM's error when
one does not load. A host run's own `sh` looks up `clojure`. This PR also
records the decision on the implement `:lint` gate, which #2793 has since
carried out another way.

## Motivation

Linux dogfood run 12 (`work/rn-13-success-predicates.spec.edn`,
`:workflow/type :simple`, plan → implement → done) reported "Workflow
completed" and exited 0. It wrote
`components/dag-executor/src/ai/miniforge/dag_executor/success_predicate.clj`,
and requiring that file fails with `No such var: anomaly/anomaly-map?`.
Every implement gate passed. None of them loads code:

- `:syntax` reads the file and `:format` formats it. Both accept a call to a
  var that the required namespace does not define.
- `:lint` checked only policy packs from ctx `:policy-packs`. No shipped
  workflow passed packs to implement, so the gate fell back to
  `check-unused-vars`, a stub that returned `[]`. "Gate :lint passed" was
  logged for a check that did not run.
- The simple workflow had no verify phase. 16 specs in `work/` used it,
  including 15 rn-* specs. #2826 has since added verify to it.

## Decisions

### 1. Load the written namespaces: a `:load` gate on implement

Chosen over the other two options:

- **A verify phase in `simple.edn`.** #2826 has since added one, and it
  does not cover this case: verify runs the tests, and a test run loads
  only the namespaces its tests require. `:load` checks exactly the
  namespaces the change wrote, in seconds, wherever implement's default
  gates run. In simple and canonical-sdlc, implement's
  `:on-fail :implement` hands the JVM's error back to the implementer
  before verify runs.
- **Moving the rn-* specs to a full SDLC workflow.** This would not change
  what simple reports for any other spec.

`:load` is in implement's default gates (`config/phase/defaults.edn`), in
canonical-sdlc's implement override, and in the CLI's inline comment-fix
workflow. A workflow that overrides implement's `:gates` gets `:load` only
when it lists the gate.

### 2. The implement `:lint` gate: carried out by #2793

The decision was to remove `:lint`, which ran no linter, rather than
delegate it to the pre-verify linter runner. #2793 has since made `:lint`
run the lint commands a repository declares in `.miniforge/config.edn`,
which this repository sets to stratum-lint and clj-kondo, and #2797 runs
it in verify in place of `:pre-verify-lint`. No follow-up remains.

`:load` still catches run 12's error. clj-kondo, checking against a cache
of the required namespace, reports a call to a var that namespace lacks as
a warning (`Unresolved var: dep/absent`), and the declared clj-kondo lint
denies on errors only.

This PR is 1494 reportable lines, over the 600-line budget; the override
and its rationale are in the PR description.

## Changes in Detail

- `gate/load/run.clj`: runs a command where the checkout is. It and
  `load/program.clj` quote through `gate/shell_quote.clj`'s `command-line`,
  which #2700 extracted from `git-change/run`.
  `run-in-capsule` uses `:execution/execute-fn` in
  `:execution/capsule-workdir`. An executor error that carries no output
  streams keeps its message as the failure output. Exit 124 reads as
  timed out: dag-executor's `execute!` reports a command its in-capsule
  supervisor stopped at the deadline that way, with no timed-out flag, so
  a loaded namespace that exits 124 reads as timed out too. `run-on-host` uses babashka.process in
  `:execution/worktree-path`, with the output cap of
  `subprocess/drain-stream`, and stops the process tree after the bound.
- `gate/load/program.clj`: picks the kept `.clj`/`.cljc` files. It builds
  the `sh` script: without `deps.edn`, print `{:gate.load/no-deps true}`
  and exit 78; when sh finds no `clojure` on its PATH, print
  `{:gate.load/no-clojure true}` and exit 69 (EX_UNAVAILABLE); otherwise
  `clojure -Spath`, then `clojure -M ... -e`, both
  with the configured aliases and then an alias that `-Sdeps` defines with
  empty `:main-opts`. The JVM thus gets the aliases' paths, deps and
  `:jvm-opts`, and `JAVA_OPTS`, as `clojure -M` gives them, but no alias's
  `:main-opts` runs. The `-e` form switches to its own namespace,
  `miniforge.gate.load.runner`, with `clojure.core` referred, before the
  program: `-e` starts in `user`, where a classpath `user.clj`'s
  definitions, such as a `user/read`, would replace the `clojure.core`
  functions the program calls. The `-Spath` resolves the classpath before
  the bound starts. A skip needs both the marker and the exit
  status, because a loaded namespace can exit 78 too. The script removes
  the `.cpcache` that `clojure` writes unless the checkout already had one,
  so a later `git add -A` cannot stage it. Where `timeout(1)` is
  installed, the script runs the JVM under `timeout -s KILL`, 10 s past
  the bound: `clojure.main` loads a classpath `user.clj` before the
  program, and with it the program's bound, starts. After a status that
  `timeout(1)` gives for its SIGKILL, 124 from uutils, as on the CI
  runners' Ubuntu 26.04, or 137 from GNU coreutils and BusyBox, the script
  prints the JVM's timed-out report only when `date +%s` shows the kill
  time has passed. A JVM killed sooner, as by the OOM killer, also exits
  137, and fails with its output instead of as timed out. The JVM stops
  itself with 75 (EX_TEMPFAIL), which is neither.
- The JVM program `load-file`s each written file under a classpath
  directory whose first form is an `ns` or `clojure.core/ns` form; the
  reader skips comments before it. A written file is on the classpath
  when a classpath directory, or a directory reached from one through
  links, holds it or a link to it, with links resolved. The file's own
  name and its `ns` form play no part. So a broken namespace below a link
  in `src`, or linked from `src`, fails by either of its paths, also when
  the link is named unlike its target and the file declares another
  namespace than its path names, and so does one written through a link
  to `src`. Written paths that resolve to one file load it once, by the
  first of them. Only a file under no
  classpath directory's own path costs a walk of the classpath
  directories, following links. `load-file` compiles each exact written source. `require`
  would not: it loads whichever file the classpath resolves the name to,
  and skips a name that an earlier `ns` form registered. Files whose namespace name the
  classpath resolves to them go first, each after the written namespaces
  that its `ns` form loads. An `:as-alias` alone in `:require` loads none,
  so a cycle through one does not load a file twice; in `:use` it loads
  the lib, as `clojure.core/load-lib` does. A dependency's `ns` form registers its
  name, so the dependent's `require` does not load it again. While the files
  load, a namespace's compiled class in a classpath directory does not
  load when the namespace has a source, so each namespace they reach,
  written or not, compiles from source as in a fresh build. Unwritten
  namespaces are included because a compiled class runs its `require`s
  through its own class loader, which would load a written namespace's
  stale class. Classes in jars still load. A namespace that was loaded
  before the program, as by a classpath `user.clj`, and whose class would
  be refused is unloaded first, so a `require` compiles it from source
  too. So is each namespace loaded before the program whose `ns` form
  loads an unloaded one, so its `require` loads what it loads again. Files that
  declare a name resolving elsewhere go last, so a written namespace is
  compiled against the file its required names resolve to. Each of them
  is unloaded once it has loaded, with the namespaces that load it, so a
  later one's `require` loads the file the name resolves to, not an
  earlier written twin. Each written
  file goes into a fresh namespace: if an earlier load populated it, for
  example a file that declares its name, it is removed first, so it holds
  only the vars its written source defines. When that namespace was
  loaded, each loaded namespace whose `ns` form loads it, directly or
  through others, is unloaded with it, so a later `require` loads that
  namespace again against the fresh one, with the methods it adds. After
  the
  loads, a loaded namespace whose file declares another namespace fails
  the load. Every registered name is checked: one registered before the
  program, as by a classpath `user.clj`, one that already has a
  namespace, which an `:as-alias` creates empty, and one unloaded since,
  which is checked as it is unloaded. The name a written file that goes
  last declares does not count when that file registered it and no
  loaded namespace's `ns` form loads that name, since the file is not
  the one the name resolves to. A require of the name loads that one, as
  when the written file's `ns` form requires a namespace that requires
  it before the `ns` form registers the name. The declared name is then
  registered as loaded, so a later `require` skips that namespace's own
  file, and `load-file` of that file reuses the namespace with the
  misnamed file's vars still in it. The program runs the loads in a future
  bounded by the gate's time bound. The future rebinds the vars that
  clojure.main binds, so a file can `set!` one, such as `*assert*`, as it
  can on clojure.main's own thread. The command is printed with readable,
  unbounded printer settings, whatever the caller has bound. What the
  loads print to stdout, through `*out*` or `System/out`, is discarded, so
  a thread that floods stdout does not reach the run's output cap. Before
  it exits, the JVM prints its report on a line of its own, so flushed
  output from a classpath `user.clj` without a newline does not hide it.
  The report is printed with the printer's defaults bound, so a loaded
  namespace that changes the printer's roots does not change it. The report lists the files that are not on the
  classpath, or says the load timed out. The JVM stops itself because, in
  a capsule, the executor's deadline stops the command's process group
  (#2722), and `timeout(1)` runs the JVM in a group of its own. It halts rather than exits, so a shutdown
  hook that a loaded namespace registered does not run. A failed load
  halts too, with status 1, after printing its error to stderr as
  clojure.main would, so no hook starts a process after the JVM has
  killed its own. Before each halt, and in a shutdown hook for an exit
  that a loaded namespace makes, the JVM kills its descendant processes,
  so a process that a loaded namespace started does not outlive the
  check. The module also maps each outcome to a
  gate result.
- `gate/load/execution.clj` and `config/gate/load.edn`: `check-load`. Its
  settings live in EDN with a Malli schema: a 10-minute bound and the
  aliases `[:dev :test]`. A host run first checks that `sh` is on the
  host's PATH. The script's sh looks up `clojure`, so it finds the
  extension-less `clojure` script that Git Bash runs on Windows, where
  babashka.fs/which tries only `.com`, `.exe`, `.bat` and `.cmd`. A host
  run skips with a warning when `sh` is missing or its sh finds no
  `clojure`; in a capsule, no `clojure` fails the gate.
- `gate/load.clj`: registers `:load`. Messages are in `en-US.edn`.
- Gate lists: `defaults.edn`, `canonical-sdlc-v2.0.0.edn` and
  `workflow_runner/setup.clj`. The stale gate-list comment in the
  `implement` namespace docstring now points at `defaults.edn`.

## Behaviour Changes

- A change that writes a namespace that does not load now fails implement.
  Under simple and canonical-sdlc, implement retries with the error.
- Governed runs need `clojure` in the task image. The `:clojure` image has
  it. On the default Alpine image, `:load` fails for any change that
  writes Clojure source, saying `clojure` is not on the PATH, as verify's
  tests would fail.
- Each implement attempt that writes Clojure source starts one JVM. A
  dag-executor namespace loaded in 5 s warm in this workspace. On the first
  `clojure -Spath` in a fresh capsule, the CLI fetches the dependencies,
  within the 10-minute bound.
- Loading runs the top-level forms of the written namespaces, on the host
  in local mode. Local verify runs the same code in tests.

## Known Limits

- Namespaces that require a written namespace are not loaded. Verify's
  tests reach them.
- A written namespace that another written namespace reaches only
  through an unwritten one, or through a `require` outside its `ns` form,
  loads twice: once through the `require` and once through `load-file`.
- A written namespace whose `ns` form requires another written one with
  `:reload` or `:reload-all` loads that one a second time, as requiring
  it would in any JVM that had already loaded it. Top-level forms that
  fail when run twice then fail the gate. Not loading the required file
  first instead would leave it unchecked when the requiring file fails
  before its require.
- A written file whose first form is not an `ns` form is not loaded, even
  when an `ns` form follows. This covers files such as
  `data_readers.clj` and the `in-ns` parts of a namespace.
- A required namespace whose file declares another namespace fails the
  gate, even when nothing uses the declared namespace. A file of that
  kind that is loaded with `load`, not `require`, is not detected.
- A process that a loaded namespace starts can outlive the check if it
  leaves the JVM's process tree (a daemon that forks twice), or if
  `timeout(1)` kills the JVM.
- A loaded namespace that writes past the output cap to stderr stops the
  run, and the gate fails. Stderr carries the load's error, so it is
  not discarded.
- A loaded namespace that calls `System/exit` runs every registered
  shutdown hook. One can start a process after the JVM's own hook has
  killed the JVM's processes, and one that blocks holds the JVM until its
  bound, so the gate reports a timeout.
- A namespace that a classpath `user.clj` loaded from a compiled class
  in a classpath directory, or whose `ns` form loads such a namespace, is
  unloaded and compiled again from source, so its top-level effects run
  twice. A namespace that loads one outside its `ns` form stays loaded.
- A written file under no classpath directory's own path costs a walk of
  every classpath directory, following links, within the gate's bound. In
  this workspace, 754 classpath directories hold 3,436 directories. A
  link to a large tree makes the walk that much longer.
- A namespace that needs an alias other than `:dev`/`:test` fails. A sweep
  of the workspace's 3,759 dev/test namespaces found one:
  `development/test/build_test.clj`, which needs `:build`.
- A worktree without `deps.edn` is not checked. The gate passes with a
  `:load-skipped` warning.
- A run stopped at its bound while `-Spath` is running can leave
  `.cpcache` behind.
- In a capsule, `timeout(1)` and the load JVM are outside the process
  group that the executor stops at its deadline. They run on until the
  JVM stops itself at its own bound, which starts after `-Spath`, and it
  kills what it started; a classpath `user.clj` that blocks runs until
  `timeout(1)` kills the JVM. In the capsule run below that was 6 to 9 s
  after the gate returned. Where `date +%s` does not print the time, a
  JVM `timeout(1)` kills fails with its output instead of as timed out.
- In a governed run on the task image as shipped
  (`docker.io/miniforge/task-runner-clojure`), `clojure` cannot run, so
  the gate fails every change that writes a Clojure file, with the CLI's
  error. The capsule runs as uid 1000 on a read-only root. The image sets
  `CLJ_CONFIG` under `/root`, which that user cannot read (`mkdir:
  Permission denied`). With it unset, Java takes `user.home` from
  `/etc/passwd`, `/home/ubuntu`, so tools.deps cannot write its Maven
  cache there. Any other `clojure` call in the capsule fails the same
  way, a verify test command that runs one included. #3036's doc
  leaves the image's user and paths to a later image contract PR.
- The gate runs a POSIX `sh` script that calls the `clojure` CLI, on the
  host as in a capsule. A host run without `sh` on the host's PATH, or
  whose sh finds no `clojure`, such as native Windows with the Scoop setup
  (`clojure` is a PowerShell module there), loads nothing and passes with
  a `:load-skipped` warning naming the command, as a checkout without
  `deps.edn` does. A
  host whose `sh` finds a `clojure` it cannot run still fails the gate. No
  native Windows launcher: nothing here can test one.

## Testing Plan

- `gate/load/program_test.clj` (unit): picks targets and maps each outcome:
  timed out (the run's bound, or the JVM's or the script's timed-out
  report, also with `timeout(1)`'s 124 or 137), 124 or 137 without that
  report (fails with the output), the JVM's self-stop status without a
  report (fails with the JVM's error), no `deps.edn`,
  exit 78 without the no-deps marker, the no-clojure marker (fails, saying
  so) and exit 69 without it, a report with files off the
  classpath, exit 0 without a report, and a failure through stderr or
  stdout.
- `gate/load_test.clj` (unit): no Clojure file → no run. A governed run
  hands the executor one command that names the file and fails with the
  JVM's "No such var" error. A host run without `sh` on PATH passes with a
  `:load-skipped` warning naming it. A host run whose PATH lookup finds
  `sh` but no `clojure`, as on Windows, still runs the load; at the prior
  head it skipped. One whose sh reports no `clojure` skips, naming it,
  while a capsule that reports it fails. A governed run on a host without
  `sh` still hands the executor its command. One whose executor stopped
  the load at its deadline, exiting 124 with no report, fails as timed
  out. Mutation checks: looking
  `clojure` up with `fs/which` again, skipping no host run on the marker,
  or skipping a capsule run on it, each fails a case.
- `gate/load/run_test.clj` (unit): a governed command is quoted and
  bounded in the capsule workdir. The executor's deadline status, 124
  without a timed-out flag as the OCI executor answers, reads as timed
  out. Mutation check: without reading 124 as timed out, this case and
  the `load_test.clj` one fail.
- Real capsule, on main (f41836d4) with this branch merged in: the gate
  through `dag/create-docker-executor` and `dag/execute!`, with a temp
  project per case written into the capsule.
  `docker.io/miniforge/task-runner-clojure:latest`, built from this
  repo's Dockerfile with this session's proxy CA added and the claude and
  codex layers dropped (their hosts are unreachable here), fails every
  case with `mkdir: Permission denied` (see Known Limits). With
  `CLJ_CONFIG` and `CLJ_CACHE` unset and the project's `:mvn/local-repo`
  under the capsule's HOME:
  - a caller calling a var its dependency lacks fails with "No such var:
    dep/absent", and one calling a var it has passes;
  - a stale compiled `demo.dep` that defines that var, over a source that
    does not, fails with the same error: the class is refused;
  - a namespace that never finishes loading fails as timed out, also when
    it started a child process. At 5984e1f2 both failed as not loading,
    with no output;
  - one that starts a child process and loads passes, and no process is
    left in the capsule.

  After a load the executor stopped at its deadline, `timeout(1)`, the
  JVM and a child the namespace started ran 6 to 9 s more, until the JVM
  stopped itself. A command the executor stopped at its deadline left
  nothing in its own process group.
- `projects/miniforge` `load_integration_test.clj`: the run-12
  reproduction. A written namespace that calls a var its dependency lacks
  fails `:load` with `No such var: dep/absent` from a real `clojure` run.
  Its file starts with a comment header. Mutation check: with
  `load-target` returning nil, this test fails. It also fails with a
  classpath `user.clj` that defines a `user/read` returning nil; at the
  prior head that case passed, because no written file read as having an
  `ns` form. Mutation check: without the switch to the program's own
  namespace, that case passes again. Also
  tested:
  - a loadable namespace passes, with an off-classpath warning, also when
    a classpath `user.clj` prints and flushes without a newline. So does a
    namespace that loads only with a property the `:dev` alias's
    `:jvm-opts` set, where that alias's `:main-opts` would exit 9; at the
    prior head it failed, because `java -cp` dropped the options. Mutation
    check: without the alias that empties `:main-opts`, it fails;
  - a broken written file that declares a namespace a loadable file
    already holds fails;
  - a written file whose first form is `(ns)` or `(clojure.core/ns)`
    fails with the `ns` spec error, and the run-12 namespace declared with
    `clojure.core/ns` fails with `No such var: dep/absent`. At the prior
    head, both `clojure.core/ns` cases passed. Mutation checks: when an
    `ns` form without a name is skipped, the `(ns)` case fails; accepting
    only `ns`, both `clojure.core/ns` cases fail;
  - a written namespace that another written one requires loads once, and
    the gate passes, also when the require is in a prefix list such as
    `(:require (demo once))`. Mutation checks: without the dependency
    order, it loads twice and fails; without joining the prefix to the
    name, the prefix case loads twice and fails; with `require` for every named file, the test
    of a written file that declares a held namespace fails. It also loads
    once when `demo.once`, written first, names `demo.client` with
    `:as-alias`, in a vector or in a prefix list, and `demo.client`
    requires `demo.once`. Mutation checks: counting the alias as a
    dependency, in either form, loads `demo.once` twice and fails. It
    loads once, too, when `demo.client`, written first, names `demo.once`
    in `(:use [demo.once :as-alias once])`, which loads it; at the prior
    head it loaded twice. Mutation check: treating that `:use` as a
    `:require`, it loads twice and fails. It loads once, too, when
    written at `shared/once.clj` and through `src/demo/once.clj`, a link
    to it; at 6c14f5eb it loaded twice. Mutation check: without
    deduplicating the paths by the file they resolve to, it loads twice
    and fails;
  - a namespace whose thread writes 1 MiB lines through `*out*` and
    `System/out` without end passes, as does one that sets the roots of
    `*print-dup*` and `*print-readably*` and `set!`s `*assert*`. At the
    prior head, the first stopped at the output cap and the second failed
    with `Can't set!: *assert* from non-binding thread`. Mutation checks:
    without redirecting `*out*`, or without redirecting `System/out`, the
    first fails; without rebinding in the future, or without binding the
    printer for the report, the second fails;
  - written `demo.first`, `demo.multi` and `demo.second` pass when
    `demo.first` loads `demo.multi` through an unwritten `demo.impl` that
    adds a `defmethod` to it, and `demo.second` calls that multimethod at
    load. At the prior head, the fresh `demo.multi` lost the method while
    `demo.impl` stayed registered, and the gate failed. Mutation checks:
    unloading only the refreshed namespace, or not following dependents
    through others, fails it;
  - a written `.cljc` of `demo.caller` that calls `old-fn` without
    defining it fails, though the written `.clj` of `demo.caller` defines
    it; at the prior head it passed against the `.clj` file's var.
    Mutation check: without the fresh namespace for the files that go
    last, it passes. With `demo.dep` and `demo.caller` `.clj` files, a
    written `.cljc` of `demo.dep` that defines `absent`, then a written
    `.cljc` of `demo.caller` that calls it, the caller's `.cljc` fails
    with `No such var: dep/absent` against `demo.dep`'s `.clj`; at the
    prior head it passed against the earlier `.cljc`. Mutation check:
    without unloading each of those files once it has loaded, it passes;
  - a file that declares `demo.caller` does not hide the broken
    `demo.caller` file, whether it is written and listed first or required
    by a written namespace: the gate fails with the broken file's error. A
    written file that declares `demo.dep` and is listed first does not
    stand in for `demo.dep` when `demo.caller` compiles;
  - a written namespace that requires `demo.dep-shadow`, whose file
    declares `demo.dep` with the `absent` that `demo.dep`'s own file
    lacks, fails the gate, which names both, also when `demo.client`
    names `demo.dep-shadow` with `:as-alias` before it requires it, and
    when a classpath `user.clj` requires `demo.dep-shadow` before the
    program and the written `demo.caller` requires `demo.dep`. The
    `user.clj` case passed at the prior head. It also fails when a
    written `src/demo/dep_shadow.cljc` declaring `demo.dep-shadow` goes
    last, whose load unloads the misnamed `demo.dep-shadow`; that `.cljc`
    alone, which nothing requires, passes. At the prior head the first
    passed. It fails, naming both, when that `.cljc` requires an
    unwritten `demo.client` that requires `demo.dep-shadow`, which loads
    the misnamed file before the `.cljc` registers the name, and a written
    `demo.caller` `.cljc` then calls `absent` beside a loadable
    `caller.clj`. At d9b3529a it passed. Mutation checks: without checking names as they are unloaded,
    the first passes; counting the `.cljc`'s own name, or an unloaded
    name that was not registered, the second fails. When
    `demo.dep`'s own file is written too, it loads into a fresh
    namespace, and `demo.caller` fails with `No such var: dep/absent`. A written
    namespace that catches a failed `require` of a namespace whose file
    declares it passes. Mutation checks: without the check, the failing
    cases pass; checking only names without a namespace, the `:as-alias`
    case passes; skipping the names registered before the program, the
    `user.clj` case passes; flagging every required name that has no namespace fails
    the caught-require case. Checking the declared names of the 1,167 libs
    that loading the dag-executor and workflow interfaces registers took
    274 ms, against 33 s for the loads, and found none misnamed;
  - a namespace that starts a subprocess and then loads, throws or calls
    `System/exit` leaves no subprocess running: the subprocess would
    create a marker file 5 s later, and none exists 7 s after the check.
    Nor does a namespace whose shutdown hook waits 1 s, starts that
    subprocess, and which then throws; at the prior head, clojure.main's
    exit ran the hook and the marker appeared. Mutation checks: without
    the kill before the halt, the loading and throwing cases fail;
    without the shutdown hook, the `System/exit` case fails; with
    `System/exit` in place of the failure halt, the hook case fails;
  - a compiled `demo.caller` class newer than the broken written source
    does not stand in for it: the gate fails. Nor does a compiled
    `demo.target` class that defines `old-fn` and that a written
    namespace reaches first through an unwritten `demo.bridge`, whether
    the written `demo.target` drops `old-fn` but still calls it, or drops
    it while a written client calls it through `demo.bridge`, also when a
    classpath `user.clj` requires `demo.bridge` before the program
    starts. The client case passed the gate before compiled classes were
    refused, and the `user.clj` case before preloaded namespaces were
    unloaded. When only `demo.target` is compiled and the `user.clj`
    loads the source-only bridge, a written client that calls `old-fn`
    through the bridge passes; at the prior head it failed, because the
    bridge stayed loaded while `demo.target` was unloaded. Mutation checks:
    without unloading the namespaces that load an unloaded one, that case
    fails; without the class loader binding, or with
    no class refused, the client case passes the gate; without the
    unload, or without its `remove-ns`, the `user.clj` case passes; with
    `remove-ns` but the name left in `*loaded-libs*`, it fails with
    another error; without removing the namespace
    before its file loads, the written-`demo.dep` case fails on the
    misnamed file instead of `No such var`; with `require` for the files
    whose names resolve to them, the written-`demo.dep` case and the case
    of a written namespace requiring the file that declares `demo.caller`
    fail; with one pass in the given order, the `demo.dep` case fails;
  - a namespace whose load outlives the JVM's bound stops its own JVM,
    with the timed-out message;
  - a loadable namespace whose shutdown hook blocks exits 0 and passes. A
    namespace that registers that hook and then fails halts with status
    1, and the gate fails with its error. One that registers it and then
    calls `System/exit` stops its JVM at the bound, and the gate reports a
    timeout. Mutation checks: with `System/exit` in place of the halt, the
    first case fails; with `System/exit` in place of the failure halt,
    the second fails;
  - a classpath `user.clj` that blocks is killed by `timeout(1)` before
    the run's bound, and the gate reports a timeout. The test runs where
    `timeout(1)` is installed; it passes under GNU coreutils 9.4 (137)
    and uutils 0.0.24 (124). Mutation checks: without the `timeout(1)`
    wrapper, it runs to the outer bound and fails; without 124 among
    `timeout(1)`'s statuses, it fails under uutils, as it did in CI; with
    124 as the JVM's own status, the hook-then-fail case reads as timed
    out and fails; without the script's timed-out report, it fails;
  - a namespace that writes to stderr and has its JVM killed with
    SIGKILL long before the bound fails with that output, exit 137, not as
    timed out, under GNU coreutils 9.4 and uutils 0.0.24. At the prior
    head it read as a 2000 ms timeout. Mutation check: reporting a timeout
    for 137 without checking the kill time, it fails;
  - a broken namespace below `src/demo`, a link to `shared/demo`, fails
    whether written at `src/demo/caller.clj` or at
    `shared/demo/caller.clj`, and so does one written at
    `shared/lib/caller.clj` with `src/demo` a link to `shared/lib`, one
    that declares `demo.caller` written at `shared/lib/shadow.clj`, one
    linked from `src/demo/caller.clj` to `shared/caller.clj`, written at
    either path, and one written through `linked`, a link to `src`. Each
    of the first three cases passed with an off-classpath warning at an
    earlier head of this PR; the `shadow.clj` case did at 4cc2a011, and
    both linked-file cases at 862ae3d8. Mutation checks: without the walk through links, all but the last
    case fail; comparing paths without resolving links, all but the two
    written at `src/demo/caller.clj` fail; without comparing linked files,
    both linked-file cases fail. A file outside the classpath whose first form is an
    unknown tagged literal still passes with a warning. A broken
    `demo.caller` written in `lib`, a classpath directory after `src`,
    fails while `src` holds a loadable one;
  - no `.cpcache` is left;
  - a checkout without `deps.edn` is skipped;
  - with no `clojure` on its PATH, the script prints the no-clojure
    marker and exits 69. Mutation check: without the script's lookup, it
    fails.

  Reverting the newline, the JVM bound or the no-deps marker fails its
  test.
- `projects/miniforge` `run_integration_test.clj`: both streams and the
  exit status are kept, and `sleep 60` is stopped at a 300 ms bound.
- On the merge with main, ran the test namespaces of workflow, phase,
  phase-software-factory and cli (2,468 tests): 2 failures. Both check a
  premise that the session, running as root, does not meet: that a
  mode-000 file or directory is unreadable.
- `stale-references-test` fails 2 assertions under a POSIX locale
  (`café` → `caf?`) and passes with `LANG=C.UTF-8`. It is untouched.

## Deployment Plan

No migration. The gate applies to the next implement. To roll back,
remove `:load` from the three gate lists.

## Related Issues/PRs

- #2793 and #2797: `:lint` runs a repository's declared linters, in
  implement and verify (decision 2).
- #2826 and #2996: simple runs verify, and a denied implement runs again.

## Checklist

- [x] Failing-load test: a namespace that does not load fails `:load`
- [x] `:load` on implement defaults, canonical-sdlc and comment-fix
- [x] Each commit under 200 reportable lines
- [x] PR over 600 reportable lines carries `MINIFORGE_PR_BUDGET_OVERRIDE`
- [x] Decision on `:lint` recorded; #2793 carried it out
- [x] On Windows, the script's sh looks up `clojure`
