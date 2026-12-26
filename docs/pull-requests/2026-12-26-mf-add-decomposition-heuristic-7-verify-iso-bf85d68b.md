<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the planner keeps in one task what only passes verify together

**PR:** [#3540](https://github.com/miniforge-ai/miniforge/pull/3540)
**Branch:** `mf/add-decomposition-heuristic-7-verify-iso-bf85d68b`
**Base:** `main`

## Overview

The planner's prompt now says that verify runs on each task by itself. Work that only
passes verify together is one task, across component boundaries too.

## Motivation

Verify runs on each task of a plan before the tasks after it start. It runs the tests
of every component that depends on the change. The prompt did not say so. It told the
planner to split at every component boundary.

On 2026-12-26 a run on the spec behind
[#3505](https://github.com/miniforge-ai/miniforge/pull/3505) got two tasks. The first
was a one-line export in `worker-model`. The second used it in
`job-runner-environment`, whose tests fail on a busy host until they use it. The first
task failed verify on tests that only the second repairs, and the run was stopped.

## Changes in Detail

1. `planner.edn` has a new heuristic 7. A spec that asks for one task gets one task.
   The heuristic names three usual cases:
   1. a name that only one later task uses;
   2. a spec that repairs failing or flaky tests;
   3. a removed name or a changed signature.
2. Heuristic 1 and the sentence that says `you MUST decompose` name heuristic 7 as
   their exception.
3. `prompts_test.clj` checks each of these statements, and that the exceptions point
   at the right heuristic.
4. The spec moves to `work/done`.

Miniforge wrote the first version of this PR in an unattended run. Review changed
three things:

1. The first wording, lightly edited, still split the spec above in two of three tries.
   The planner reasoned that an added export breaks no test, so verify would pass. The
   rule now says that this is not enough, and names the export as a case of its own.
2. The first tests passed when the prompt no longer said `alone` or `merged`.
3. The generated PR doc had no motivation, test plan or review notes.

## Testing Plan

1. `prompts_test.clj` and `planner_test.clj` pass: 36 tests, 221 assertions. Eleven
   deliberate breakages of the prompt each fail a test. One harmless rewording passes.
2. The planner's model planned the spec above with the old and the new prompt. The
   calls had the prompt, the spec and the Write tool, but not the repository:
   1. The old prompt gave 2, 3, 3 and 7 tasks in four tries.
   2. The new prompt gave one task in each of six tries.
3. `observe-own-prs.spec.edn`, whose parts pass verify separately, still gets two tasks
   with the new prompt, in both tries.

These are small samples of one model, `claude-opus-4-6`. The wording was tuned on the
first spec: three wordings in between still split it in some tries. The samples do not
show how other models or other specs behave.

## Deployment Plan

Merge normally. There is nothing to migrate. Runs already started keep the old prompt.

## Related Issues/PRs

1. [#3505](https://github.com/miniforge-ai/miniforge/pull/3505) has the change whose
   plan showed the fault.
2. [#3395](https://github.com/miniforge-ai/miniforge/pull/3395) also adds tests to
   `prompts_test.clj`, in other places.

## Checklist

- [x] The prompt says how a task is verified
- [x] Tests cover each part of the rule
- [x] The spec is in `work/done`
