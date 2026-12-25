<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(event-stream): bound fleet delivery and drain quiet batches

## Overview

Send a partial batch when its deadline expires. Keep full batches synchronous.
Let shutdown signal the current batch and wait within its remaining time.

## Motivation

[The baseline](https://github.com/miniforge-ai/miniforge/commit/b6214ad7986e46582632997290f10d55efbc4329)
checks elapsed time only on arrival. A final event can wait indefinitely.
A naive timer could also start a second request while the first is still pending.
In the [earlier proposal](https://github.com/miniforge-ai/miniforge/commit/3f8433cb0ba3684653c6573d9664761eabdf8486),
a client publishing on every POST could generate requests indefinitely.

## Changes in detail

- Arm one alarm when a batch starts. A Java 21 virtual thread waits for it.
  A full batch claims the send and disarms the alarm. A rejected schedule
  triggers a synchronous send. Stale alarms cannot claim a different batch.
- Serialize delivery per sink. A stalled POST holds back publishers.
  Allow one follow-up batch for events the client emits during a POST.
  Report overflow and any events emitted by that follow-up as a drain
  failure. This bounds a feedback loop without holding the sender forever.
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

I ran `ai.miniforge.event-stream.fleet-delivery-test` via
`clojure -Srepro -M:dev:test` with the same file on both revisions.
The baseline failed 12 of 18 assertions. The candidate passed all 18.
Both ran four tests with no errors.
A controlled clock fires the first deadline without a second event.
The HTTP stub checks payloads, stalled shutdown, bounded feedback and failure
reporting. These tests do not measure network latency or remote delivery.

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
