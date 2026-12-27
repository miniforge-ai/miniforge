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
  description says what the change did. So does a finding on lines the
  task's description or acceptance criteria ask to change: leaving them as
  they were is the finding.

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
| `gate/git_change.clj` | `base-diff`: the checkout's diff of the given paths against the base the gates measure from, for files that base already had. |
| `gate/interface.clj` | `change-diff` exposes it. |
| `phase-software-factory/deps.edn` | Depends on `gate`, which it already reached through `workflow`. |
| `phase-software-factory/task_base.clj` (new) | `worktree-path` and `base-refs`, moved out of `resolve-implement-artifact` unchanged, and `base-diff`, which calls `gate/change-diff` with the implement phase's recorded base refs and a git environment without the repository variables. |
| `phase-software-factory/review_task.clj` | `resolve-implement-artifact` calls `task-base`; `build-review-task` adds `:task/base-diff` when there is one. |
| `agent/reviewer/prompts.clj` | `build-review-prompt` renders `has_base_diff` and `base_diff`. |
| `agent/resources/prompts/reviewer.edn` | The `## Changes from Base` section in the user template, and the base-code rule in the Scope Boundary. |
| `agent/reviewer.clj` | The shed prompt leaves out `:task/base-diff`. |

The diff runs `git diff --diff-filter=M` against the base, so it covers
only files the base already had. A file the change created is all the
change's, and the prompt already shows it whole.

It is read the way the gates read the change, through `git-change`:

- The base is the first of the gates' candidates that resolves: the
  artifact's `:code/base-refs`, then the refs the implement phase recorded
  (`:execution/task-base-refs`, or `:code/base-refs` on an implement
  result), then the environment's base commit. A resumed run's environment
  base can be its restored checkpoint, so the recorded refs come first, and
  a recorded `A...B` range resolves to its merge base.
- A governed run's git runs in the capsule through the executor, since the
  capsule holds the implementation and the host worktree may not.
- A host git runs with `release-executor/local-git-env`, this process's
  environment without the variables (`GIT_DIR`, `GIT_WORK_TREE`,
  `GIT_INDEX_FILE` and the others git lists) that a git hook exports and
  that would point git at another repository.
- `git-argv`'s defaults apply: literal pathspecs, so `src/[id].clj` does not
  also match `src/i.clj`; no hooks, fsmonitor, external diff or textconv.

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
  with glob characters returns that file alone. A recorded ref git cannot
  find falls back to the next. A change to created files only, no usable
  ref, or no worktree gives nil. `build-review-task` carries the diff.
- `task_base_test`, the three review findings:
  - a resumed run whose environment base is its checkpoint diffs from the
    recorded base, so the task's earlier edits stay in the diff;
  - a governed run whose host worktree holds no change gets the capsule's
    diff;
  - inside a git hook's environment for another repository, the diff is the
    worktree's, while a git that inherits those variables finds nothing.
- `reviewer/prompts_test`: the section renders the diff in a `diff` fence
  before `## Code to Review`, and is absent for no diff or a blank one. The
  system prompt names the section and keeps a finding the task's
  requirements ask to fix.
- `reviewer_test`: the full prompt carries the diff, and the shed prompt
  does not.
- Mutations, each failing a test: dropping `--diff-filter=M`; dropping the
  recorded refs; dropping `local-git-env`; running the diff on the host in
  a governed run; keeping the diff in the shed prompt.
- `task_base_test` builds real git repos, like the gate's `git_change_test`
  and the release git-env tests beside it, so it sits with the component's
  other git tests rather than under `projects/` (dewey 310 places tests
  over 100 ms there).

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
