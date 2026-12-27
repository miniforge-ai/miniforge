<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): the planner and the reviewer see the acceptance criteria

**Branch:** `fix/agents-see-spec-criteria`
**Base:** `main`

## Overview

A spec's acceptance criteria now reach the planner, and each task's reach its reviewer.
Until now neither agent was given any, and only the implementer of a planned task saw
the ones the planner had written.

## Motivation

In a dogfood run on 2026-12-25 the spec asked for a new test. The planner wrote
"No new tests needed", the implementer wrote none, the reviewer approved, and the run
opened
[miniforge-ai/miniforge#3369](https://github.com/miniforge-ai/miniforge/pull/3369)
without it. Copilot found the gap.

The planner's task was built from the spec's title, description, intent and
constraints. The criteria were in the run's input under `:acceptance-criteria`, and
nothing read them. The reviewer's prompt says it receives "constraints and acceptance
criteria", but its task never had the criteria.

The planner also checks a claim that the work is already done against the criteria.
It read them from two keys its task never has, so the check always passed.

## Changes in Detail

1. `task-criteria/from-input` reads the criteria from a run's input: a planned task's
   own, else the spec's. The planner's, implementer's and reviewer's tasks all use it.
   The implementer of a run without planned tasks now sees the spec's criteria too.
2. The reviewer's prompt has an "Acceptance Criteria" section. An unmet criterion is a
   blocking issue. One that neither the code nor the test results can show is not a
   finding. If the missing work belongs outside the task's files, the issue names no
   file, because the reviewer's scope filter would otherwise set it aside. Both of the
   prompt's scope sections name this exception to "outside the scope is advisory".
3. The planner's prompt says to copy each criterion into the task that meets it, and
   that writing the test is what meets a criterion asking for a new one. The planner is
   shown every criterion as a string, a map as its printed text, because a plan's
   criteria must be strings.
4. The already-done check reads the criteria from the task. A claim whose evidence
   leaves out a function named in backticks in a criterion now fails the plan phase.
   Whole names are compared, without their namespace: evidence for `unwanted-fn` or a
   file `wanted-fn.clj` does not count for `wanted-fn`, and neither does a namespace
   or a folder of that name, as in `wanted-fn/other-fn`. Names that are
   namespace-qualified, end in `?` or contain `->` are now checked too. Three of the 81
   specs in `work/` that list criteria have a name this check looks for.
5. The cleaning and bullet text of criteria move from the implementer's prompt to
   `agent.acceptance-criteria`, which the reviewer's prompt and the check share. A
   criterion written as a map, which 16 of those specs have, is now shown whole; the
   implementer's prompt dropped it.

## Testing Plan

1. The agent and phase test namespaces this touches pass under babashka, with new
   tests for each agent's task, both prompts and the already-done check.
2. Twenty-five deliberate breakages each fail a test.
3. CI runs the suites on the JVM.
4. Not tested: whether the planner and the reviewer act on the new text. The next
   dogfood runs will show that.

## Deployment Plan

Merge normally. There is nothing to migrate.

## Related Issues/PRs

1. [miniforge-ai/miniforge#3369](https://github.com/miniforge-ai/miniforge/pull/3369),
   where the missing test was found and added.

## Checklist

- [x] Adversarial review of the diff
- [x] Rules review against `standards/miniforge`
- [x] Tests for every changed behavior
- [ ] CI green
- [ ] Copilot review answered
