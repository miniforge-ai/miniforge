<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a resumed run uses the --backend flag

## Overview

`miniforge run <spec> --resume <id>` takes `--backend` (or `-b`), and
`run-cmd` hands the parsed options to `resume/resume-workflow`. The
resume made its LLM client with
`(context/create-llm-client workflow nil quiet)`. That arity passes no
backend override, so a resumed run used the workflow's or config.edn's
backend whatever the flag said.

`resume-workflow` now passes `(:backend opts)` as the override, the
same argument a spec run and a plan run give `create-llm-client`.

## Motivation

A run resumed with `--backend claude` went to config.edn's backend,
with no message saying the flag was ignored. `bb dogfood` checks that
the backend named by `--backend` is installed before it starts
`bb miniforge run`. For a resumed run it checked one backend while the
run used another.

## Changes in Detail

| File | Change |
|------|--------|
| `bases/cli/src/ai/miniforge/cli/main/commands/resume.clj` | `resume-workflow` passes `(:backend opts)` to `create-llm-client`. The docstring says what `:backend` in `opts` does. |
| `bases/cli/test/ai/miniforge/cli/main/commands/resume_test.clj` | `resume-with` records the backend override the client was created with. A new test checks it with and without the flag. |
| `resume_test.clj`, `resume_checkpoint_warning_test.clj`, `resume_pin_root_test.clj`, `resume_pin_test.clj`, `resume_spec_drift_test.clj` | Stubs of `create-llm-client` that took exactly three arguments now take any number. |

Without the flag the override is nil, and `create-llm-client` falls
back to the workflow's `:llm-backend`, then config.edn, as before. The
resume passes no spec, so a backend recorded in the original spec is
still not read; this change does not alter that.

`mf resume` declares no `--backend` option and rejects unknown ones, so
the flag reaches a resume only through `miniforge run --resume`.

## Testing Plan

- The resume namespaces (`resume-test`, `resume-checkpoint-warning-test`,
  `resume-pin-root-test`, `resume-pin-test`, `resume-spec-drift-test`):
  53 tests, 264 assertions, 0 failures.
- With the override replaced by nil, the new test fails
  (`a-resume-runs-on-the-backend-flag-test`, 1 failure).
- clj-kondo reports no errors or warnings on the six files.

## Deployment Plan

None. A resume without `--backend` uses the same backend as before.

## Not in this PR

A resume also ignores `--no-pr`. `resume-workflow` passes no
`:create-pr?` to the runner, and a resumed run's options come from the
resume, not from the original run. Release then falls back to its
default and opens a pull request, even with `--no-pr` on the resume
command line or on the original run.

## Related Issues/PRs

- #3350 made a plan run honour `--backend` in the same way.
- #3346 makes `bb dogfood` pass run flags to `bb miniforge run` and
  checks the backend `--backend` names.

## Checklist

- [x] The new test fails without the change
- [x] Pre-commit validation passes (no `--no-verify`)
- [x] PR doc in `docs/pull-requests/`
