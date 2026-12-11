<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(etl): run packs as admitted plans on a named execution backend

## Layer

Adapter (the ETL base), plus one pass-through on the pipeline-config
interface that exposes its existing placeholder resolver.

## Depends on

1. #2815 (execution backends, open): this branch is stacked on it.

## Overview

`run-pack` now admits the pack's pipeline as a plan, binds the plan, and
runs it on the execution backend the caller names in its context under
`:execution/backend`, or `:local` when it names none. A backend this
runner does not have fails the run before any stage runs.
`validate-pack` admits and binds the same way, so a pack that validates
is one `run-pack` admits.

## Motivation

Issue #2435 asks the ETL runner to select its execution backend after
admission and to fail on an unknown backend instead of running locally.
Until now `run-pack` resolved the pipeline with fresh random ids and
called `execute-pipeline` directly.

## Changes in Detail

1. `run-pack` loads the pipeline, reads the environment file once, and
   resolves its placeholders from that same read, so admission hashes the
   file the connectors are built from even if it changes during the run.
   Then it:
   1. Admits the pipeline with the environment as written under `context`'s `:request/key`, or the
      pipeline path when there is none. Stage ids derive from that key
      and the stage names, so running the same pack under the same key
      gives the same ids.
   2. Binds the plan with `pc/bind-plan` against the instantiated
      connectors, the environment's stage overrides and the built-in
      quality rules. Cursor priming and persistence use the bound
      pipeline, as they used the resolved one.
   3. Selects the backend: `{:local (local-backend worker)}`, where the
      worker binds the plan the same way. An unknown kind is a run
      failure carrying the `:unsupported` anomaly, with no
      `:pipeline-run`.
   4. Submits the plan and awaits its result with no time limit; the
      result is `execute-pipeline`'s, as before, with the backend's
      `:execution/id`. Each `run-pack` call builds its own local backend,
      so running a pack again under the same key runs it again.
   5. When the caller's thread is interrupted while it waits, cancels the
      run, waits for it to stop, and passes its result on to cursor
      persistence. The interrupt flag is held clear while the cursors are
      written and set again after: the store's pprint runs STM
      transactions, which consume a pending interrupt, and a FileChannel
      force that met one would fail the write. A run cancelled during its last
      stages completes, so a run that published records its watermark,
      and the next incremental run does not replay that data.
2. A refused admission or an unknown backend becomes a run failure whose
   `:anomaly` is the refusal and whose message is the refusal's.
3. When an incremental run completes but its watermark cannot be
   written, the run failure keeps the backend's `:execution/id` beside
   the run.
4. `validate-pack` admits and binds under the pipeline path, then
   preflights the bound pipeline. `instantiate+resolve` is gone. The
   runner no longer calls `pc/resolve-pipeline`, which stays in
   pipeline-config: thesium-workflows' research lens calls it directly.
5. `pipeline-config`'s interface gains `resolve-env-config`, a
   pass-through to the resolver `load-env-config` already applies after
   its read.
6. `runner.clj`, `cursors.clj`, their tests and pipeline-config's
   `interface_test.clj` gain the `(comment …)` block rule
   210 asks of every namespace a PR edits.

## Testing Plan

1. New `runner-test` tests:
   1. One ratio pack run twice under one key, the second naming `:local`,
      gives the same four stage ids twice; under another key it gives
      four other ids.
   2. A context naming `:remote` fails with `:unsupported`, no run, and
      no output file.
   3. A pipeline with two stages of the same name fails validation and
      the run with admission's `:invalid-input`, and publishes nothing.
   4. A run, then a validation, each read the environment file once.
   5. A wait interrupted once is followed by a cancel and a second wait,
      returns the run's own result, and leaves the interrupt flag set; a
      wait not interrupted makes one call and leaves the flag clear. The
      backend here is a stub that keeps the protocol's interrupt contract.
   6. With an interrupt pending, the cursor write runs with the flag
      clear, a real cursor-store write lands, and the flag is set again
      after both.
2. A new `cursors-test` case: a watermark write blocked by a directory
   fails the run and keeps its `:pipeline-run` and `:execution/id`.
3. `resolve-env-config-test` in pipeline-config: placeholders resolve,
   and other values are kept.
4. The existing ETL tests run every pack through admission and binding:
   the shipped data-foundry packs validate with their stage counts, the
   preflight qualification fixtures refuse as before, incremental cursors
   carry across runs, and the ratio pack publishes.
5. Each of these changes fails a test: ignoring `:request/key`, running
   an unknown backend's plan locally, validating with the old resolve
   path instead of admission, reading the environment a second time for
   the resolved form, not cancelling or not draining an interrupted
   run, not setting the interrupt flag again, leaving it set during the
   cursor write, and dropping
   `:execution/id` from a failed watermark write.
6. On the JVM, with #2815's latest head merged in, the ETL base,
   pipeline-runner and pipeline-plan tests pass: 16 namespaces, 134
   tests, 739 assertions. The pipeline-config interface tests pass: 27
   tests, 65 assertions. The strata audit reports 0 violations.

## Deployment Plan

1. Stage ids in ETL run results are now stable per request key instead
   of random per run. Cursors are stored by stage name and schema, so
   incremental watermarks carry over unchanged.
2. A pack whose pipeline or environment admission refuses now fails at
   validation and at run time with admission's message.

## Related Issues/PRs

1. #2435: admission and stage execution (A6).
2. #2815: execution backends.
