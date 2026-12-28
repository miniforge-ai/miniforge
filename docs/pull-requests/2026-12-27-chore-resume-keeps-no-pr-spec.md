<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): a spec for resume keeping the --no-pr choice

## Overview

A new work spec, `work/resume-keeps-no-pr.spec.edn`. A run started with
`--no-pr` and then resumed opens a PR. The spec makes the choice last
across a resume.

## Motivation

Dogfood run `96ba417e` (2026-12-27) was started with `--no-pr` and failed in
review. Before resuming it, I read its checkpoint. The machine snapshot holds
no `:create-pr?`.

The code agrees:

1. `run-spec-workflow` puts `:create-pr? false` in the execution options.
2. `release-publish/create-pr-option` reads the option. Without it, the
   phase config decides, and the default is true.
3. `build-machine-snapshot` keeps `persisted-execution-keys`. The execution
   options are not among them.
4. `resume-workflow` builds the resumed run's options and sets no
   `:create-pr?`.
5. `mf resume` declares no `--no-pr` option. `mf run --resume --no-pr`
   accepts the flag and does not use it.

So the resumed run would open a PR at release, and its observe phase would
start the PR monitor. The run was left unresumed.

## Changes in Detail

1. `work/resume-keeps-no-pr.spec.edn`: the new spec. Tier high, theme
   `dogfood-resilience`.
2. `work/QUEUE.md`: regenerated, with one new row.

The spec's rule has two parts. The machine snapshot records that a run opens
no PRs, and a resume passes that on. `--no-pr` on a resume turns PRs off for
a run that recorded nothing. No flag turns them back on.

## Testing Plan

1. The spec file reads as EDN and holds every key the work-spec rule
   requires.
2. `bb work:queue` lists it under `dogfood-resilience` at tier high.
3. Each statement about the code was checked against `main`:
   `run-spec-workflow`, `create-pr-option`, `run-opens-prs?`,
   `build-machine-snapshot`, `persisted-execution-keys`, `resume-workflow`
   and the `resume` command's option spec.
4. The snapshot of run `96ba417e` was read as EDN. It has no
   `:execution/opts` key and no `:create-pr?` key.

## Deployment Plan

No deployment steps. Only a work spec and the queue change.

## Related Issues/PRs

[#3590](https://github.com/miniforge-ai/miniforge/pull/3590) fixes the fault
that stopped the run in review.

## Checklist

1. The spec names functions, not line numbers.
2. Each acceptance criterion is one test.
3. `work/QUEUE.md` is regenerated.
