<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(event-stream): bound fleet delivery and drain quiet batches

## Overview

Send a partial batch when its deadline expires. A full batch sends inline
when the transport is free. Allow one pending batch during a send.
Let shutdown signal the current batch and wait within its remaining time.

## Motivation

[The baseline](https://github.com/miniforge-ai/miniforge/commit/b6214ad7986e46582632997290f10d55efbc4329)
checks elapsed time only on arrival. A final event can wait indefinitely.
A naive timer could also start a second request while the first is still pending.
In the [earlier proposal](https://github.com/miniforge-ai/miniforge/commit/3f8433cb0ba3684653c6573d9664761eabdf8486),
a client publishing on every POST could generate requests indefinitely.

## Changes in detail

- Arm one alarm per partial batch. A Java 21 virtual thread waits for it.
  Reaching capacity disarms the alarm. A scheduling failure makes the
  batch ready immediately. Stale alarms cannot claim a different batch.
- Never hold the queue lock across HTTP. A second batch can fill while a
  POST stalls. Further callers wait for capacity. Only one POST runs at
  a time. A ready batch starts when the active send completes.
- Let a client emit into the pending batch during a POST. A client cannot
  wait for its own POST to finish. Reject recursive overflow and feedback
  from that follow-up. Report the loss at drain. This stops an unbounded
  feedback loop.
- Track completed failures through the batch each drain observes. A timed
  out drain leaves the original send responsible. Finishing an earlier
  drain cannot acknowledge a later failure. Keep the sender reusable.
- Share one deadline across nested sinks. Preserve the HTTP request shape,
  timeout and interrupt status. Delivery remains best effort.
- Keep the existing caller options, defaults and translated messages.
  Use the Java time units for drain deadlines and the HTTP status constant
  for the first error response.

## Scope

This proposal is evidence for [the pilot](https://github.com/miniforge-ai/miniforge/actions/runs/51829276853).
The worker reviews it independently. Only a factory PR with matching hosted
comparison receipts and a verified merge can establish adoption.

## Testing plan

The same local HTTP test ran with ten producers, 240 events and a
two-event batch limit. It checked a stalled request and a rejected delivery.
The baseline failed 11 of 17 assertions. The
[previous proposal](https://github.com/miniforge-ai/miniforge/commit/893b0cf3cb361aae0cf4de8417a001943fce23f8)
failed the next-batch admission check. This revision passed all 17.
Five repeat runs including a recursive publisher passed all 100 assertions.
Each burst sent 120 requests with one active request at a time.

The frozen regression suite uses the repository's HTTP stub.
I ran the same three tests using `clojure -Srepro -M:dev:test` before and
after loading the two unmodified baseline namespaces. Eleven of 13 assertions
failed on the baseline. All 13 passed on this change. Neither run had errors.
The idle case waits for a request without a second event, then checks that drain reports
a failed send once. The stalled case checks that the next batch fills
before the first request completes. No test establishes remote availability.

## Deployment plan

Keep the existing caller options. Watch drain failures and publisher wait time.
Reverting this change restores the arrival-only check.

## Related issues and PRs

Catalog card `b4b02d247360cfd6272b494e` adapts the batching idea from
MIT-licensed `josedab/agenttrace` at `1100b45b7fb17c54c77ce2104a8e03ddb567ccd9`.
See the [queue bound](https://github.com/josedab/agenttrace/blob/1100b45b7fb17c54c77ce2104a8e03ddb567ccd9/sdk/typescript/src/transport/batch.ts#L45-L46),
[threshold](https://github.com/josedab/agenttrace/blob/1100b45b7fb17c54c77ce2104a8e03ddb567ccd9/sdk/typescript/src/transport/batch.ts#L53-L54),
[send failure](https://github.com/josedab/agenttrace/blob/1100b45b7fb17c54c77ce2104a8e03ddb567ccd9/sdk/typescript/src/transport/batch.ts#L71-L76)
and [timer guard](https://github.com/josedab/agenttrace/blob/1100b45b7fb17c54c77ce2104a8e03ddb567ccd9/sdk/typescript/src/transport/batch.ts#L102-L103).
The original assumes TypeScript timers, HttpTransport and BatchEvent.
This implementation keeps the JVM client and Miniforge event format.

## Checklist

- [x] Compare against the unchanged baseline and check recursive delivery
- [ ] Verify independent hosted comparison, current review and CI
- [ ] Confirm the signed catalog adoption
