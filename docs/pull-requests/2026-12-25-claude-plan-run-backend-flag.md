<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a plan run uses the --backend flag

## Overview

`miniforge run` takes `--backend` (or `-b`) to pick the LLM backend.
A spec run honours it. A plan or DAG file did not: `run-cmd` hands
those files to `plan-executor/execute-plan`, which made its LLM client
with `(context/create-llm-client workflow nil quiet)`. That arity passes
no backend override, so the tasks ran on config.edn's backend whatever
the flag said.

`execute-plan` now passes `(:backend opts)` as the override, the same
argument a spec run gives `create-llm-client`.

## Motivation

`bb miniforge run plan.edn --backend claude` ran the plan on
config.edn's backend, with no message saying the flag was ignored. A
plan run meant for one backend went to another.

## Changes in Detail

| File | Change |
|------|--------|
| `bases/cli/src/ai/miniforge/cli/main/commands/plan_executor.clj` | `execute-plan` passes `(:backend opts)` to `create-llm-client`. The docstring says what `:backend` in `opts` does. |
| `bases/cli/test/ai/miniforge/cli/main/commands/plan_executor_pipeline_test.clj` | `execute-stubbed-plan` takes an optional stand-in for `create-llm-client`. A new test checks which backend the plan's client is made for, with and without the flag. |

The plan workflow sets no `:llm-backend` and the plan path passes no
spec, so without the flag the override is nil and `create-llm-client`
falls back to config.edn as before.

## Testing Plan

- `plan-executor-pipeline-test`: 4 tests, 10 assertions, 0 failures.
- With the old call restored, the new test fails: the client is made
  with a nil override (`actual: (not (= :claude nil))`).
- `runner-control-wiring-test`, `run-test`, `main-parse-errors-test`
  and `run-exit-code-test`, which run `execute-plan` or `run-cmd`:
  20 tests, 93 assertions, 0 failures.
- Every test that runs `execute-plan` stubs `create-llm-client` with a
  function that takes any number of arguments, so none breaks on the
  fourth one.
- clj-kondo reports no errors or warnings on both files. The stratum
  lint leaves both unchanged.

## Deployment Plan

None. A plan run without `--backend` uses config.edn's backend, as
before.

## Related Issues/PRs

- #3346 makes `bb dogfood` pass run flags to `bb miniforge run`. Its
  prerequisite check reads `--backend`; with this change a plan run
  uses the backend it checked.

## Checklist

- [x] The new test fails without the change
- [x] Pre-commit validation passes (no `--no-verify`)
- [x] PR doc in `docs/pull-requests/`
