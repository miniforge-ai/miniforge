<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(event-stream): layout-tail and retention tests pass as root

## Overview

Three event-stream tests failed when run as root: 8 assertions in all. Each
made a directory or file unreadable with `.setReadable false`, which root
ignores. Each now makes the read fail another way that holds for any user,
and checks the same behaviour as before.

## Motivation

Root reads any file and lists any directory, whatever its permissions:

- `a-root-that-cannot-be-listed-is-listed-again-not-taken-as-empty` made
  `live/` unreadable and expected `.listFiles` to return nil. Run as root,
  `live/` stayed listable: the precondition failed, and startup committed a
  state instead of retrying (2 failures).
- `a-run-whose-last-read-fails-is-read-again-before-it-retires` did the same to
  a run's directory. Run as root, the precondition failed. The leaving poll
  read the run in full, so the run was never in the retry set (3 failures).
- `a-run-with-a-file-cleanup-cannot-trust-stays` made one event file
  unreadable and expected cleanup to keep its run. Run as root, the
  precondition failed, cleanup read the file, and the run did not stay, so
  there were 2 warnings, not 3 (3 failures).

CI runs as a normal user and stayed green. Run as root with root's usual
capabilities, as in a default root container, all three fail for any change
that runs the event-stream tests. In `bb test`, data-foundry is the first
project to run them, and the test runner throws once a project's tests fail,
which stops `poly test`. The projects after it never ran.

## Changes in Detail

| File | Change |
|------|--------|
| `components/event-stream/test/ai/miniforge/event_stream/layout_tail_test.clj` | A Layer 0 helper, `unlistable`, moves a directory into the temp directory, outside the events tree, and puts a plain file in its place for one call. Then it moves the directory back. `.listFiles` on a plain file is nil for any user, and the helper checks that precondition each time. The plain file keeps the directory's mtime, and the parent keeps its own, as a chmod would. So the swap changes neither which runs count as active nor whether a root looks changed. The helper checks every move and every mtime it sets. It moves the directory back even when making the plain file fails. The two listing tests use it in place of `.setReadable`. The relist now runs in the test's `let`, beside the other polls |
| `components/event-stream/test/ai/miniforge/event_stream/live_retention_test.clj` | A Layer 0 helper, `slurp-failing-on`, throws for the locked file, as a failed read does, and calls the real `slurp` for any other file. The cleanup test redefines `slurp` to it for its two cleanup passes. Its precondition that the test does not run as root is gone |
| `docs/pull-requests/2026-12-30-claude-event-stream-tests-pass-as-root.md` | This doc |

## Testing Plan

Each run is `layout-tail-test` and `live-retention-test` together (26 tests),
as root with root's usual capabilities:

- [x] New tests: 82 assertions, 0 failures.
- [x] Main's tests: 67 assertions, 8 failures, the 8 named above.
- [x] New tests with two faults put in on purpose: 5 failures. `event-files`
  takes a run that cannot be listed as empty, which fails 3 in the run test.
  Cleanup takes a failed read as an empty event, which fails 2 in the cleanup
  test.
- [x] New tests with `workflow-dirs` taking a root that cannot be listed as
  empty: 2 failures, both in the root test.
- [x] New tests with a poll that reads a pending run again only when it
  relists: 2 failures, both in the retry test. That fault passed with the
  helper's earlier version, which changed `live/`'s mtime.
- [x] clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`: no findings.
  cljfmt: no changes.

Not run here as a normal user: this box's dependency cache can be read only by
root. Nothing in the change depends on the user. The plain file can't be listed
by any user, and the `slurp` stand-in throws for every user.

## Deployment Plan

None. Test-only change.

## Related Issues/PRs

The same kind of change for other tests is documented in
`docs/pull-requests/2026-12-30-claude-dir-trust-tests-pass-as-root.md`.

## Checklist

- [x] No test skipped or disabled
- [x] Same assertions as before. The listing tests check their precondition at all 3 swaps, not 2.
  The retention test drops its precondition.
- [x] Passes as root
