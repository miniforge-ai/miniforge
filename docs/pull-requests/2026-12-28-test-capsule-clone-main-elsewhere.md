<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(dag-executor): a capsule clone with a main at another commit stays on the remote's default

## Overview

PR #3381 made a capsule with no branch named clone the remote's default
branch, the one its HEAD names, and read it back as `:base-branch`. Its
integration test's remote has no `main`. This PR adds a test where the
remote has a `main` at a different commit from the branch its HEAD
names, and checks both the capsule's base and the base release takes
from the same clone.

Test only; no source file changes. The test is a project test, since it
runs real git.

## Motivation

The review of PR #3381 asked whether the clone still follows the remote's
default branch when `main` exists at a different commit. The answer on
that PR came from a run by hand; this test makes it a check.

## Changes in Detail

| File | Change |
|------|--------|
| `projects/miniforge/test/.../capsule_clone_default_branch_integration_test.clj` | New `test-a-main-at-another-commit-leaves-the-clone-on-the-remote-s-default`, and `clone-executor`, a TaskExecutor that runs release's shell commands in the clone on the host. |

The test's remote is on `develop`, its default, with `main` at
`develop`'s first commit. With no `:branch`, `bootstrap-workspace!`
gives `:base-branch` `develop` and `:base-sha` `develop`'s tip, and
release's `sandbox.commands/detect-default-branch`, run in the clone,
gives `develop`.

## Testing Plan

Run with a temporary `MINIFORGE_HOME` and a CI-like git config
(`GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null`).

1. `capsule-clone-default-branch-integration-test`: 7 tests, 20
   assertions, 0 failures, 0 errors. The new test takes 475 ms.
2. Mutants, each caught and restored:
   1. `clone-command` always passes `--branch`, `main` when no branch is
      named: 14 failures and 2 errors across the namespace, the new test
      among them.
   2. `detect-default-branch` always gives its `main` fallback: the new
      test fails.
3. clj-kondo: 0 errors, 0 warnings.

## Deployment Plan

None. Test only.

## Related Issues/PRs

1. PR #3381: a capsule with no branch named clones the remote's default.

## Checklist

1. [x] Apache header present.
2. [x] Test placed in `projects/miniforge/test` (over 100 ms).
