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
   `publish!` returns that anomaly. Its other steps (the sequence number,
   a random or snowflake id) do not throw.
4. `msg/t` does not throw for a key missing from the catalog (it gives
   the key's name and one warning on stderr) or for a parameter left out
   (the token stays as written; a nil value gives ""). The agent catalog
   is read on the process's first lookup, and an agent catalog file that
   does not parse as EDN throws there.
5. One throw is left inside `publish!` on the legacy path. The first event
   a process redacts loads the redaction policy, and that load throws at
   config's resource boundary when the shipped policy file is missing or
   lacks a required key. Every event on a legacy stream goes through the
   same redaction, so the same throw comes from the first event the stream
   publishes, whichever it is. On a current-profile stream, preparation
   turns it into an anomaly.
6. So the old catch covered two throws, both from a broken shipped
   resource: an agent catalog that does not parse, and a missing or
   incomplete redaction policy. Each is read through a `delay`, so it
   fails the process's first lookup or publish, wherever that happens, and
   every one after it. Neither is specific to this event.

So a failed delivery reaches `emit-prompt-size!` as data. The catch took
only an Exception thrown by the stream's own code, such as the redaction
policy failing to load, which is a bug to surface, not hide.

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
4. An interrupt is no longer lost. The old `(catch Exception _ nil)` also
   took an `InterruptedException`, such as one a current-profile stream
   throws on (Motivation, item 2), and returned nil without setting the
   thread's interrupt flag again, so the role went on as if it had not
   been interrupted. Now the interrupt reaches the role's caller.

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
which the catch used to hide, now reaches the role's caller. The two
found (Motivation, item 6) come from a broken shipped resource and fail
every catalog lookup or legacy publish in the process, not only this
event's.

## Related Issues/PRs

1. Follows #3382, which moved the emitter into `context-budget` and named
   this follow-up.
2. Rule 005, exceptions as data.

## Checklist

1. No catch is left in `emit-prompt-size!`.
2. A failing sink and a failing subscriber are tested at the emitter.
3. The mutants show the test fails if either failure escaped the stream.
