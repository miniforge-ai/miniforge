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

Title, priority, theme, normative refs and workflow type are unchanged, so
`work/QUEUE.md` is unchanged.

## Testing Plan

1. The spec file reads as EDN and holds every key the work-spec rule
   requires.
2. `bb work:queue` lists the spec in the same theme, at the same tier.
3. Each statement about the code was checked against `main`:
   `resolve-monitor-config`, `step-monitor-loop!`, `poll-prs` and
   `pr-info->worklist-entry`.

## Deployment Plan

No deployment steps. Only a work spec changes.

## Related Issues/PRs

1. [#3341](https://github.com/miniforge-ai/miniforge/pull/3341) and
   [#3355](https://github.com/miniforge-ai/miniforge/pull/3355) are the two
   merged tasks.
2. The remaining task is the next dogfood run's input.

## Checklist

1. No task that is still open was dropped.
2. No statement about the code is out of date.
3. `work/QUEUE.md` needs no change.
