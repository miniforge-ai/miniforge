<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a failed DAG run's summary lists its finished tasks' pull requests

## Overview

A run whose DAG fails or is stopped now lists, in its CLI summary, the pull requests its finished tasks opened. The
workflow already keeps those pull requests in the failed run's context and checkpoint; only the summary was missing
them. This PR changes only the CLI.

## Motivation

A DAG with one failed task can have other tasks that finished and opened pull requests.

1. `dag-finalize/finalize-dag` puts them on the DAG result's `:pr-infos`, whether or not the DAG succeeded.
2. `execution-dag/apply-dag-failure` stores that result as `:execution/dag-result`, which is in
   `persisted-execution-keys`, so the run's checkpoint holds it.
3. The CLI summary (`display-summary-lines/pr-lines`) reads `display-result-facts/extract-pr-urls`, which read only
   `:execution/dag-pr-infos` and `:workflow/pr-info`. `apply-dag-success` sets `:execution/dag-pr-infos`;
   `apply-dag-failure` does not. So a failed run's summary listed no pull request, although some were open.

The PRs are not copied into `:execution/dag-pr-infos` on a failed DAG because that key tells later phases the tasks
delivered their work. `mf resume` of a failed run restores the run's checkpoint (`context/restore-context`), and the
resumed pipeline starts after plan, so the DAG does not run again. With the key restored, canonical-sdlc's review
and release phases (`:skip-after-dag? true`) would be skipped, a verify-to-implement redirect would end the run
(`redirected-after-delivery?`), and the resumed run's own implement work would never be reviewed or released.

## Changes in Detail

1. `bases/cli/.../workflow_runner/display_result_facts.clj`, `workflow-pr-infos`: when the run's own
   `:execution/status` is `:failed` or `:cancelled`, it also reads `[:execution/dag-result :pr-infos]`.
   1. A resumed run that restored the earlier attempt's failed DAG result and then completed lists none of those
      pull requests.
   2. A run that failed after its DAG succeeded has the same pull requests in `:execution/dag-pr-infos`;
      `extract-pr-urls` already keeps each URL once (`distinct`), so it lists them once.
   3. The `extract-pr-urls` docstring names the new source.

No workflow code changes. The run's events, its checkpoint and its resume behave as before.

## Testing Plan

1. JVM, `bases/cli`, new `display_result_facts_test`:
   1. `test-a-failed-or-cancelled-dag-run-lists-its-finished-tasks-pull-requests`: a `:failed` and a `:cancelled` run
      whose DAG failed after two tasks opened PRs list both URLs.
   2. `test-a-completed-run-lists-no-pull-request-from-a-restored-failed-dag`: a `:completed` run carrying a failed
      DAG result lists none.
   3. `test-a-failed-run-after-a-successful-dag-lists-each-pull-request-once`.
2. The summary's other tests: `display_test`, `display_output_test` and `cancelled_result_test`.
3. Mutants on `workflow-pr-infos`:
   1. F1: the status check always true.
   2. F2: only `:failed`, not `:cancelled`.
   3. F3: the DAG result's PRs never read.
4. stratum-lint check, then `--fix` on a copy. clj-kondo.

### Results

1. `display_result_facts_test`, `display_test`, `display_output_test` and `cancelled_result_test`: 86 tests, 213
   assertions, no failure. The three new tests take under 2 ms each, warm.
2. Mutants, run against `display_result_facts_test` (3 tests), and each fails tests: F1, 1 failure; F2, 1 failure;
   F3, 2 failures.
3. stratum-lint check, then `--fix` on a copy: no finding, and `--fix` changes nothing. clj-kondo: no error or
   warning.

## Deployment Plan

No configuration change. A failed or stopped DAG run's summary lists the pull requests its finished tasks opened.

## Related Issues/PRs

1. Found while answering Copilot on #3366, which keeps a failed task's own pull request on its `:task-failures`
   entry. That PR stays out of `:pr-infos`, so this change does not list it.

## Checklist

- [x] A failed or stopped DAG run's summary lists its finished tasks' pull requests
- [x] A completed run does not list them from a restored failed DAG result
- [x] No workflow, event or checkpoint change
- [ ] Every Copilot finding fixed or answered
