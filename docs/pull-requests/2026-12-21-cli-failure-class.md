<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): a spec-driven run's failed event carries its failure class

## Overview

Third of four changes for `work/rn-04-sli-slo-engine.spec.edn`. The spec's
SLI-6 counts a `:workflow/failed` event only when it carries
`:failure/class`, and a spec-driven run's terminal failed event never does:
both CLI publishers in `workflow_runner/lifecycle.clj` call
`es/workflow-failed` without the optional class. The workflow runner's own
failed event does carry one (`runner-failure-event/data`), but
`run-workflow-from-spec!` runs the pipeline with `:skip-lifecycle-events`,
so a spec-driven run never publishes that event.

This change gives both CLI publishers the class. Nothing reads it yet: the
fourth change subscribes each run's event stream to the meta loop's
metrics store.

## Changes in detail

- `runner-failure-event/failure-class` returns the `:failure/class` that
  `data` already computes for the runner's failed event, and the workflow
  interface exports it. The CLI uses the same classification as the
  runner's own event (the failure the context's errors and phase results
  select, by anomaly type, exception class, then message) instead of a
  second, weaker reading of the result.
- `publish-completion-event` passes that class on the failed branch only.
  That branch also covers a cancelled result whose cancel record the stream
  refuses, which already fails closed to a failed event; it now carries a
  class too. Completed and cancelled events are unchanged.
- `publish-failure-event!` takes the class as a new last argument, and a
  nil class publishes no `:failure/class` key. Both callers are in
  `execute-with-events`, and both pass nil for a cancellation, since N3
  §3.21 says consumers that count failures must not count cancellations:
  - A pipeline throw passes `thrown-failure-class` of what was thrown.
    It is nil when the run was interrupted. The Throwable or a cause in
    its chain may be an `InterruptedException` or a
    `ClosedByInterruptException`: the workflow runner's crash boundary
    rethrows an interruption rather than recording a failure, so a
    cancelled run reaches this catch. Or what was thrown may be the
    `:unavailable` anomaly the run-owner lock throws when taking the lock
    is interrupted, which keeps the interruption's class name under
    `[:anomaly/data :anomaly/ex-class]`. Otherwise a thrown anomaly's type, subtype and
    category decide first, then the exception's class and message, as
    they do for the runner's own failed event. A run-owner lock conflict
    is thrown with `throw+` outside the runner's boundary; its `:conflict`
    type classifies it as `:failure.class/concurrency`, which the
    Throwable wrapper's class and message alone would not. The class is
    the one an anomaly made from an exception preserved, under
    `[:anomaly/data :anomaly/ex-class]` or `:anomaly/ex-class`, when there
    is one, as the runner's own event reads it. The wrapper `throw+` puts
    an anomaly in is `clojure.lang.ExceptionInfo`, which classifies
    nothing, so a `:fault` anomaly made from a socket timeout would
    otherwise lose its `:failure.class/timeout`.
  - The cancellation path in `finally` passes nil. That path still
    publishes `:workflow/failed` rather than `:workflow/cancelled`, as
    before; this change does not touch which event it publishes.
- No event or event field is added: `:failure/class` is an existing
  optional field of `:workflow/failed`. Every project that has the CLI base
  already includes `failure-classifier` and `workflow`.

## Testing

- `runner-failure-event-test`: `failure-class` equals the class `data`
  reports, for a timeout exception and for an empty context.
- `execution-test`: a pipeline that throws `SocketTimeoutException`
  publishes one `:workflow/failed` with `:failure.class/timeout`; one that
  throws `InterruptedException` publishes one with no `:failure/class`
  key, as does one that throws the lock's anomaly for an
  `InterruptedException` or a `ClosedByInterruptException`; one that throws a `:conflict` anomaly with `throw+`
  publishes one
  with `:failure.class/concurrency`; one that throws a `:fault` anomaly
  made from a `SocketTimeoutException`, with a message no timeout pattern
  matches, publishes one with `:failure.class/timeout` (without the
  preserved class it is `:failure.class/unknown`); a sandbox setup failure's failed
  event carries the class `workflow/failure-class` gives its result.
- `cancelled-result-test`: `publish-failure-event!` with a nil class
  publishes a failed event with no `:failure/class` key.
- The execution test's stub of `publish-failure-event!` takes the new
  argument.
