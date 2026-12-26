<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# Pipeline Phases

Miniforge executes a sequential pipeline of phases. Each phase is driven by
an autonomous agent backed by an LLM, governed by policy gates.

## The Pipeline

```text
Explore ──> Plan ──> Implement ──> Verify ──> Review ──> Release ──> Observe
```

## Phase Details

### Explore

**Agent:** None (deterministic)
**Duration:** < 1 second

Scans the codebase and loads relevant files into context. No LLM call —
this is pure file I/O. Files are selected based on the spec's `:scope`
hint and the repo's structure.

The explore output is passed to all subsequent phases so agents don't
need to re-read the codebase.

### Plan

**Agent:** Planner
**Duration:** 1-3 minutes

Analyzes the spec and codebase to produce a task DAG (directed acyclic graph).
Each task has a description, type, dependencies, and acceptance criteria.

If the spec is already satisfied by existing code, the planner returns
`:already-satisfied` with evidence. The run still goes through implement,
verify and review, which check that claim.

For multi-task plans, tasks execute in parallel where dependencies allow.

### Implement

**Agent:** Implementer
**Duration:** 30 seconds - 5 minutes per task

Generates code based on the task description and codebase context. The agent
writes files directly to the execution environment.

**Inner loop:** After each generation pass, the code runs through validation
gates (syntax, lint, no-secrets). If a gate fails, the agent repairs and
retries automatically.

### Verify

**Agent:** None (gate execution)
**Duration:** 5-30 seconds

Runs the full verification suite: syntax checking, linting, secret detection,
and test execution. This is the final quality gate before review.

Verify runs `cargo test --workspace` in a repository with a `Cargo.toml`,
`npm test` in one with a `package.json`, and `bb test` in any other. A governed
run uses `bb test`. Set `:spec/test-command` in the spec to run something else,
such as `pytest` or `go test ./...`.

Exit 0 alone does not pass. The command's output must also show that at least
one test passed and none failed. The exception is a change-aware runner, such as
`bb test`, that reports nothing to test. Verify reads the summaries of:

1. clojure.test and Cargo.
2. pytest, except under `-qq`, which prints no summary.
3. Jest and Vitest.
4. `go test`. Without `-v` verify counts packages, not tests. It cannot tell
   when every test in one was skipped, or when `-list` or `-bench` ran none.
5. Maven Surefire and Failsafe, except under `mvn -q`.

For any other runner, have the test command also print the counts in Cargo's
form, and exit with the runner's own exit code:

```text
test result: ok. 12 passed; 0 failed
```

Join several commands with `&&`, not `;`, so that a failure in any of them
fails the run. Verify does not read every runner's failures from the output.

If verification fails and `:on-fail :implement` is configured, the pipeline
returns to the implement phase for another attempt.

### Review

**Agent:** Reviewer
**Duration:** 1-3 minutes

Self-reviews the diff against the original spec and constraints. The reviewer
checks for:

- Acceptance criteria satisfaction
- Constraint compliance
- Code quality and style
- Potential issues or risks

If the review finds issues and `:on-fail :implement` is configured, the
pipeline loops back for fixes.

### Release

**Agent:** Releaser
**Duration:** 30 seconds - 1 minute

Creates a git branch, commits all changes, pushes to the remote, and opens
a pull request. The PR includes:

- Title derived from the spec
- Body with implementation summary, file list, and test results
- A `docs/pull-requests/` documentation file

Requires a `GITHUB_TOKEN` for PR creation.

### Observe

**Agent:** None
**Duration:** A few seconds

Saves the PR to a watch list, then the run ends.

`mf pr monitor` picks up from that list. It polls your open PRs for new comments
and classifies them (change request, question, approval, noise). It does not act on them yet
([#2263](https://github.com/miniforge-ai/miniforge/pull/2263)), and it does not
merge ([#2750](https://github.com/miniforge-ai/miniforge/issues/2750)). Until
then, you handle the review comments and merge the PR.

## Gates

Gates are policy checks that run at phase boundaries:

| Gate | What It Checks |
|------|---------------|
| `syntax` | Code parses without errors |
| `lint` | No linting violations (clj-kondo) |
| `no-secrets` | No API keys, passwords, or tokens in code |
| `tests-pass` | All tests pass |
| `coverage` | Test coverage meets threshold |

## Workflow Types

| Workflow | Phases | Use Case |
|----------|--------|----------|
| **canonical-sdlc** | All phases | Features, refactors, bug fixes |
| **quick-fix** | implement, verify, done | Small, well-understood fixes |

A spec runs canonical-sdlc unless it names another workflow with
`:spec/workflow-type` (EDN) or `type:` (Markdown frontmatter).

## Failure and Retry

What happens next depends on the failure:

1. An error in the phase's own work can run the phase again, up to its
   `:iterations` limit.
2. A failed check sends the run to the phase named in `:on-fail`, with the
   errors. In Canonical SDLC, implement, verify and review all return to
   implement.
3. A failed check in a phase without `:on-fail` ends the run as failed.
4. Timeouts and other provider errors get a limited number of retries. Then
   the run fails. It follows `:on-fail` here only when that phase cannot lead
   back to the failed one.
5. A rate limit ends the run at once, unless it hits a task in the task DAG.
   A plan phase that succeeds with at least one task runs its tasks as a DAG.
   There a rate-limited task waits up to 30 minutes and runs again, or moves to
   another allowed backend. Otherwise it pauses the run with a checkpoint to
   resume later.

Two limits cover every phase, including phases you add yourself:

1. A run fails after three tries of the same phase in a row.
2. A run allows five redirects that can lead back to the failed phase, then
   fails. A redirect that cannot lead back is not limited. To make sure an undo
   phase always runs, end it with `:on-success :done`.

`mf events show <workflow-id>` lists what happened.

The implement → verify → review loop can iterate multiple times until all
gates pass or the limit is reached.

## Plans Split into Tasks

When the plan splits a spec into a DAG of tasks, each task runs the
pipeline's implement through release phases on its own branch. Each task can
also open its own pull request. After the DAG, the run goes on from the phase after
implement:

- First, the run merges the branches of the tasks no other task depends on.
  It copies the combined changes, uncommitted, into its own checkout, so the
  phases after it check the plan's work as a whole. The run fails if those
  branches conflict or the changes do not apply to the checkout. It also fails
  if they move a submodule's revision, which uncommitted changes cannot carry.
  A conflict is not resolved: the resolution would be in no task's pull
  request.
  A task that finished in an earlier attempt of a resumed run has no branch in
  this one. The tasks after it started without its work, so the checkout lacks
  it, and a run that otherwise passes completes with warnings. A task that ran
  without a worktree has no branch either, so it is left out of the merge.
- Once the tasks have opened pull requests, a pipeline entry with
  `:skip-after-dag? true` is skipped, because each task already did that
  phase's work. canonical-sdlc marks review and release this way. When the
  tasks opened none, those phases run for the run itself.
- canonical-sdlc marks verify `:skip-after-dag? :one-task`. It is skipped
  when the tasks opened pull requests and one task's branch holds all of
  their work. That is so when the plan had one task, or its tasks form a
  chain that ends in one. That task's verify already ran on the tree the
  run's verify would check. In every other case verify runs on the combined
  changes:
  1. Two or more of the tasks' branches had to be merged.
  2. A task's phase after implement changed files, so the task's verify may
     not have seen them.
  3. The run's checkout has uncommitted changes, or a commit that the task's
     branch lacks. A file git is told not to report changes of
     (`assume-unchanged` or `skip-worktree`) counts too.
  4. The run is governed, or another phase ran between the tasks and verify.
- Once the tasks have opened pull requests, a failed phase ends the run
  instead of taking its `:on-fail` redirect. Nothing the run does later
  changes what those pull requests hold.
