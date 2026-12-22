<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(review): the reviewer sees the change against its base, and base code does not block

## Overview

The reviewer sees each changed file whole, with no diff, so it cannot tell
code the task wrote from code the base already had. This PR gives it that
diff and a rule for using it.

- The review task carries `:task/base-diff`: the diff, against the commit the
  task started from, of each changed file that commit already had.
- The review prompt shows it in a `## Changes from Base` section, before the
  code.
- The reviewer's Scope Boundary says that a finding on lines the diff leaves
  unchanged goes in `:review/out-of-scope-observations`, even in an in-scope
  file. The exception is a change that made it worse: one that added or
  edited those lines, added another copy of the problem, or added code that
  relies on them. Such a finding goes in `:review/issues`, and its
  description says what the change did.

## Motivation

In a dogfood run, a task added tests to an existing test file and was sent
back for code in that file that main already had, until it ran out of
redirects. The operator's call: a gate finding counts against a task only
when the task made it worse than main. The policy judge got that rule in its
own PR. This PR gives the reviewer the same rule. The lint gate follows
separately.

## Changes in Detail

| File | Change |
|------|--------|
| `phase-software-factory/task_base.clj` (new) | `worktree-path` and `base-refs`, moved out of `resolve-implement-artifact` unchanged, and `base-diff`: the diff of the changed files against the first base ref git can diff against. |
| `phase-software-factory/review_task.clj` | `resolve-implement-artifact` calls `task-base`; `build-review-task` adds `:task/base-diff` when there is one. |
| `agent/reviewer/prompts.clj` | `build-review-prompt` renders `has_base_diff` and `base_diff`. |
| `agent/resources/prompts/reviewer.edn` | The `## Changes from Base` section in the user template, and the base-code rule in the Scope Boundary. |
| `agent/reviewer.clj` | The shed prompt leaves out `:task/base-diff`. |

The diff runs `git diff --diff-filter=M` against the base ref, so it covers
only files the base already had. A file the change created is all the
change's, and the prompt already shows it whole. Paths are matched literally
(`--literal-pathspecs`), so a path such as `src/[id].clj` does not also match
`src/i.clj`. A base ref that starts with `-` is never passed to git.

The base refs are the ones review already used to collect the worktree's
files: the task's base commit, then `origin/<base-branch>`, then the base
branch. When the base commit is missing and the branch has moved on, the diff
also shows the branch's later changes as changes to those files. The
reviewer then treats more lines as the change's, which matches what it did
before this PR.

When the full prompt would overflow the model's window, the reviewer already
sheds file bodies to a manifest. The diff grows with the change in the same
way, so the shed prompt leaves it out, and that review applies its rules
without it, as before. Keeping the diff there could turn a shed review into
one that bails for being over the window.

Two limits follow from the two-step budget ladder (full prompt, then shed
prompt). A change too large for the full prompt gets no base-code rule,
since its shed prompt has no diff. And a change whose full prompt fits
without the diff but not with it now sheds its file bodies. The diff, three
lines of context per change, is usually much smaller than the whole files it
describes, so this needs a change close to the window already.

With no worktree, no usable base ref, or no modified file the base had, the
task has no `:task/base-diff`, and the prompt has no section.

## Testing Plan

- `task_base_test`: against a real repo, `base-diff` returns the modified
  file's diff and leaves out a created file and a file not asked for. A path
  with glob characters returns that file alone. A base commit git cannot find
  falls back to the base branch. A change to created files only, no usable
  ref, or no worktree gives nil. `build-review-task` carries the diff.
- `reviewer/prompts_test`: the section renders the diff in a `diff` fence
  before `## Code to Review`, and is absent for no diff or a blank one. The
  system prompt names the section.
- `reviewer_test`: the full prompt carries the diff, and the shed prompt
  does not.
- Mutations: dropping `--diff-filter=M` fails two `task_base_test`
  assertions, dropping `--literal-pathspecs` fails the glob case, and keeping
  the diff in the shed prompt fails the `reviewer_test` case.

## Deployment Plan

No configuration or migration. The next review that runs in a worktree with a
base ref gets the section.

## Related Issues/PRs

- The policy judge counts a finding only when the change touched the code it
  quotes (the previous PR in this series).
- Follow-up: the lint gate, for the same rule.

## Checklist

- [x] Tests for the new namespace, the prompt section and the shed path
- [x] clj-kondo and stratum lint clean on changed files
- [x] Each commit within the commit budget
