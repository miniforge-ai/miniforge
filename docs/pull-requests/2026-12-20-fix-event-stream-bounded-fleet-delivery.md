<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(event-stream): serialize fleet sends and drain quiet batches

## Overview

Send a partial fleet batch after one quiet interval. Keep threshold sends
synchronous, and let the existing stream shutdown barrier flush a batch early.

## Motivation

On [the pinned baseline](https://github.com/miniforge-ai/miniforge/commit/e1b6d11207348827b4e302b3b91c0e39f5bb6ec6),
only the next event checks elapsed time. A quiet last event can wait forever.
A timer alone can accumulate concurrent requests behind a stalled endpoint.

## Changes in detail

- Arm one deadline on the first event. A Java 21 virtual thread waits for
  the alarm, checks batch identity and sends on completion or failure.
  A threshold send disarms the deadline. A rejected schedule sends inline.
  HTTP runs outside the timer thread and the common worker pool.
- Serialize admission and HTTP delivery per sink. Producers wait behind a
  stalled send. No retry queue, permanent timer thread or new dependency.
  A client publishing back into its own sink can fill one more batch.
  Send that batch after the active request returns. Drop any excess events
  from this recursive call and report the loss on drain.
- Signal the pending batch on drain and wait for its completion within the
  caller's budget. Nested sinks share that time. A timeout leaves the original
  send in charge. A drain reports failures since the last acknowledged count
  through its own batch. Concurrent callers cannot clear later failures.
- Preserve request bodies, the HTTP timeout and interrupt status. A drain
  leaves the shared sender reusable. Current-profile listener close still
  makes no delivery guarantee.

## Testing plan

Run the frozen `ai.miniforge.event-stream.fleet-delivery-test` namespace with
`clojure -Srepro -M:dev:test` on both revisions using the same test file.
The tests use a controllable deadline and a fake HTTP client.

In the local proposal comparison, 21 of 42 assertions failed on the baseline.
All 42 passed on the change, with six tests and zero errors on each side.
A separate 200 ms timer probe delivered zero of six quiet batches before
the change and six of six after it. Both sent three full batches and no
empty batches. Each of five blocked-transport runs with 24 producers
delivered 241 distinct events once, with one active send at most.
The event-stream suite passed 616 tests with 5,051 assertions. A child
throwing structured exception data did not prevent later calls or drains.

Separate local probes found that a quiet sender delivered with both common
pool workers occupied. With two virtual thread carriers and 16 stalled sinks,
a seventeenth still delivered. All threads exited after release. In 200
races between a deadline, threshold and drain, the fake client received
all 400 events once in order. No empty sends or alarms remained.
These auxiliary probes run outside the frozen test namespace.

The offline comparison cannot establish production latency or remote receipt.
Independent hosted comparisons, PR checks and current-head review are pending.

## Deployment plan

Use the normal event stream configuration. Watch for drain failures and
producer latency. Revert this change to restore arrival-only flush checks.

## Related work

Catalog card `b4b02d247360cfd6272b494e` adapts the idea from MIT-licensed
`josedab/agenttrace` at `1100b45b7fb17c54c77ce2104a8e03ddb567ccd9`.
See the [bounded queue](https://github.com/josedab/agenttrace/blob/1100b45b7fb17c54c77ce2104a8e03ddb567ccd9/sdk/typescript/src/transport/batch.ts#L45-L46),
[threshold](https://github.com/josedab/agenttrace/blob/1100b45b7fb17c54c77ce2104a8e03ddb567ccd9/sdk/typescript/src/transport/batch.ts#L53-L54),
[send failure](https://github.com/josedab/agenttrace/blob/1100b45b7fb17c54c77ce2104a8e03ddb567ccd9/sdk/typescript/src/transport/batch.ts#L71-L76)
and [timer guard](https://github.com/josedab/agenttrace/blob/1100b45b7fb17c54c77ce2104a8e03ddb567ccd9/sdk/typescript/src/transport/batch.ts#L102-L103).
The original uses TypeScript timers, HttpTransport and BatchEvent. This
implementation uses the existing JVM HTTP client and event format. It retains
best-effort delivery and makes slow transport visible to publishers.

## Checklist

- [x] Compare the same cases on the baseline and proposed change
- [x] Inspect blocked sends, interruption, shutdown and stale deadlines
- [ ] Verify the published commit through the catalog
