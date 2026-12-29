<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(tasks): bb test runs the development tests when a change needs them

**Branch:** `fix/bb-test-runs-development-tests`
**Base:** `main`

## Overview

`bb test` now also runs the tests under `development/test`, when a file they
cover changed since the stable tag.

## Motivation

The tests for `tasks/*.clj`, `build.clj` and the dev harness are in no Polylith
project, so `bb test` never ran them. Only `bb test:dev` does. Miniforge's verify
phase runs `bb test`, so for a change to a task and its test it saw "No changed or
affected projects since stable" and passed. On 2026-12-25 a dogfood run wrote 11
development tests and passed verify twice without running one of them.

## Changes in Detail

1. `bb-test-runner` has a new function, `dev-tests-needed?`: from the changed paths
   to whether the development tests cover one. They cover `development/`, `tasks/`,
   `.github/`, `build.clj`, `compile_bricks.clj`, `bb.edn`, `deps.edn`,
   `workspace.edn` and `.miniforge/config.edn`. The spec named only
   `.github/workflows/`, but the tests also read `.github/actions/` and
   `.github/tool-versions.json`.
2. `tasks/changed_tests.clj` is new. It asks git for the files changed since the
   first stable tag in `git log`, the one Polylith compares with, runs
   `scripts/test-since-stable.bb`, and then runs
   `test-runner/development` or prints that it skipped it. The second suite runs
   whether the first passed or not, and `bb test` fails when either fails. Without a
   stable tag, or when git fails, the development tests run.
3. The changed files are the committed, staged, unstaged and untracked ones. A moved
   file counts under its old name too. Polylith 0.2.21 does not count untracked
   files, so a new task test is seen here before it is committed.
4. CI's pull request step runs `bb test:since-stable`, which is what `bb test` was.
   CI has its own step for the development tests, and they would run twice.

Miniforge wrote the first version of `dev-tests-needed?` and its test in a dogfood
run. Its verify kept failing on timeouts in `job-runner-environment`'s tests on a
busy host, so the run was stopped and the rest written by hand.

## Known limits

Some development tests also read files inside bricks and projects, such as
`projects/miniforge/deps.edn`. A change to only those does not run them in
`bb test`. CI runs them on every pull request.

## Testing Plan

1. 6 new tests, 35 assertions, pass under Babashka. They run git in a temporary
   repository with committed, moved, staged, edited, new and ignored files, a tag
   that is not a stable one, two stable tags, a merge of two branches with a stable
   tag each, a branch without one, and a damaged index.
2. Thirty-four deliberate breakages each fail a test: for example a tag of any
   name, the tag `git describe` picks, quoted file names, or a failed first suite
   that stops the second.
3. `task-messages-test` and the tests that read `bb.edn` and `ci.yml` pass under
   Babashka, except one that needs the JVM's class path. CI runs all of them.

## Deployment Plan

None. A developer's `bb test` takes longer when the change touches one of the
covered files.

## Related Issues/PRs

Spec: `work/done/bb-test-runs-development-tests.spec.edn`.

## Checklist

- [x] Adversarial self-review of the diff
- [x] Rules review against `standards/miniforge`
- [x] Tests for the new behaviour
- [x] Lint and layer checks pass
