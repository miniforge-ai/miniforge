<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(tasks): bb dogfood passes run flags to bb miniforge run

## Overview

`bb dogfood <spec>` ran `bb miniforge run <spec>` and dropped every
argument after the spec path. A dogfood run could not take a `run`
flag, such as `--no-pr` to commit each task locally instead of opening
a PR, or `--backend` to pick the LLM backend.

Arguments after the spec path are now run flags:

- `bb dogfood` passes them to `bb miniforge run` unchanged and in
  order.
- `bb dogfood:dry-run` prints them, shell-quoted, in the command it
  shows.
- `bb dogfood:check` takes the same arguments. A `--backend` (or `-b`)
  flag is the backend it checks, since that is the backend the run
  would use.

```bash
bb dogfood work/x.spec.edn --no-pr --backend claude
```

## Motivation

On a machine whose GitHub token cannot open a PR, every task of a
dogfood run fails at release unless the run passes `--no-pr`, and each
task's dependents then fail on it without running. `miniforge run
--no-pr` exists, but `bb dogfood` could not pass it, so such a run had
to call `bb miniforge run` directly and skip the dogfood prerequisite
check.

Once flags pass through, the check has to read `--backend` too.
Otherwise, for a run given `--backend claude`, it would check the
configured backend, OpenCode by default. It would then fail on a
machine with only the claude CLI and pass on one with only OpenCode,
the opposite of what the run needs.

## Changes in Detail

| File | Change |
|------|--------|
| `tasks/dogfood_command.clj` | `resolve-spec-path` becomes `split-args`, which returns the spec path (or the default) and the arguments after it as `:run-flags`. `run-command` builds the `bb miniforge run` command line from the spec path and the flags, with a quoting fn applied to each argument after `run`. `flag-backend` reads the `--backend` or `-b` value as `miniforge run` reads its command line: babashka.cli over the spec path and the flags, with a copy of the `:spec` and `:args->opts` of the CLI's `run` entry. Every run option is declared, so `--no-pr true --backend claude` reads `:claude`, and `--backend nil` reads `:nil`, which no registry lists. A flag with no value throws babashka.cli's missing-value error, as the run refuses it. |
| `tasks/dogfood_env.clj` | `select-backend` takes a `:flag-backend` ahead of the spec, MINIFORGE_LLM_BACKEND and the user config, the order `miniforge run` uses. The flag's keyword is taken as written, as the spec's value is. The fallback to MINIFORGE_LLM_BACKEND, the user config and the shipped default moves to a private `settings-backend`, so each `cond` arm is one expression (rule 210). `run-backend` takes the flag value as a third argument. |
| `tasks/dogfood.clj` | `prerequisite-status` splits the arguments, reads the flag's backend from the spec path and the flags, and passes it to `run-backend`. `dry-run` and `run` build the command with `run-command`. When the prerequisites fail, `run` prints the check for all its arguments, flags included, instead of the spec path alone. Usage docstrings name the run flags. |
| `development/test/dogfood_command_test.clj` | Arguments after the spec are run flags in order. `run-command` puts the flags after the spec and quotes only the arguments after `run`. `flag-backend` reads `--backend`, `-b` and `--backend=` as keywords, a `:name` value as its keyword, the backend after `--no-pr true`, `nil` as `:nil`, and nil with no flag. A flag with no value throws. |
| `development/test/dogfood_run_spec_test.clj` | Loads the CLI and checks that the copy equals the `:spec` and `:args->opts` of the `run` entry in `ai.miniforge.cli.main/dispatch-table`. It runs on the JVM; the task classpath under babashka does not have the CLI. |
| `development/test/dogfood_env_test.clj` | The flag's backend wins over the spec, MINIFORGE_LLM_BACKEND and the user config. `run-backend` returns the flag's backend over the spec file's. |
| `bb.edn` | The three dogfood tasks' usage strings name the run flags. |
| `DOGFOODING.md` | Documents run flags with an example. The prerequisites list the backend the run uses instead of always OpenCode. |

The first two commits are the code and tests, then the docs. The third
reads the flags with the run's option spec, after review.

Known and left alone:

- The check reads the flags as the run does but does not refuse an
  option the run does not take; the run refuses it.
- Only `--backend` changes what the check checks. A run given
  `--no-pr` opens no PR, but the check still requires GitHub auth.
- A workflow definition's own `:llm-backend`, which a run reads after
  the flag and before the spec, is still not read. No shipped workflow
  sets one.
- A governed run (`--execution-mode governed`, or a user config that
  sets `[:execution :require-governed?]`) starts its agent CLI inside
  the task container, but the check still looks for the CLI on the
  host, as it did before this PR. It does not check the container
  runtime either.
- Given the flag twice, babashka.cli 0.8.60 on the JVM test classpath
  keeps the first value, and the copy babashka 1.13.229 uses keeps the
  last. `bb dogfood` and `bb miniforge run` both run in babashka with
  the same copy, so they agree. CI runs these tests on the JVM
  (`bb test:dev`), so none pins that case.

## Testing Plan

- On the JVM, `dogfood-env-test`, `dogfood-command-test`,
  `dogfood-run-spec-test` and `task-messages-test` pass (18 tests, 92
  assertions). Under babashka the two dogfood namespaces that do not
  load the CLI pass (13 tests, 48 assertions).
- Each break below, run under babashka, fails only the tests for its
  behaviour:
  - `split-args` dropping the flags fails the run-flags test.
  - `run-command` putting the flags before the spec fails the
    command-line test.
  - `flag-backend` declaring only `--backend` fails the flag test's
    `--no-pr true` case.
  - `flag-backend` reading `--backend` without `:coerce :keyword` fails
    the flag test, its `nil` case included.
  - `select-backend` reading the flag after the spec fails the order
    test and the `run-backend` test.
  - `run-backend` passing nil for the flag fails the `run-backend`
    test.
- `bb dogfood:check work/plan-from-agent-dag-wiring.spec.edn` on this
  machine, which has the claude CLI and not OpenCode:
  - with no flags it fails, because `opencode` is missing;
  - with `--backend claude` it passes and checks `claude`;
  - with `-b echo` it passes, with no CLI needed;
  - with `--backend=:codex` it fails, because `codex` is missing;
  - with `--backend nil` it fails with `nil (not a backend miniforge
    run accepts)`;
  - with a bare `--backend` it stops with babashka.cli's `Missing value
    for option --backend`, the error the run gives;
  - with `--no-pr --backend claude` and `--no-pr true --backend claude`
    it passes.
- `bb dogfood:dry-run <spec> --no-pr --backend claude` prints
  `bb miniforge run '<spec>' '--no-pr' '--backend' 'claude'` and
  `backend: claude`.
- `bb dogfood <spec> --backend claude` on a tree with tracked changes
  fails `git-clean`, prints the check with `claude` as the backend, and
  exits 1.
- clj-kondo reports nothing on the changed files. `bb lint:stratum-files`
  reports no findings on the three namespaces or the two test files, and
  leaves them unchanged.
- markdownlint passes on `DOGFOODING.md` and this file.

## Deployment Plan

None. `bb dogfood`, `bb dogfood:dry-run` and `bb dogfood:check` with a
spec path alone, or with no arguments, behave as before. Only an
invocation with arguments after the spec path changes, and that one
dropped them before.

## Related Issues/PRs

- #3317 moved the dogfood helpers into `dogfood-env` and
  `dogfood-command`. This PR changes them there.
- #3319 added `miniforge run --no-pr`.
- #3350 makes a plan or DAG file run use `--backend`. Before it, such a
  run used config.edn's backend whatever the flag said, so the check
  could pass for a backend the run did not use. Merge it before this
  PR.

## Checklist

- [x] Tests for each new behaviour, each seen to fail when that
  behaviour breaks
- [x] New prose a task prints comes from the bb-task catalog (none is
  added here)
- [x] Docs and usage strings name the run flags
