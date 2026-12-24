<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(agent): role-file read-failure tests pass as root

## Overview

Two agent tests check that a role file the session could not read beforehand
is not reported as the session's output. They made `.miniforge/` unsearchable
with `chmod`, which root ignores, so both failed when run as root. They now
make `.miniforge` a plain file before the session, which no user can search,
and the session body moves the earlier session's directory into its place.

## Motivation

The tests guard against a missing-file check that also succeeds when the
directory cannot be searched (`File.exists` in host mode, `test ! -e` in a
capsule). Under `chmod`, root reads straight through the directory, so the
precondition assertion failed and the read never failed: four assertions
failed as root. CI runs as a normal user and stayed green, but a verify phase
that runs as root (as dogfood runs in a container do) reported these failures
for any change whose tests include the agent component.

A `.miniforge` that is a regular file gives the same failure for every user:

- host mode: `Files/readAllBytes` throws a file-system error that is not
  `NoSuchFileException`, and `File.exists` is false, as for an unsearchable
  directory;
- capsule mode: `cat` fails, `test ! -e` on the directory fails (it exists),
  and `test -x` on it fails (a file with no execute bit), so the read command
  exits non-zero.

Removing the `test -x` guard from the capsule command, or reading host files
through `File.exists`, still makes the tests fail, as with `chmod`.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/test/ai/miniforge/agent/artifact_session_capsule_test.clj` | `capsule-role-file-in-unsearchable-dir-is-not-written-test` parks the earlier session's `.miniforge/` outside the workdir and leaves a plain file in its place; the session body moves it back. Asserts the body ran. Drops the `PosixFilePermissions` import |
| `components/agent/test/ai/miniforge/agent/artifact_session_error_test.clj` | The same change in the host-mode `testing` block of `with-session-leaves-out-an-earlier-sessions-role-file-test` |
| `docs/pull-requests/2026-12-23-claude-role-file-tests-as-root.md` | This doc |

## Testing Plan

- Both test namespaces pass as root, and as root without the
  `CAP_DAC_OVERRIDE` and `CAP_DAC_READ_SEARCH` capabilities (`setpriv`), as a
  normal user runs: 33 tests, 120 assertions, 0 failures.
- With main's versions of the two test files, the same run as root fails four
  assertions.
- With the capsule command's `test -x` guard removed, the capsule test fails
  two assertions; with the host reader returning nil when `File.exists` is
  false, the host test fails one.
- clj-kondo and stratum-lint pass on both files.

## Deployment Plan

None. Test-only change.

## Related Issues/PRs

- The session role-file baseline these tests cover was added in the PR
  documented in `docs/pull-requests/2026-12-14-claude-session-reads-own-role-files.md`.

## Checklist

- [x] No test skipped or disabled
- [x] Same assertions as before, plus one that the session body ran
- [x] Passes as root and as a normal user
