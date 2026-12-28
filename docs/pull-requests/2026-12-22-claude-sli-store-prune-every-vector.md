<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the SLI store drops expired entries from every vector

## Overview

The SLI subscriber's append now drops entries older than the longest SLI
window from every vector in the meta loop's metrics store, not only from the
vectors the append wrote to.

## Motivation

Diagnosis counts every failure event the store holds, with no time window.
With the old prune, a failure event older than the longest window stayed in
the store for as long as no later failure was appended, because only a failed
run's event appends to `:failure-events`. In a long-lived process those old
failures kept producing recurring-failure diagnoses while every later run
completed.

No production caller attaches the subscriber on main yet. #3233 attaches it to
every spec-driven CLI run, and its review found this; it lands first so #3233
stays under the PR size budget.

## Changes in detail

| File | Change |
|------|--------|
| `agent/meta/sli_subscriber.clj` | `drop-expired` cuts every vector in the store with `update-vals`; `apply-event!` no longer collects the entry types an event appended to |
| `agent/.../sli_subscriber_test.clj` | A completed run's entry drops an expired failure event from `:failure-events` |

Behavior to note:

- The store's other writer, `record-workflow-outcome!`, stamps each entry with
  the time it records it, so its entries are kept until they are older than
  the longest window, as the subscriber's own are.
- An entry with no `:timestamp` is dropped by any append, as it already was
  from the vectors an append wrote to. Neither writer produces one.

## Testing plan

- `sli-subscriber-test` passes, including the new
  `expired-entries-dropped-from-every-vector-test`.
- With the old prune, which cut only the vectors an event appended to, the new
  test fails.
- The agent component suite passes.
- clj-kondo reports 0 errors and 0 warnings on the changed files, and stratum
  lint passes on each.

## Deployment plan

No migration or configuration. Nothing changes until a caller attaches the
subscriber.

## Related

- #3233 attaches the subscriber to each spec-driven CLI run
- #3225 added the subscriber and its prune

## Checklist

- [x] Tests ship with the code (rule 716)
- [x] Commit under 200 reportable lines; PR under 600
- [x] Stratum lint and clj-kondo clean on the changed files
