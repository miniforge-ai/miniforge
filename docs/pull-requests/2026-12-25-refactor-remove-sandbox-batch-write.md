<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(release-executor): remove the sandbox's batch file write, which nothing calls

## Overview

This removes `release-executor.sandbox/write-and-stage-files!` and the four functions only it used, with their tests.
No source code calls any of them, so no run changes.

## Motivation

`sandbox/write-and-stage-files!` writes a code artifact's files into the sandbox one by one, then stages them. The
release phase stopped writing code artifacts in 5028840c6c ("release phase stages worktree dirty files instead of
writing code artifacts"). It stages the files the agent already wrote, with `sandbox/stage-files!`, and writes only
the PR doc, with `sandbox/write-file!`. Since then only tests have called `write-and-stage-files!`. Rule 008
(no-dead-code) says to delete it.

A search of `components`, `bases`, `projects` and `development` finds these callers on main:

1. `sandbox_test.clj`: `write-and-stage-files-success-test` and `write-and-stage-files-failure-test`.
2. `projects/miniforge/e2e/.../sandbox_e2e_test.clj`: `sandbox-write-and-stage-files-e2e-test`.

## Changes in Detail

1. `sandbox.clj` removes `write-and-stage-files!`. It also removes four functions that only it used:
   1. `apply-file-operation!`, which chose a write or a delete for each file.
   2. `track-operation`, which counted each operation.
   3. `metrics->result`, which staged the written paths and built the result.
   4. `delete-file!`, which only `apply-file-operation!` called.
   The empty Layer 2 header goes with them. `write-file!` and `stage-files!` stay, since the release phase uses
   them.
2. `sandbox_test.clj` removes the two `write-and-stage-files!` tests and the three `delete-file!` tests (its command,
   and its refusal of a `..` path and of a single quote). `write-file!`'s tests still cover the shared path guard,
   `commands/validate-safe-container-path`, for both refusals.
3. `sandbox_e2e_test.clj` removes `sandbox-write-and-stage-files-e2e-test` and `sandbox-delete-file-e2e-test`. The
   remaining e2e tests still write files in the container (`sandbox-write-file-e2e-test`) and write, stage and commit
   there (`sandbox-git-operations-e2e-test`, `sandbox-full-pipeline-clojure-image-test`). A removed e2e test covered
   no function this PR keeps.
4. The pre-commit stratum autofix relabelled `sandbox_e2e_test.clj`, which had no stratum labels. Its functions and
   tests now carry `^{:stratum n}` under Layer 0 to 2 headers, `*containers*` moved up to Layer 0, and the
   `use-fixtures` call moved to the end of the file. That change is kept, as the hook made it; no test changed.

## Testing Plan

1. `sandbox_test` and the release-executor suite pass.
2. clj-kondo reports no error or warning on the three changed files. stratum-lint reports no finding, and `--fix` on
   a copy changes nothing.
3. A search for the five removed names in `components`, `bases`, `projects`, `development`, `docs/design` and
   `specs` finds only `release-executor.files/write-and-stage-files!`, a separate function in another namespace.
4. The e2e namespace loads, before and after the autofix relabel. Its tests need Docker and the task-runner image,
   so they were not run.

### Results

1. `sandbox_test`: 46 tests, 127 assertions, no failure. The release-executor suite, 17 namespaces: 325 tests, 1043
   assertions, no failure.
2. clj-kondo: no error or warning. stratum-lint: no finding in the two component files. The pre-commit hook's
   autofix relabelled the e2e file, as Changes item 4 says.
3. The search finds only `release-executor.files/write-and-stage-files!`.
4. `ai.miniforge.workflow.sandbox-e2e-test` loads, before and after the relabel, and registers its three tests and
   its fixture.

## Deployment Plan

No configuration or migration. No caller changes.

## Related Issues/PRs

1. `release-executor.files`, the host-side counterpart this function mirrored, has no source caller either. Only
   `files_test.clj` and `file_writing_test.clj` use it. Removing that namespace and its tests is about 765 lines,
   too large to fit here, so it is left for a separate PR.

## Checklist

- [x] Every caller found before removal
- [x] The functions only the removed one used are removed with it
- [x] No kept function loses its only test
- [ ] Every Copilot finding fixed or answered
