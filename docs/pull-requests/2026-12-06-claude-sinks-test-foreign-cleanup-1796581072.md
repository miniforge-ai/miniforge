<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(event-stream): the file-sink dir test ignores other tests' cleanups

## Overview

`file-sink-keeps-the-dir-it-was-created-with-test` failed at random when
another test's background cleanup reached its stub first. The stub now
records only calls on the test's own two temp dirs. Test-only change.

## Motivation

In the Linux dogfood loop, run 31 (clj-xref-context-neighborhoods) lost
a verify round on this test. The task under verify changed only
context-pack and config, not event-stream. The failure: expected the
cleanup to see the test's creation-time dir, actual a different
`/tmp/sinks-test-...` dir.

Every `file/file-sink` starts a background `cleanup/cleanup-stale-events!`
future when it is created. The test stubs that var with `with-redefs`,
which is global across threads, and delivers the first call it receives
into a promise. A cleanup future started by an earlier test's sink, on
that test's own temp dir, can reach the stub inside the redef window and
deliver first. It is more likely under load, such as three tasks
verifying at once.

## Changes in Detail

1. The stub in `file-sink-keeps-the-dir-it-was-created-with-test` waits
   and delivers only when `:events-dir` is the test's `dir` or `other`.
   Any other call returns 0 without recording. `other` stays in the set,
   so a sink that cleaned the moved default dir still fails the test.
2. The 10-second wait, used by the stub's latch and the test's deref, is
   the named constant `cleanup-wait-ms`.

### Scope

No production code changes. The test's assertions are unchanged.

## Testing Plan

1. `sinks-test` passes on the JVM (22 tests, 115 assertions).
2. A scratch test (not committed) starts a cleanup on a foreign dir
   inside the redef window, just before the sink is made, and repeats
   the test body 20 times. The previous stub recorded the foreign dir in
   14 of 20 runs; the new stub recorded the test's own dir in 20 of 20.
3. clj-kondo reports nothing; `stratum-lint --fix` leaves the file
   unchanged.

## Deployment Plan

No deployment. Test-only.

## Related Issues/PRs

Found by the Linux dogfood loop (run 31, clj-xref-context-neighborhoods).

## Checklist

- [x] The race reproduced against the previous stub
- [x] Adversarial review and pinned-standards check
