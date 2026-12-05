<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(implement): show the implementer a DAG task's files and acceptance criteria

## Overview

A DAG task's sub-workflow input carries the plan task's files, under
`:files-in-scope`, and its acceptance criteria, under
`:task/acceptance-criteria` (`dag-sub-workflow/task-sub-input`). The review
phase passes the files to the reviewer, and review is scoped to them. The
implement phase passed neither to the implementer. An implementer could
therefore put the work at a path the plan did not name, and review then
blocked it for the missing planned file.

The implement phase now copies both onto the implementer's task, and the
implementer prompt shows them after the task description, as a list of the
files the task owns and a list of its acceptance criteria.

## Motivation

In the Linux dogfood loop's run of `n05-http-api-decision`, the plan gave
task A one file, `docs/architecture/adr-n5-http-rest-sse-vs-websocket.md`,
and the acceptance criterion "ADR file exists at
docs/architecture/adr-n5-http-rest-sse-vs-websocket.md". The task
description did not name the file. The implementer wrote the ADR to
`docs/architecture/adr-n5-api-protocol.md`. Verify passed, and review
requested changes on one blocking issue: the file was not at the planned
path. The task spent a review round, an implement round and a second verify
round (about 15 minutes) on a rename.

## Changes in Detail

1. `phase_software_factory/implement.clj`, `build-implement-task`: when the
   input has a non-empty `:files-in-scope` or `:task/acceptance-criteria`,
   the task carries it as `:task/files-in-scope` or
   `:task/acceptance-criteria`. `review.clj` reads the files from the same
   input key.
2. `agent/implementer/prompt.clj`:
   1. New Layer 0 `format-list-section`: a heading and an intro from the
      catalog, then one bullet per item.
   2. `task->text` renders the files, then the criteria, after the
      description and before the plan. Neither is added to `task-sections`,
      which lists the evidence sections the prompt-sections log reports;
      the plan and intent are not listed there either.
3. `repo-index` message catalog (which holds the implementer prompt's
   section text): headers and intros for the two sections.
4. Tests:
   1. `implementer_task_sections_test.clj`: both sections render as
      bullets, in order, between the description and the plan; with nil or
      empty files and criteria, neither renders and `task-sections` claims
      neither.
   2. `implement_test.clj`: a DAG sub-workflow input's files and criteria
      reach the task and the rendered prompt; with neither, or empty ones,
      the task has neither key.

### Scope

The reviewer still does not see acceptance criteria. The file list is what
review scoped to and blocked on in this case. Showing the reviewer the
criteria is a separate change.

The implement phase still resolves its context pack and existing-file
contents from `[:context :files-in-scope]` and the intent's scope, not from
the DAG task's files. Loading a task's own files into the prompt changes
prompt size and is not needed to name the paths.

### Layering

One behavior across two components, as in miniforge-ai/miniforge#2639: the
phase supplies the data and the agent renders it. The prompt change alone
would render nothing in production.

## Testing Plan

1. Against main's sources, the new tests fail: 5 failures and 1 error
   across the two namespaces.
2. With the change, `implementer-task-sections-test`, `implement-test`,
   `implementer-test` and `implementer-gate-evidence-test`: 96 tests, 409
   assertions, 0 failures.
3. `stratum-lint --fix` leaves all four changed Clojure files unchanged and
   the plain pass reports nothing; clj-kondo reports no errors or warnings.

## Deployment Plan

No migration. Implementer prompts for DAG tasks gain the two sections.
Prompts for non-DAG runs are unchanged: their input has neither key.

## Related Issues/PRs

Found by the Linux dogfood loop (`n05-http-api-decision` run, task A).
Precedent for threading task context from the implement phase into the
implementer prompt: miniforge-ai/miniforge#2639.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
