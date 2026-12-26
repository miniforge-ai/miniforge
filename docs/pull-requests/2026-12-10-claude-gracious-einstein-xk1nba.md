<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(reviewer): judge every file a task changes, not only its planned files

## Overview

The reviewer's scope is now the task's declared scope plus each file the task changed outside it.
A blocking finding in a file the task wrote blocks the verdict, whether or not the plan named that file.
A finding in a file the task did not change, outside the declared scope, stays an advisory observation.

## Motivation

Linux dogfood run 32, spec `knowledge-mcp-query`: task C's only planned file was
`components/agent/src/ai/miniforge/agent/artifact_session/cli_config.clj`.
Its second implement round moved the `mcp-tools` vector into
`components/agent/resources/config/agent/tool-policy.edn` and `components/agent/src/ai/miniforge/agent/tool_policy.clj`.
It added `lookup_policy` to `:mcp-tools` but not to `:common`, so the PreToolUse hook would refuse
`mcp__context__lookup_policy` on every call. The reviewer listed that defect as a `:blocking` out-of-scope observation
and approved.

Mechanism on `main`:

- `reviewer.scope/effective-review-scope` resolved a DAG task's scope to `:task/files-in-scope`, the plan's files only.
  The prompt's Scope section listed only those files, and `partition-issues-by-scope` moved every finding on any
  other file to `:review/out-of-scope-observations`, which the verdict ignores.
- The curator's `:code/scope-deviations` cannot catch it either: the implement phase passes it
  `[:execution/input :intent :scope]`, and a DAG task's input (`dag-sub-workflow/task-sub-input`) has no `:intent`.
- Nothing downstream reads `:review/out-of-scope-observations`.

The scope-bound verdict (#1037, #1039) uses the declared scope as a stand-in for the files the task touched.
When the implementer writes beyond its declared files, that stand-in fails open.

## Changes in Detail

1. `agent/reviewer/scope.clj`:
   - New `declared-scope`: the existing strict-priority resolution (`:task/scope`, then `:task/files-in-scope`, then
     the intent's `:scope`), extracted unchanged.
   - New `artifact-paths` and `changed-outside`: the paths the artifact under review records as changed
     (`:code/files` paths and `:code/file-paths`), cleaned, minus those the declared scope covers. The artifact is
     resolved with the reviewer's own `artifact/extract-artifact-and-id` (`:task/artifact`, then `:artifact`, then the
     input), so the scope covers the same artifact the gates check.
   - `effective-review-scope` returns the declared scope followed by those paths. It still raises when no level
     declares a scope; changed files alone do not stand in for one.
   - Both callers follow: the prompt's Scope section lists the added files, and the post-LLM partition keeps findings
     on them in `:review/issues`.
2. `agent/resources/prompts/reviewer.edn` (1.3.1 → 1.3.2): the Scope Boundary section says the Scope section also
   lists the files the implementer changed outside its paths.
3. `repo-index` message catalog, `:prompt/task-files-intro`: the implementer is told that review judges its paths and
   every other file it changes, and records findings on unchanged files outside its paths as observations.

### Options considered

- (a) Judge the declared scope plus the task's changed files. Chosen.
- (b) Have the curator compute deviations from `:files-in-scope`, so `implementation-handoff-gate` denies any write
  outside a DAG task's planned files. Not chosen: a task that legitimately adds a messages-catalog key or a `deps.edn`
  entry outside its planned files would be denied without review.
- (c) Surface blocking out-of-scope observations, for example in the PR body. Left for a follow-up PR in the release
  stratum. After this change those observations concern only files the task did not change.

### Curator and reviewer agreement

Both match paths with `scope-paths/in-scope?` (#2674): an entry covers that exact file or any file under it as a
directory. For one declared scope and one set of writes, the paths the reviewer adds are exactly the curator's
`:code/scope-deviations`; a test pins this. The curator still takes only the spec's `:intent :scope`, so it denies
writes outside a spec's scope and computes no deviations for DAG tasks. Giving it a DAG task's planned files is
option (b).

### Behavior change

In a non-DAG run, a write outside the spec's scope is already denied by `implementation-handoff-gate`; the reviewer now
also judges it. In a DAG task, a write outside the planned files is judged the same way as a planned file, including
pre-existing violations in it. Repair feedback is still `:review/issues` only, so observations do not steer the
implementer into adjacent files.

## Testing Plan

- `reviewer_test/test-reviewer-judges-dag-task-writes-outside-planned-files`: a DAG review mirroring run 32. A
  blocking finding on the unplanned `tool-policy.edn` write stays in `:review/issues` and `:review/blocking-issues`;
  one on an untouched file stays an observation; the prompt's Scope section lists the unplanned write.
- `reviewer/scope_test`: the scope adds changed paths in artifact order, adds nothing the declared scope covers, reads
  paths-only artifacts and artifacts under `:artifact` or passed as the input, dedupes and trims, and still raises with
  no declared scope.
  `review-adds-exactly-the-curator-scope-deviations-test` pins agreement with the curator, including a sibling file
  that shares a directory's name prefix.
- On `main` the new assertions fail (10 failures); on this branch the reviewer, scope, prompts, curator and
  implementer task-section tests pass: 75 tests, 358 assertions.

## Deployment Plan

Merge after the four merge gates pass. The next DAG dogfood run shows whether reviews of unplanned writes block where
they should, without new review churn.

## Related Issues/PRs

- #1037, #1039: scope-bound verdict this narrows.
- #2674: shared curator/reviewer path matching.
- Follow-up: option (c). Separately, a reviewer reply of `:approved` with a `:blocking` issue still approves, because
  the phase reads the decision, not the issues. Fixed later; see
  `2026-12-26-claude-gracious-einstein-xk1nba-approval-blocker.md`.

## Checklist

- [x] Regression test reproduces run 32 and fails on `main`
- [x] Curator and reviewer share path matching and the meaning of a deviation
- [x] Prompt and implementer catalog text match the new scope
- [ ] Four merge gates on the current head
