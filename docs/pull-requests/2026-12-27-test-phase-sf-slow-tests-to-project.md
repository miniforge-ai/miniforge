<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(phase-software-factory): move two slow test namespaces to the project

## Overview

`task_base_test` and `release_scan_git_env_test` run real git in temp repositories, and each of their tests takes
174–387 ms. The Polylith rule puts a test of 100 ms or more in `projects/<name>/test`. Both files move, unchanged, from
`components/phase-software-factory/test` to `projects/miniforge/test`. No test changes.

## Motivation

`frameworks/polylith` (critical): a test under 100 ms belongs in `components/<name>/test`, one of 100 ms or more in
`projects/<name>/test`. A timing of every test in `phase-software-factory` and `release-executor` found 74 at or over
100 ms in component test directories. These two namespaces are the first group: every test in them is slow, they
need nothing from a component test directory, and no open PR edits them. The other groups follow when the PRs that
edit their files have merged.

## Changes in Detail

1. `git mv` of `components/phase-software-factory/test/ai/miniforge/phase_software_factory/task_base_test.clj` and
   `release_scan_git_env_test.clj` to `projects/miniforge/test/ai/miniforge/phase_software_factory/`. Namespaces and
   contents are unchanged, so git records both as renames.
2. Where they now run: `bb test:integration` discovers every `*_test.clj` under `projects/miniforge/test` and runs it
   on the project's `:test` and `:integration` aliases. `poly test` no longer runs them with the component.
3. `implement_round_files_test`, also slow (254 ms), stays for now. It requires
   `phase-software-factory.release-test-support` from the component's test directory, which the project's
   integration classpath does not hold.

## Testing Plan

1. Fastest of three warm runs in one JVM, on main 76e56f1ea0: `task_base_test`'s five tests take 220–387 ms;
   `release_scan_git_env_test`'s two take 174 ms and 188 ms.
2. The two namespaces on the integration classpath, run from `projects/miniforge` with `-M:test:integration`, as
   `bb test:integration` runs them.
3. The same namespaces on the root dev classpath with `projects/miniforge/test` added.
4. The test runner's discovery under `projects/miniforge/test` lists both.
5. `poly check`.

### Results

On main 23657fd5ad with this change:

1. Integration classpath: 7 tests, 31 assertions, 0 failures.
2. Dev classpath: 7 tests, 31 assertions, 0 failures.
3. Discovery under `projects/miniforge/test` lists both namespaces.
4. `poly check`: exit 0. Its one warning, 207 for `model-gateway` in the miniforge project, is on main too.
5. `bb pr-budget`: 0 reportable lines, since both files are renames.

## Deployment Plan

Nothing to deploy. CI runs both namespaces in its integration step instead of with the component's tests.

## Related Issues/PRs

1. Later groups: `release-executor`'s `git_env_test` moves after #3569, which edits it, together with the slow tests
   of `git_test` and `shell_test`. The slow tests of `release_test`, `release_committed_work_test`,
   `release_checking_commits_test` and `release_resume_base_test` move once the open release PRs no longer edit
   those files.

## Checklist

- [x] Both files moved unchanged, recorded as renames
- [x] Both pass on the integration classpath and the dev classpath
- [x] No open PR edits either file
