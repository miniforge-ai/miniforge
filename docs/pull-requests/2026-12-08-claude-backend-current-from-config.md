<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): the current backend comes from the config alone

## Overview

`backends.status/get-current-backend` read `MINIFORGE_LLM_BACKEND` itself,
after the config and before the shipped default. Its one caller passes a
config that already holds that variable's value, so the read never changed
what `mf config backends` shows. It did make the function's default depend
on the shell. `backends_test` asserts the default (`:opencode` for `{}`)
and fails in any shell that sets the variable. This change removes the
read; the config loader stays the one place that applies the variable.

## Motivation

A dogfood run (run 46) launched with `MINIFORGE_LLM_BACKEND=claude`, which
selects the run's backend. The verify phase ran `bb test` in the task
worktree with that environment. `backend-specs-loaded-from-resource-test`
failed (`expected :opencode, actual :claude`) on a task that never touched
the CLI. The implementer was told to make the tests pass and edited
`status.clj` to do it, outside its spec. The same test fails on `main` for
a developer whose shell sets the variable, which
`docs/user-guide/configuration.md` documents as the way to pick a backend.

## Changes in Detail

1. `bases/cli/src/ai/miniforge/cli/backends/status.clj`:
   `get-current-backend` returns `[:llm :backend]` from `config`, else the
   shipped default from `backends.edn`. The env read is gone. The
   docstring says where the variable is applied.
2. `bases/cli/test/ai/miniforge/cli/backends_test.clj`: a second
   assertion: a config that names a backend wins over the default.

Why the read was redundant. The only caller is `print-backends`, called by
`cli.config/cmd-backends` with `cli.config/load-merged-config`. That
function lays `config/load-merged-config` over the CLI defaults, and
`config.user/merge-configs` ends with `apply-env-overrides`, which sets
`[:llm :backend]` from `MINIFORGE_LLM_BACKEND`. The shipped defaults
(`config/default-user-config.edn`, its fallback, and the CLI's
`config/cli/user-defaults.edn`) all set `{:llm {:backend :opencode}}`, so
the merged config names a backend. When the variable is set, the merged
config already holds its value, and the old function returned the config's
backend before it reached the env read. The read decided the result only
for a config with no backend, which no caller passes; the test does.

## Testing Plan

- `ai.miniforge.cli.backends-test` and `ai.miniforge.cli.config-test`:
  15 tests, 61 assertions, 0 failures, run once with the variable unset
  and once with `MINIFORGE_LLM_BACKEND=claude`.
- On `main` with `MINIFORGE_LLM_BACKEND=claude`, `backends-test` fails at
  `backends_test.clj:32` (`(not (= :opencode :claude))`).
- End to end through `cli.config/load-merged-config` with this change:
  variable unset gives config backend `:opencode` and current `:opencode`;
  `MINIFORGE_LLM_BACKEND=claude` gives `:claude` and `:claude`. The
  override still reaches `mf config backends`.
- clj-kondo and stratum-lint clean on both files.

## Deployment Plan

None. `mf config backends` shows the same current backend for every
config the CLI loads.

## Related Issues/PRs

Dogfood run 46, finding 85b. The verify phase charging a task with
failures its base already has is a separate finding (84), not addressed
here.

Base branch: `main`.

## Checklist

- [x] Test passes with and without the variable set
- [x] Env override still reaches `mf config backends`
- [x] Adversarial review and pinned-standards check
