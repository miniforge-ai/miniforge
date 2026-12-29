<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(etl): a pack's run is keyed by its pipeline and environment files

## Layer

Base `etl`: `etl.runner` and `etl.execution`. One behavior changes: the key that a pack is admitted under when
its caller names none. No new namespace, and nothing new is called.

## Overview

`runner/run-pack` admits a pack as a plan under a request key. The plan's run id and its stage ids derive from
that key. A caller that named no key got the pipeline's path as it was typed. It now gets the canonical paths of
the pipeline's file and of the environment's file. So a pack has one key however its paths are written, and
another key for each environment that it runs with.

## Motivation

Part of #2424. The PR after this one keeps a pack's run on disk while it lasts, in a store that knows a run by
its plan's run id, so that another process can go on with it. Under the old key that would go wrong twice:

1. `pack/pipeline.edn` and `./pack/pipeline.edn` named two runs. A process started with the second spelling
   would not find the unfinished run of the first, and would run the pack beside it.
2. One pipeline run with two environments, as dev and prod, named one run. An unfinished run with the first
   would refuse a run with the second as a changed plan.

## Changes in Detail

1. `runner/run-key`, private, gives the context's `:request/key`, or the canonical paths of both files joined
   by a line break. `run-pack` and `validate-pack` admit under it.
2. `execution/keep-run!` writes the record outcomes under the key that the plan was admitted under,
   `:plan/request-key`. Before, it worked the key out a second time, as the context's key or the pipeline's
   path, which would no longer be the plan's key. A recovery (`:outcomes/recover`) admits under the key that
   this file records. A bound pipeline's id is its plan's run id, and `pipeline-runner` refuses a recovery of a
   pipeline with another id, so the two keys must agree.
3. The docstring of `cursors/by-stage-id` said that stage ids are minted fresh each run. They derive from the
   request key, and the text now says so.
4. What changes for a caller. A pack that runs without a key of its caller's gets another run id and other
   stage ids than before, once. Nothing that the base keeps is found by a stage id: the cursor store keys by
   stage name and schema name, and a record's deliveries are kept by stage name. An outcomes file written before
   this change records the old key, and a recovery from it admits under that key, as before. A caller's
   `:request/key` is used as before.
5. Limit. Two pairs of files could get one key if a path held a line break. Their runs would then have one run
   id and the same stage ids, as two packs run under one caller's key have today.

## Testing Plan

1. `runner-test`, new, one test, in `bases/etl/test` (7 ms, then 1 ms). Without a key of the caller's, the key
   is both files' canonical paths, one to a line. The same pipeline by another path gives the same key. Another
   environment gives another key. A caller's key is used, whatever the paths.
2. The tests that run a pack pass unchanged: `runner-integration-test` (10 tests), `recover-integration-test`
   (4), `outcomes-integration-test` (5) and `cursors-integration-test` (9) in `projects/data-foundry/test`, and
   `execution-test` (2), `recover-test` (2) and `main-test` (1) in `bases/etl/test`. On the JVM the 34 tests (172
   assertions) pass, each run twice.
3. I broke the change one place at a time, in nine places, and ran `runner-test` and the first three of the
   integration namespaces on each (91 assertions). Every one fails a test. Outcomes kept under the pipeline's
   path, or under the context's key alone, fail the recovery tests, which shows that the file and the plan must
   have one key.
4. Not run here: the base's other tests. CI runs them.

## Deployment Plan

None. The next run of a pack without a caller's key is admitted under the new key.

## Related Issues/PRs

Part of #2424 (tracker #2421). Base: `main`; it depends on no open PR. The durable run of a pack, which comes
after #3713 and #3707, builds on this key.

## Checklist

- [x] A caller's `:request/key` is used as before.
- [x] A recovery from an outcomes file written before this change admits under the key that file records.
- [x] No network, credentials or private data.
