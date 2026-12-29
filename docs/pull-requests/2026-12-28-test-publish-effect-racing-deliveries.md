<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(publish-effect): what else happens while a write is delivered

## Layer

1. Tests only, in the data-foundry project's integration tests. No source file changes.

## Overview

Six tests of `publish-effect/deliver!` for things that happen during a delivery: the write is interrupted, another
delivery of the same key starts, another process holds the key, somebody else settles the attempt, and an earlier
attempt reaches the service late.

## Motivation

PR #3042 added `deliver!` and said these tests would follow in a PR of their own, to keep that one under the size
limit. Part of #2426.

## Changes in Detail

One new file, `racing_delivery_integration_test.clj`. It uses the fixtures #3042 added and adds none to them.

1. `test-an-interrupted-write-leaves-the-interrupt`: the service's write is interrupted. The delivery ends as
   `:unknown` and the thread's interrupt flag is still set.
2. `test-one-delivery-of-a-key-at-a-time`: a second delivery starts while the first reads the revision, or while it
   writes. For the same write, and for a later run that goes on with it, the second ends as `:unknown` and the
   service gets one request. For a write of another key it is applied. Afterwards the second finds the write.
3. `test-a-key-that-another-process-delivers`: the key's file lock is held, as by another process. The delivery
   ends as `:unknown`, says that another delivery is under way, and sends nothing. Once the lock is free it applies.
4. `test-an-attempt-that-is-settled-while-it-is-sent`: somebody else records what the service said of the attempt
   while its write is made. The delivery returns `:applied` when that record says the write was applied, and
   `:unknown` when it says the service had no such write. A later delivery returns `:applied` in both cases.
5. `test-a-write-that-arrives-late-is-found`: the service said it had no such write, and then one arrives while the
   next attempt reads the revision. Nine cases: the late write is ours, is ours but the service can no longer say
   so, or is another's; and the next attempt is stopped by the moved target, by a revoked grant, or by a missing
   grant. Each case checks the status, the reason given, the two records and that the service got one request.
6. `test-a-late-write-nobody-could-tell-of-is-asked-for-again`: after the "can no longer say" case, a later
   delivery finds the write and sends nothing.

## Design Notes

1. The tests run two deliveries on one thread. A wrapped service starts the second delivery, or does the other
   party's step, at the moment it is asked for the revision or for the write. That makes each order of events exact
   and repeatable, with no threads and no waiting.
2. "Another process" is the key's file lock taken with `with-record-lock` around the delivery. That function
   answers a lock held elsewhere in this process and one held by another process with the same `:conflict`.
3. The tests sit with the other `deliver!` tests in the project, since each delivery writes records and grants to
   disk.

## Testing Plan

1. The six tests pass: 73 assertions.
2. I broke the code in 28 places, one at a time: the 24 of #3042 and four more in the turn and the interrupt
   handling. These tests alone notice 14 of them. The four new ones:
   1. A lock that is held elsewhere is not reported as a delivery under way: noticed.
   2. The turn is never given back: noticed.
   3. The interrupt flag is not set again: noticed.
   4. A second delivery in the same process is not refused before the file lock: not noticed here, because the
      file lock refuses it too. `turn-test`, already on main, notices it.
3. The other 13 of the 24 are noticed by the tests that #3042 added, as its document says.

## Deployment Plan

None.

## Related Issues/PRs

Follows #3042. Part of #2426 (tracker #2421).

## Checklist

- [x] No source file changes.
- [x] No test sleeps or starts a thread.
- [x] Every helper has a name; no test passes a multi-line function inline.
