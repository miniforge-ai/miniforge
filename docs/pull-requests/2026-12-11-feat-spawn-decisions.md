<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(pipeline-runner): spawn decisions as result data with stable child ids

## Overview

A stage's dynamic spawns are now part of its result. `execute-stage`
returns the children a completed stage decides on under `:stage/spawns`,
as stage defs, and the scheduler wires in what the result lists instead of
calling the spawn fn itself. Each child's id derives from its parent's id
and its own name through the new `pipeline-plan/child-stage-id`, so the
same spawn decision gives the same child graph in any process. This is A5
in issue #2435.

## Motivation

Issue #2435 asks to "move dynamic spawn decisions into explicit result
data with stable child keys; replay/resubmission cannot mint a different
child graph". Before this change:

1. `spawn->stage-def` gave each child a `random-uuid`, so running a
   pipeline twice produced two child graphs with different ids. A plan's
   own stage ids are stable since #2744; its children's were not.
2. The scheduler called the spawn fn after `execute-stage` returned, so
   the single-stage executor from #2751 could not report a stage's
   children. A backend running one stage at a time had no record of what
   the stage spawned.
3. A spawn fn that threw escaped `execute-pipeline` as an exception. A
   request without a name ran as a child named nil. Two requests with one
   name both ran, but `collect-inputs` keys a downstream stage's datasets
   by stage name, so one child's records were silently dropped.

## Changes in Detail

1. `pipeline-plan/child-stage-id parent-id child-name` is a name-based
   UUID over the parent's id and the child's name, under its own prefix,
   so a child never takes the id of a plan stage with the same name. A
   child's children derive from the child's id the same way.
2. `spawn/with-spawns` runs after a stage completes, when its config names
   a `:stage/spawn-fn`. It calls the spawn fn, realizes the requests inside
   a catch, and returns the result with `:stage/spawns`: one stage def per
   request, in the order returned, each depending on the parent and
   inheriting its connector ref when the request names none, as before.
   The stage fails instead when:
   1. the spawn fn is not in the context's `:spawn-fns`: a configuration
      failure, which `execute-pipeline`'s preflight already refuses before
      a run; a direct `execute-stage` caller used to get no children;
   2. the spawn fn throws, including an `AssertionError` from a failed
      `assert`, as data-quality treats a rule: a permanent failure, or a
      transient one when the thrown anomaly is retryable, as for a
      transform. Other JVM errors stay fatal;
   3. the spawn fn returns something other than nil or a collection of
      requests (a string, a map or a number), a request has no non-blank
      string `:spawn/name`, which includes any request that is not a map,
      two requests share a name (the name is the child's key), or a
      request is not plain data by `pipeline-plan/plain-value?`, the check
      admission applies to a plan, for example because it holds a function.
      These are execution failures. The last keeps `:stage/spawns` plain
      data that a backend can record and restore.
   A failed spawn keeps the stage's time window but drops its records and
   cursor, so an ingest stage whose spawning failed does not advance its
   cursor. The five new messages in the user-locale catalog name the
   stage and what to fix: the spawn fn key to register, an answer that is
   not a collection of requests, a request missing its name, the name two
   requests share, or a request that is not plain data.
3. `execute-stage` applies `with-spawns` before computing the stage's
   outcome, so a spawn failure shows in `:stage/outcome`.
4. `scheduler/step-pipeline` injects `(:stage/spawns result)`.
   `inject-spawned-stages!` now takes those stage defs and the parent's id.
   `generate-spawns` is gone.
5. pipeline-runner depends on pipeline-plan. The data-foundry project
   already includes it.

## Testing Plan

1. `spawn-test` (new):
   1. A completed stage's result lists its children with ids from
      `child-stage-id`, the parent as their dependency and the requested
      family; running it again gives equal stage defs; another parent id
      gives other child ids.
   2. A stage that names no spawn fn has no `:stage/spawns`; a spawn fn
      that returns nil gives an empty one; a cancelled stage has none and
      its spawn fn is not called.
   3. A table of bad decisions: a spawn fn that throws, a lazy seq that
      throws when read, a thrown timeout anomaly (transient), a failed
      `assert` directly and in a lazy seq, a number, an empty string, a
      map, a request that is not a map, one without a name, one with a
      blank name, two with one name, one holding a function, and no
      registered spawn fn. Each fails the stage with the expected error
      kind and outcome and no children, records or cursor.
   4. An ingest stage over a source that returns a cursor: when its spawn
      fn succeeds, the stage result and the run's connector cursors carry
      the cursor; when it throws, neither does, so the next incremental
      run reads the same input again and spawns the children it missed.
   5. One pipeline run twice, whose child spawns a grandchild: the same
      stages run in the same order both times, with the derived ids.
2. `identity-test` (new): the child id for a fixed parent and name is
   pinned to a literal, computed separately from the same bytes; another
   name or parent gives another id; a child of a run id named like a plan
   stage does not get that stage's id.
3. The existing pipeline-runner, pipeline-plan and ETL base tests pass on
   the JVM: 117 tests, 623 assertions. They include the five
   `execute-pipeline` spawn tests and the ETL qualification fixtures that
   run spawned children.
4. Mutation checks: random child ids, no duplicate check, no blank-name
   check, no missing-fn branch, a failure that keeps records, spawning
   after a stage that did not complete, no catch, no `AssertionError`
   catch, no answer-shape check, no plain-data check, a failure that
   keeps the cursor, `execute-stage`
   without `with-spawns`, a scheduler that ignores `:stage/spawns`, and
   children under the stage id prefix each fail a test.

## Deployment Plan

None. Behavior changes for existing pipelines:

1. Child ids are stable. Before, they were random, and the order among
   children ready at the same time varied between runs, because the
   scheduler takes the first of a set of ready ids. It is now the same on
   every run.
2. A stage run of a stage with a spawn fn carries `:stage/spawns`, the
   child stage defs. Run summaries and workbench snapshots read stage
   names, statuses, counts and quality reports from stage runs, not this
   key.
3. A spawn fn that throws fails its stage and the run returns a failure,
   where before `execute-pipeline` threw. An unnamed request or a repeated
   name now fails the stage, where before an unnamed child ran and a
   repeated name dropped records downstream. An empty string or map, which
   before spawned nothing, now fails the stage.
4. Spawn requests must be plain data. A spawn fn that put a built quality
   pack, with its check fns, into a child's config could spawn a validate
   child before; that request now fails its stage. A spawned child's
   rules would have to be bound when the child runs, and no such binding
   exists yet. No spawn fn in this repo builds such a child; the only
   spawn fns are in tests.

## Related Issues/PRs

1. #2435: admission and stage execution (this is A5).
2. #2744: admitted plans with stable run and stage ids (A3).
3. #2751: the single-stage executor (A4).
4. #2764: binding an admitted plan for execution (A4).
