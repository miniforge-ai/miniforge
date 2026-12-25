<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): publish the prompt-size event without a catch

## Overview

`context-budget/emit-prompt-size!` wrapped its publish in
`(catch Exception _ nil)`. The event stream already logs a failing sink or
subscriber and returns the event, so the catch only hid failures that are
real bugs, and it would have taken an interrupt without setting the
thread's flag again. This PR removes the catch and tests that a failing
sink and a failing subscriber still give the emitter's caller the event.

## Motivation

Rule 005 (exceptions as data) forbids catching to a value in component
code. The catch came from the planner's emitter on main and moved into
`context-budget` with #3382, which noted this follow-up. What `es/publish!`
does on each path:

1. A legacy stream runs each sink in `deliver-to-sink!` and each
   subscriber in `deliver-to-subscriber!`. Both catch an Exception, log it
   when the stream has a logger, set the interrupt flag again when the
   cause is an interrupt, and carry on. The sink's outcome goes into the
   returned event's metadata.
2. A current-profile stream turns a throw while preparing or committing
   the event into an anomaly. A listener that throws during delivery is
   logged and skipped. An Error or an interrupt among the causes is thrown
   on.
3. `create-envelope` returns an anomaly when the id generator fails, and
   `publish!` returns that anomaly.

So a failed delivery reaches `emit-prompt-size!` as data. The catch took
only an Exception thrown by the stream's own code, which is a bug to
surface, not hide.

## Changes in Detail

1. `context-budget/emit-prompt-size!` calls `es/publish!` with no
   `try`. Its docstring says it returns what `es/publish!` returns, and
   that the stream logs a failing sink or subscriber and still returns the
   event.
2. `context_budget_roles_test`: a stream whose one sink and one subscriber
   both throw `ex-info`. The emitter returns the event for the role, and
   the stream's log holds that one event.
3. The callers, `planner` and `reviewer`, ignore the return value, as
   before.

## Testing Plan

1. Run through the shared JVM lock: context-budget-roles, planner and
   reviewer tests, and event-stream's core tests. 116 tests,
   557 assertions, 0 failures. The new test takes under 2 ms.
2. Mutants, each written to disk, run, and restored. All 3 were killed:
   1. event-stream's `deliver-to-sink!` throwing the sink's exception
      instead of recording it.
   2. `deliver-to-subscriber!` throwing the subscriber's exception.
   3. `emit-prompt-size!` returning nil instead of the published event.
3. After the mutants were restored, the same run had 0 failures. No test
   ran `gh`.
4. `bb test:graalvm` passes.
5. clj-kondo: 0 errors and 0 warnings on the changed Clojure files.
   stratum-lint passes on them.

## Deployment Plan

No migration. A sink or subscriber failure behaves as before: the stream
logs it and the role goes on. An exception thrown by the stream itself,
which the catch used to hide, now reaches the role's caller.

## Related Issues/PRs

1. Follows #3382, which moved the emitter into `context-budget` and named
   this follow-up.
2. Rule 005, exceptions as data.

## Checklist

1. No catch is left in `emit-prompt-size!`.
2. A failing sink and a failing subscriber are tested at the emitter.
3. The mutants show the test fails if either failure escaped the stream.
