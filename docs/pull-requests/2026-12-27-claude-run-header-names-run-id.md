<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a spec run's header names its workflow id

## Overview

A spec-driven run printed `Workflow: adhoc-<hash of the spec>` in its header. Only the header used that name. The id
the run registers for operator control, the one `workflow cancel <id>` takes, appeared nowhere in the run's output. The
header now prints that id.

Base branch: `main`.

## Motivation

- `workflow cancel <id>` queues a request that the operator consumer applies only to a registered live run. For any
  other id, the command waits 10 seconds and reports that the outcome is unknown.
- A spec run registers one id, from `setup/governed-workflow-id`. When the run executes a DAG, each task runs as a
  sub-workflow with its own id. Those ids appear in the run's checkpoint messages, but they are never registered for
  control.
- An operator who copied an id from the run's output could therefore only get a DAG task's id, and the cancel never
  applied. Two cancels of a running canonical-spec run failed this way on a Linux host. Each named a DAG task's id.
- The consumer itself works. Against a copy of that host's operator events, a stand-in runner registered under the same
  task id was cancelled in about a second.
- With this change, the header line gives the operator the id that `workflow cancel` takes.

## Changes in Detail

| File | Change |
|------|--------|
| `bases/cli/src/ai/miniforge/cli/workflow_runner.clj` | `run-workflow-from-spec!` passes `(str workflow-id)` to `display/print-workflow-header`, in place of `(keyword (str "adhoc-" (hash spec)))`. It is the id the run gave `control/register-workflow-control!`. |
| `bases/cli/test/ai/miniforge/cli/workflow_runner/run_header_test.clj` | New. Runs one spec through `spec-run-harness/run-spec!` without `:quiet`, and checks that the header received the registered id. |

- `print-workflow-header` calls `name` on its id, and `name` of a string returns the string, so the display code is
  unchanged. The named-workflow path, `run-workflow!`, still passes its workflow type keyword.
- The header's `Version:` line still reads `adhoc` for a spec run.
- The spec hash is no longer printed, and nothing read it. The other `adhoc-` strings in the repository are comments
  that name earlier runs, and one release-executor test fixture.

## Testing Plan

- With the fix, `run-header-test` runs 1 test with 3 assertions and no failures.
- With the new test and main's `workflow_runner.clj`, the test fails. The header received `:adhoc--815763705` in place
  of the registered UUID.
- clj-kondo reports no errors or warnings on either file, and stratum-lint leaves both files unchanged.
- The pre-commit hook passed for the commit.

## Deployment Plan

None.

## Related Issues/PRs

Left out of this PR, for a later decision:

- A cancel given a DAG task's id is not routed to the run that owns the task.
- `workflow cancel` does not say when the id it was given names a DAG task rather than a run.

## Checklist

- [x] The new test fails without the fix and passes with it
- [x] `bb pre-commit` passes (no `--no-verify`)
- [ ] CI green
- [ ] Copilot review addressed
