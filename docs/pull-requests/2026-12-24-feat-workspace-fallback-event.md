<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(event-stream): a `:workspace/fallback` event

## Overview

Adds the event type a run publishes when its worktree was not made at its
base. `event-stream/workspace-fallback` builds it from the worktree
executor's record, `{:kind :detached-head :base-ref <branch> :reason
<git's error>}`, and the worktree's environment id. Its message, from the
catalog, names the worktree and the base it is not at. The event is
`:public`, so audit logs carry it.

This PR only adds the event. Nothing publishes it yet.

## Motivation

`provision/create-empty-worktree` falls back to `git worktree add
--detach <path>` when it cannot create the task branch. That worktree is
at the host's HEAD, not at the base it was asked for, and the result
says nothing about it. The fix comes in three PRs, one stratum each:

1. This one (event-stream): the event.
2. dag-executor (`fix/worktree-base-fail-closed`, stacked on PR #3352):
   local mode fails closed with a typed error naming the base; governed
   mode keeps the fallback, since its placeholder's content is not used,
   and records it as `:fallback` in the environment's metadata.
3. workflow (`fix/run-default-branch`): a run that names no branch
   starts from the repository's default branch instead of a fixed
   "main", and a governed run whose environment carries `:fallback`
   publishes this event.

## Changes in Detail

| File | Change |
|------|--------|
| `event_stream/core.clj` | New `workspace-fallback [stream workflow-id environment-id fallback]`. |
| `event_stream/interface.clj`, `interface/events.clj` | Export it. |
| `event-type-registry.edn` | Registers `:workspace/fallback` as `"workspace/fallback"`, not browser-handled. |
| `event_stream/schema.clj` | `:workspace/fallback` is `:public`. |
| `messages/en-US.edn` | `:workspace/fallback`. |
| `workspace_fallback_test.clj` | New: two tests. |

The catalog text `:workspace/fallback` describes the one fallback kind
there is, `:detached-head`: a worktree made at the host's HEAD because
its base could not be used. A later kind needs its own text, chosen by
`:kind`; this text must not be reused for it.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `workspace-fallback-test` (new):
   1. The registry has the constructor and its JSON string, and the
      event is `:public`.
   2. The event carries the run id, the environment id and the record,
      and its message is the catalog's text naming the base.
2. The event-stream component's 85 test namespaces, including
   `event-type-registry-test`.
3. Mutant: without the schema's `:public` entry the event defaults to
   `:internal`, and the new test fails.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: the 85 namespaces ran 619 tests and 5085 assertions, with 0
failures and 0 errors. The two new tests take under 1 ms each. The
mutant failed 1 assertion.

## Deployment Plan

None. Nothing publishes the event until the workflow PR lands.

## Related Issues/PRs

1. PR #3352 (`fix/worktree-provision-deadline`): the provisioning code the
   dag-executor PR changes.
2. `fix/worktree-base-fail-closed` and `fix/run-default-branch`: the two
   PRs that use this event.

## Checklist

- [x] Apache 2.0 header on new files
- [x] User-facing text in the message catalog
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New tests take under 100 ms
