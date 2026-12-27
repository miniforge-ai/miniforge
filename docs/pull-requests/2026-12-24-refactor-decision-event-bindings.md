<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(event-stream): bind decision fields once in cp-decision-created

## Overview

`cp-decision-created` read each optional field from its options map
twice, once to test it and once to emit it. It now destructures the
fields once in a `let` and tests and emits the bound values. A review
comment on #675 asked for this. The emitted event is unchanged.

## Motivation

PR #675 merged on 2026-04-28 with four review threads resolved, none
of them by a code change. The fixes were committed on the local branch
`feature/richer-control-plane-decision-context` and never pushed. This
PR ports the one fix that still applies. The other three:

1. **Stable order of `:cp/capabilities` and `:cp/tags`** (Copilot).
   The branch sorted set inputs before `vec`. Not needed. The
   orchestrator passes the registry's keyword sets. The agent
   supervisory bridge already sorts its capabilities and builds its
   tags as a vector. The order `vec` gives a set is unspecified: equal
   sets usually give the same order, but elements whose hashes collide
   keep their insertion order. No consumer depends on the order: the
   supervisory accumulator copies the capabilities vector, and the Rust
   entity holds a `Vec<String>`.
2. **`:agent/metrics` missing from the AgentSession schema** (Copilot).
   Not needed. `AgentSession` in `supervisory_state/entities.clj` is an
   open Malli map, so an agent with `:agent/metrics` validates, and
   nothing strips unknown keys. Its docstring says it mirrors the Rust
   `AgentSession`, which has no metrics field. Adding the key to the
   Clojure schema alone would break that mirror.
3. **Drop the event's `:message` from agent metadata.** Not ported.
   #675's review asked for that message to be localized; the branch
   removed it from `event->agent-info`'s `:agent/metadata` instead.
   Nothing reads that key: no code outside the adapter's own tests
   calls `create-event-bridge`, no namespace requires the adapter, and
   the orchestrator only registers what an adapter's `discover-agents`
   returns, which for this adapter is empty. The message is the English
   text event-stream builds in its event constructors, so the fix the
   review asked for belongs there, in a later PR that moves that text
   to event-stream's message catalog.

The branch also omitted an empty `:options` from the event. That is
left out: the supervisory accumulator already drops empty options when
it builds the DecisionCard.

## Changes in Detail

| File | Change |
|------|--------|
| `event-stream/src/.../core.clj` | `cp-decision-created` destructures `:priority :type :context :options :deadline` once. `:type` binds as `decision-type`, so it does not shadow `clojure.core/type`. The body is re-indented to sit inside its `let`. |

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `ai.miniforge.event-stream.core-test`, whose `cp-decision-created-test`
   covers the priority-only and the full options forms.
2. `ai.miniforge.supervisory-state.accumulator-test`, which builds
   DecisionCards from these events.
3. `ai.miniforge.control-plane.orchestrator-test`,
   `orchestrator-edge-test` and `orchestrator-supplemental-test`: the
   orchestrator emits these events.
4. clj-kondo reports nothing on the changed file, and
   `bb lint:stratum-files` passes on it.

Result on this branch: the five namespaces above ran 193 tests and 546
assertions, with 0 failures and 0 errors.

## Deployment Plan

None.

## Related Issues/PRs

1. #675: the review threads this follows up.
2. `feature/richer-control-plane-decision-context`, the local branch
   this came from: its other changes are not needed (items 1 to 3
   above).

## Checklist

- [x] No behaviour change
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on the changed file
