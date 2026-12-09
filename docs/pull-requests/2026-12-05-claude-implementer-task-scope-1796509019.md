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
phase passes the files to the reviewer, which records its findings on files
outside them as out-of-scope observations, not as review issues; the files
do not limit the automated checks. The implement phase passed neither to
the implementer. An implementer could
therefore put the work at a path the plan did not name, and review then
blocked it for the missing planned file.

The implement phase now copies both onto the implementer's task, and the
implementer prompt shows them after the task description, as a list of the
task's paths and a list of its acceptance criteria.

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
   input has a non-empty collection under `:files-in-scope`, or a
   non-empty collection or string under `:task/acceptance-criteria`, the
   task carries it, as given, as `:task/files-in-scope` or
   `:task/acceptance-criteria`. A scalar a hand-written plan may hold
   (a keyword, a number) is not passed on: `seq` throws on it, and before
   this change the implement phase never read these keys. `review.clj`
   reads the files from the same input key.
2. `agent/implementer/prompt.clj`:
   1. New Layer 0 `format-list-section`: a heading and an intro from the
      catalog, then one bullet per item, rendered by the item function it
      is given. `criterion-text` indents a criterion's later lines under
      its bullet, so a multi-line criterion stays one bullet. `path-text`
      renders every path as an EDN string literal: `pr-str` escapes quotes
      and backslashes, so two different paths never render alike, and LF
      and CR, the only Markdown line endings, so each path stays on its
      bullet's line. A character it does not escape, such as a Unicode
      line separator, prints as it is, inside the quotes.
   2. New Layer 0 `task-paths`: the paths review scopes to, cleaned the
      same way (`reviewer.scope/effective-review-scope`): non-string and
      blank entries dropped, each trimmed, each once. It does not call the
      reviewer's private `clean-scope-paths`: exposing it edits
      `reviewer/scope.clj`, whose stratum autofix then reports SL003 (four
      layers) and blocks the commit. A test holds the two to the same
      result instead. New Layer 0
      `criteria-items`: a lone-string criterion (a hand-written `:plan/id`
      plan can give one; `plan-executor` wraps it only for `:dag-id`
      input) is one item; each criterion is trimmed, so a leading or
      trailing newline renders no empty bullet or blank line; non-string
      and blank entries are dropped. Both
      return nil when nothing remains, or when given a scalar, and the
      section is then omitted.
   3. `task->text` renders the files, then the criteria, after the
      description and before the plan, with whatever other sections the
      task has. A task with no other section keeps the whole-map fallback
      (`pr-str`), which carries its other keys as well. A task with a plan
      or retry feedback but no description gets the two sections; the
      fallback does not render for it. Neither is added to `task-sections`,
      which lists the evidence sections the prompt-sections log reports;
      the plan and intent are not listed there either.
3. `repo-index` message catalog (which holds the implementer prompt's
   section text): headers and intros for the two sections. The paths intro
   calls them the task's paths, a directory covering the files under it
   (`reviewer.scope/entry-matches-file?`), and says that when the workflow
   reviews the task the reviewer records its findings on files outside them
   as out-of-scope observations, not as review issues
   (`reviewer.scope/partition-issues-by-scope`), and that the paths do not
   limit the automated checks, which no gate scopes to them (not every
   workflow reviews: `mf run` on a `:plan/id` or `:dag-id` file runs
   implement and verify only, `plan-executor/build-execution-workflow`);
   each path is an EDN string, and the path it denotes is used exactly
   unless the task description or criteria ask for another name;
   the task description and criteria say whether to create, edit, delete
   or rename each file.
4. Tests:
   1. `implementer_task_sections_test.clj`: both sections render as
      bullets, in order, between the description and the plan; a
      multi-line criterion stays one bullet; a path with a line break and
      a path spelling that break's escape render as two different one-line
      bullets, each reading back as its own path; padded, blank, nil and
      repeated paths list exactly the paths `effective-review-scope`
      returns for the same input; a lone-string criterion is one bullet;
      a criterion wrapped in newlines renders trimmed, with no empty
      bullet;
      with nil or empty files and criteria, only blank entries, or
      scalars, neither renders and `task-sections` claims neither; with
      paths and criteria but no description or other section, the text
      is the task's `pr-str`; with a plan or review feedback but no
      description, both render before that section.
   2. `implement_test.clj`: a DAG sub-workflow input's files and criteria
      reach the task and the rendered prompt; with neither, or empty ones,
      the task has neither key; nor with a hand-written plan's scalars,
      and the phase does not throw. A spec run's scope, which the CLI runner
      nests under `:context`, does not become task paths. A lone-string
      criterion renders as one criterion.

### Scope

The reviewer still does not see acceptance criteria. The file list is what
the reviewer scoped its findings to, and blocked on, in this case. Showing the reviewer the
criteria is a separate change.

`mf run` on a `:dag-id` file normalizes each task with
`plan-executor/normalize-dag-task`, which keeps the id, dependencies,
description, acceptance criteria and type, and drops
`:task/exclusive-files`. Those tasks get the acceptance-criteria section
but no paths section. Keeping the files there would also change how the
DAG loop batches the run's tasks (`dag-loop/select-non-conflicting-batch`
keeps tasks whose exclusive files overlap out of one batch), so it is a
separate change. Plan-format files (`:plan/id`) and planner-produced plans
keep the field.

`review.clj` applies `seq` and `vec` to `:files-in-scope` the same way
the implement phase did; that predates this change and is left as is.

The implement phase still resolves its context pack and existing-file
contents from `[:context :files-in-scope]` and the intent's scope, not from
the DAG task's files. Loading a task's own files into the prompt changes
prompt size and is not needed to name the paths.

### Layering

One behavior across two components, as in miniforge-ai/miniforge#2639: the
phase supplies the data and the agent renders it. The prompt change alone
would render nothing in production.

## Testing Plan

1. Against main's sources (4fba71ba8), the two namespaces give 14
   failures and 2 errors (67 tests, 243 assertions). In
   `implementer-task-sections-test`, the files-and-criteria case, the
   multi-line criterion case (LF, CRLF and bare CR), the two lookalike
   paths case, the criteria-without-paths case and the trimmed-criterion
   case fail, and the path-cleanup case throws outside an assertion, which
   ends that test before its later cases run. In `implement-test`, the DAG-input case and
   the lone-string criterion case fail; the case with neither key, empty
   ones or scalars and the `:context` case pass, since they guard behavior
   main already has.
2. With the change, `implementer-task-sections-test`, `implement-test`,
   `implementer-test`, `implementer-gate-evidence-test` and
   `reviewer.scope-test`: 101 tests, 462 assertions, 0 failures.
3. `stratum-lint --fix` leaves all four changed Clojure files unchanged and
   the plain pass reports nothing; clj-kondo reports no errors or warnings.

## Deployment Plan

No migration. Implementer prompts for DAG tasks gain the two sections
(for `mf run` on a `:dag-id` file, the criteria section only; see Scope).
A spec run's own implement phase, outside a DAG task, gets neither
section: the CLI runner puts a spec's scope under
`:context :files-in-scope`, which this change does not read, and
sets no top-level `:files-in-scope` or `:task/acceptance-criteria`. Only
`dag-sub-workflow/task-sub-input` sets the top-level keys. An input written
by hand with a top-level `:files-in-scope` also gets the paths section;
review already scopes to that key for such an input, so the section's text
holds there too.

## Related Issues/PRs

Found by the Linux dogfood loop (`n05-http-api-decision` run, task A).
Precedent for threading task context from the implement phase into the
implementer prompt: miniforge-ai/miniforge#2639.

## Checklist

- [x] Regression tests fail on the previous code
- [x] Adversarial review and pinned-standards check
