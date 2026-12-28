<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): the observe-own-prs spec lists only the task that remains

## Overview

`work/observe-own-prs.spec.edn` listed three tasks. Two have merged. The spec
now describes the third alone: the observe phase passes its run's PR numbers
to the PR monitor.

A new spec, `work/observe-phase-layer-budget.spec.edn`, blocks it. It splits
the observe phase's namespace, which no commit can touch as it is.

## Motivation

A work spec is the planner's and the implementer's main context. A task that
has merged but is still listed can be planned and written a second time.
`agents.md` says to remove a completed task from its spec.

The two merged tasks:

1. `pr-poller/poll-prs`, in
   [#3341](https://github.com/miniforge-ai/miniforge/pull/3341).
2. The monitor loop's `:pr-numbers` config, in
   [#3355](https://github.com/miniforge-ai/miniforge/pull/3355).

Until the third task lands, a run that opens a PR still starts a monitor that
watches every open PR its account authored.

## Changes in Detail

1. The description states what the monitor already does with `:pr-numbers`.
   It keeps the one task left, which is in `enter-observe`.
2. `:spec/intent :scope` drops the four `components/pr-lifecycle` paths.
3. A new constraint says `components/pr-lifecycle` does not change. It
   replaces the two constraints on `miniforge pr monitor` and comment routing.
4. The constraint on what tests stub no longer names pr-lifecycle functions.
   The docstring constraint names `enter-observe` only: `step-monitor-loop!`
   already says which PRs it watches.
5. The five acceptance criteria for the poller and the monitor loop are
   removed. Their tests are on `main`. The two observe-phase criteria stay,
   unchanged.

6. `:blocked-by` names `observe-phase-layer-budget.spec.edn`.
7. `work/observe-phase-layer-budget.spec.edn` is new. `observe_phase.clj` has
   five layers on `main`, and `bb lint:stratum` rejects a staged namespace
   with more than three. The spec moves definitions to new namespaces, with
   no change in behaviour.
8. `work/QUEUE.md` is regenerated. It lists the new spec and marks
   `observe-own-prs` as blocked.

Dogfood run `96ba417e` (2026-12-27) showed the block. It implemented the
remaining task in `observe_phase.clj`, and its implement and verify phases
passed. The `:lint` gate excuses a finding the base commit has too. The
pre-commit hook does not, so the change could not be committed.

## Testing Plan

1. The spec file reads as EDN and holds every key the work-spec rule
   requires.
2. `bb work:queue` lists the spec in the same theme, at the same tier.
3. Each statement about the code was checked against `main`:
   `resolve-monitor-config`, `step-monitor-loop!`, `poll-prs` and
   `pr-info->worklist-entry`.
4. The new spec's statements were checked the same way: the five `Layer`
   headings of `observe_phase.clj`, the definitions it names, and
   `config/phase/namespaces.edn`.
5. `bb lint:stratum` over the run's staged change reported SL003 for
   `observe_phase.clj`.

## Deployment Plan

No deployment steps. Only a work spec changes.

## Related Issues/PRs

1. [#3341](https://github.com/miniforge-ai/miniforge/pull/3341) and
   [#3355](https://github.com/miniforge-ai/miniforge/pull/3355) are the two
   merged tasks.
2. The split is the next dogfood run's input, then the remaining task.

## Checklist

1. No task that is still open was dropped.
2. No statement about the code is out of date.
3. `work/QUEUE.md` is regenerated.
