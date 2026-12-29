<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(etl): the base can own a pack's run in the run store

## Layer

Base `etl`: two new namespaces, `etl.runs` and `etl.code-pin`, and eight messages. Nothing calls them yet, so
`mf etl` behaves as before. This is the lower layer of the durable run (dewey 722); the PR that follows wires it
into `etl.execution` and adds the command's options.

## Overview

`etl.runs` owns the run of an admitted plan in a run store beside the pipeline's file. `own!` begins the run, goes
on with one that a dead process left, or gives that one up. `end!` records the run's end. `recovers` names the
earlier run that the run goes on from. `etl.code-pin` hashes the source of every loaded namespace. That hash is
pinned to the run, so that only the code that began a run goes on with it.

## Motivation

Part of #2424, which asks that a resume pins the plan, the configuration and the implementation, and refuses to
read a run's state another way. The runner's journal PRs (#3692, merged, and #3694, open) and the resume PR after
them have the runner keep a journal of a run that its caller owns, and go on from it. This PR is the caller's
half for the etl base. It comes first and alone because the wiring, the command's options and their tests fill a
PR of their own.

## Changes in Detail

1. `etl.runs/own!` takes the pipeline's path, the admitted plan and the run's context, and returns the owned run
   under `:owned`, or a failure.
   1. The store is the directory `.runs` beside the pipeline's file, or the context's `:runs/directory`. A nil
      `:runs/directory` means beside the pipeline, as an absent one does.
   2. A run that a dead process left unfinished is refused, and the message names the run and the two ways on.
      With `:runs/unfinished :resume` the process goes on with it; the result then has `:run/resumed-stages`, the
      number of stages that had ended. With `:replace` it begins another execution. `:resume` begins a run when
      none is unfinished.
   3. The run is pinned to the code's pin and to the earlier run it goes on from (`:outcomes/recover`). A resume
      that names another earlier run is refused. One that names none keeps the run's own. The id is pinned in a
      UUID's one spelling, so the same id in capitals is the same run.
   4. A process whose pin is nil begins runs and resumes none. The refused resume takes no lock: the run can
      still be replaced.
   5. The store's refusals become failures whose `:error` is a message of the etl catalog, chosen by the store's
      reason: unfinished, owned by a process, another plan, other code. Any other refusal is named by its reason,
      or by its anomaly type when it has none. The store's own text is system-locale text and is not shown (rule
      050). The anomaly stays under `:anomaly`.
   6. Four of the messages name `--resume` or `--replace`. The wiring PR adds those options; until then no
      command shows the messages.
2. `etl.runs/end!` records in the store that the run ended with the status of the result's pipeline run. It
   leaves the run as it is for a result that has no run, and for one marked `:run/unfinished?`. The wiring PR
   will set that mark when what the run leaves could not be written. When the store refuses the end, the result
   becomes a failure with that mark, keeps its run, and has the store's refusal as its anomaly.
3. `etl.runs/recovers` reads the earlier run's id from the owned run's pin, for the wiring PR to load that run's
   outcomes on a resume.
4. `etl.code-pin/loaded` is a delay of the hash of the sources of all loaded namespaces, by namespace name: the
   `.clj` or `.cljc` file of each on the classpath. It is nil when no namespace has a source.
   1. Cost: 280 ms for 194 sources, in a JVM that had loaded only `etl.runs` and what it requires; 812 ms for
      825 sources, in one that had loaded `etl.main`, the entry point of `mf etl`. A process pays it once, at
      its first run.
   2. Limit: the pin covers what is loaded when it is first read. Two processes that had loaded different
      namespaces by then have different pins, and the second is refused the resume. In the sources of the etl
      base and of the 57 components of the `data-foundry` project, one place calls `require` at run time,
      `phase.loader`. The JVM that had loaded `etl.main` had not loaded it. A library that loads a namespace
      at run time, before the pin is read, in one process and not in the other would have this effect; I know
      of none on this path.

## Testing Plan

1. `code-pin-test`, new, two tests, in `bases/etl/test` (10 to 19 ms each):
   1. A namespace with dashes in its name, kept in a `.cljc` file, is hashed from that file's text under its
      name. One kept in a `.clj` file is hashed as well. One with no file of the endings gives nil.
      `code-pin-sample` is the `.cljc` namespace the test needs.
   2. The pin of a set of namespaces is the hash of their names and source hashes. One more namespace gives
      another pin. Namespaces without a source give nil.
2. `runs-integration-test`, new, thirteen tests. Each keeps a run store on disk in a directory of its own, and
   nine of them took 100 ms or more in a run (6 to 1309 ms; the test that reads the pin first pays for it), so
   they are in `projects/data-foundry/test`. A dead process is one that released its run without ending it.
   1. One process at a time owns a run: a second one is refused, whatever it asks for.
   2. An unfinished run is refused, with the run's id in the message; resumed, with the number of ended stages;
      or replaced by another execution.
   3. `:resume` begins a run when none is unfinished.
   4. Other code, a process without a pin, and another plan under the same key are refused the resume, each
      with its message and the run's id. The code and the plan that began the run resume it.
   5. A process without a pin does not resume a run that such a process began, and the run can then be replaced.
   6. A resumed run keeps its earlier run. A resume that names another is refused. The same id in capitals is
      the same run.
   7. A run begun without an earlier run names none.
   8. An earlier run named by text that is no UUID is pinned as written, for that run's reader to refuse.
   9. `:runs/directory` is where the run is kept; nil means beside the pipeline.
   10. A refusal the base has no words for names its reason, or its anomaly type. The store's text stays in the
       anomaly only.
   11. The end of a run is recorded, and the next run is a new one.
   12. A result without a run, and one marked unfinished, leave the run running.
   13. An end that the store refuses makes the result a failure marked unfinished, with its run and the store's
       refusal. A run that had failed keeps its own error in the message.
3. On the JVM the 15 new tests (53 assertions) and the base's two catalog tests pass, each run twice.
4. I broke the two namespaces one place at a time, in 55 places, and ran the new tests on each. Every one fails
   a test.
5. Both closing comment blocks were evaluated on the JVM. The pin is a hash. `own!` without a plan returns the
   failure "etl run: the run store refused this run (:store/not-a-plan)." and leaves no directory.
6. Not run here: the base's other tests. No existing namespace changes, and CI runs them.

## Deployment Plan

None. Nothing calls the new namespaces.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `main`; it depends on no open PR. The wiring PR will depend on this one,
on the journal PR #3694 and on the resume PR. Later callers: `etl.execution/execute!` will call `own!`, `end!`
and `recovers`.

## Checklist

- [x] `mf etl` behaves as before.
- [x] No network, credentials or private data.
