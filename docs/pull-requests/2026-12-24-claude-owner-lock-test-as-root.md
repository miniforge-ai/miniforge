<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(workflow): unreadable owner-lock test passes as root

## Overview

`an-unreadable-owners-directory-is-not-no-owner-test` checks that an owner lock
file that cannot be reached is reported as an I/O error, not as a free lock. It
made the `.owners` directory unsearchable with `chmod`, which root ignores, so
it failed when run as root. It now makes `.owners` a plain file, which no user
can search.

## Motivation

The test guards the comment in `owner` (`run_owner_lock.clj`): the owner file is
opened without an existence check, because a check that cannot stat the file
(permission denied) reads it as missing, and a held lock as free. Under `chmod`,
root opened the lock file anyway, found it unlocked, and `owner` returned nil:
one assertion failed as root. CI runs as a normal user and stayed green, but a
test run as root with its usual capabilities, as in a root container, fails it
for any change that runs the workflow component's tests.

A `.owners` that is a regular file gives the same kind of failure for every
user: `File.exists` on the lock file is false, and opening it throws a
file-system error (not a directory) that is not `NoSuchFileException`, so
`owner` returns its `:unavailable` anomaly. A lookup that checked existence
first, or that read any open failure as missing, would return nil and fail the
test, as with `chmod`.

## Changes in Detail

| File | Change |
|------|--------|
| `components/workflow/test/ai/miniforge/workflow/run_owner_lock_test.clj` | The test writes a plain file where `.owners` would be instead of acquiring a lock and removing the directory's permissions. Adds an assertion that `File.exists` reads the lock file as missing, and a comment on why the test does not use `chmod` |
| `docs/pull-requests/2026-12-24-claude-owner-lock-test-as-root.md` | This doc |

## Testing Plan

Each run is `run-owner-lock-test` (12 tests) alone:

- [x] New test as root: 0 failures.
- [x] New test as root with `CAP_DAC_OVERRIDE` and `CAP_DAC_READ_SEARCH`
  dropped (`setpriv`), which is how permission bits apply to a normal user:
  0 failures.
- [x] Main's test as root: 1 failure (this test). Main's test with those
  capabilities dropped: 0 failures.
- [x] With `owner` changed to read any file-system error as missing, the new
  test fails.
- [x] With `owner` changed to check `fs/exists?` before opening, the new test
  fails.
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.

## Deployment Plan

None. Test-only change.

## Related Issues/PRs

- The rule this test covers is documented in
  `docs/pull-requests/2026-10-30-fix-run-owner-lock.md`.
- The same change for two agent role-file tests is documented in
  `docs/pull-requests/2026-12-23-claude-role-file-tests-as-root.md`.

## Checklist

- [x] No test skipped or disabled
- [x] Same assertion as before, plus one that the lock file reads as missing
- [x] Passes as root and with root's permission override dropped
