<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(phase-software-factory): a DAG task's implementer is shown its files' contents

## Overview

This changes behaviour, in local and governed mode. A DAG task's implementer is now shown the contents of the files
its plan task names. Before, it was shown their paths and no contents.

## Motivation

`dag-sub-workflow/task-sub-input` builds a DAG task's input. It puts the task's files at the input's top level,
`:files-in-scope`: the plan task's `:task/exclusive-files`, or the spec's `:intent :scope` when the task names none.
It carries no `:context` and no `:intent`.

`implement-context/resolve-files-in-scope` chooses the files whose contents implement loads. It read
`[:context :files-in-scope]`, where the CLI runner puts a spec run's reference files, and then `[:intent :scope]`.
For a DAG task both are absent, so it gave nil. The context pack was built with no files, and neither file loader,
host or capsule, had anything to read. `build-implement-task` still put the paths in the prompt as
`:task/files-in-scope`, read separately from the input's top level. So the implementer saw which files to change but
not what they held.

Copilot found this in its review of #3365, which reads a governed task's files from its capsule.

## Changes in Detail

1. `implement_context.clj`: `resolve-files-in-scope` reads the input's own `:files-in-scope` between the two it read
   before. `[:context :files-in-scope]` still comes first, and `[:intent :scope]` last. The task's files count only
   as a non-empty collection, which is how `build-implement-task` reads them for the prompt. A hand-written plan's
   scalar, such as `:all`, is not a list of paths, and `seq` would throw on a keyword.

What changes for a run:

1. A DAG task, local or governed: its context pack is built with its files, or in governed mode its capsule reads
   them, and the implementer is shown their contents.
2. A run that is not a DAG task and has a top-level `:files-in-scope` with an `:intent :scope`: its own files are
   loaded rather than the intent's scope. A spec run's `:context` files still win.
3. Nothing else changes. The prompt's list of task paths is read as before.

## Testing Plan

1. JVM, `components/phase-software-factory`, `implement_test`: new `test-a-dag-task-s-files-are-the-files-loaded`,
   over the namespace's existing `dag-task-input` fixture.
   1. A DAG task's input gives its files.
   2. With a spec run's `:context` files as well, those win, as before.
   3. With an intent scope as well, the task's files win.
   4. With no task files, empty ones, `:all` or a string, the intent scope.
2. JVM, `projects/miniforge`, new `dag_task_scope_integration_test`. The input comes from the producer,
   `dag-sub-workflow/task-sub-input`, so the test needs both components. Its local case builds a real git repository,
   so it sits with the project's tests.
   1. Local: a host repository holding the task's file. The input has the file at its top level and no `:context`,
      and `build-implement-task` shows its contents.
   2. Governed, with a host directory that is not a repository and a capsule exec that runs each command with
      `sh -c` in a temporary capsule checkout and answers an ok result, as `dag-executor/execute!` does: the file
      is read there through #3394's capsule reader and shown.
      The run is marked governed (`:execution/mode`), which `capsule-checkout/capsule-target` requires.
3. Mutants, each run against both namespaces:
   1. The task's files not read.
   2. The task's files read before the `:context` files.
   3. Empty task files counted.
4. With `implement_retry_test`, `review_repair_loop_test`, `explore_test`, `review_input_refusal_test`,
   `implement_retry_integration_test`, `lint_redirect_integration_test`, `capsule_checkout_test`,
   `capsule_checkout_shell_integration_test` and `dag_orchestrator_test`.
5. `poly check` on the tree merged with main.
6. stratum-lint check, then `--fix` on a copy. clj-kondo.

### Results

On the tree merged with main a39c488609:

1. The two namespaces: 66 tests, 256 assertions, 0 failures, 0 errors.
2. With the nine other namespaces: 164 tests, 634 assertions, 0 failures, 0 errors.
3. Warm timing, second run: the new component test 0.1 ms; the integration tests
   156.9 ms (governed) and 209.1 ms (local).
4. Mutants, against the 66 tests: task files not read, 5 failures; read before `:context`, 1
   failures; empty task files counted, 1 failures.
5. `poly check`: no error.
6. stratum-lint clean on the changed files. clj-kondo clean.

## Deployment Plan

No configuration change. A DAG task's implementer prompt now carries its files' contents, within the limits the
context pack and the file loaders already apply.

## Related Issues/PRs

1. #3365 reads a governed task's files from its capsule when its host worktree is stale. Its tests take this input
   shape after this PR merges.
2. #3394 (merged) puts limits and a workspace check on the capsule's file reads. This PR merged main after it and ran
   its tests and `poly check` again on the merged tree.

## Checklist

- [x] A DAG task's files are loaded from the input's top level
- [x] A spec run's `:context` files still come first
- [x] A hand-written plan's scalar is not read as paths
- [x] The integration test uses the producer's input
- [ ] Every Copilot finding fixed or answered
