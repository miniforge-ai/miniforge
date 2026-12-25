<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(events): a subscriber's broken filter fails only that subscriber

**Branch:** `fix/event-filter-fails-only-its-subscriber`
**Base:** `mf/modify-step-monitor-loop-in-monitorloopc-c6675e12` (#3355), then `main`

## Overview

A subscriber's filter that throws is now logged, as a callback that throws already
was. The publisher and the other subscribers carry on.

## Motivation

Two event buses take a callback and an optional filter from each subscriber: the PR
lifecycle's (`pr-lifecycle.events/publish!`) and the event stream's
(`event-stream.core/deliver-to-subscriber!`). Both ran the callback inside a `try` and
the filter outside it. A filter that threw failed whatever was publishing.

Copilot found one effect in its review of #3355: the PR monitor saves how far it has
read a PR's comments and then publishes events, so a throwing filter there would lose
the comments of that poll.

Nothing on main can set this off today. No code subscribes to the PR lifecycle's bus,
and the filters given to the event stream only compare values.

## Changes in Detail

1. Both buses run the filter inside the same `try` as the callback.
2. The PR lifecycle's bus does it in a new function, `notify!`. An interrupt or a JVM
   error behind a subscriber's exception is thrown on, as the monitor loop does since
   #3355. The bus used to log it and lose the interrupt. `notify!` keeps a plain `try`,
   as the event stream does: `try+` never returns from an exception whose causes form
   a cycle.
3. Both log messages move to their component's `system.edn`, and say "subscriber"
   because either function may have thrown.
4. The event stream keeps its own rule for interrupts: log, then set the thread's
   interrupt again.
5. #3355's test of a monitor that fails while starting used a throwing filter. It now
   uses a callback that fails with a JVM error, which still ends the loop, and it stubs
   the poller, so it fails instead of polling when the error is swallowed.

## Testing Plan

1. `events_test.clj`: given a subscriber whose callback or filter throws, the error is
   logged with its subscriber, the other subscriber gets the event, and `publish!`
   returns it. Given one that fails with an interrupt or a JVM error, that is thrown on.
   Given an exception whose causes form a cycle, `publish!` still returns.
2. `publish_helpers_test.clj`: a filter that throws does not leave
   `deliver-to-subscriber!`, its subscriber is logged as failed, and the callback does
   not run.
3. Ten deliberate breakages each fail a test.
4. These tests pass under Babashka. CI runs them on the JVM.

## Deployment Plan

Merge after #3355. There is nothing to migrate.

## Related Issues/PRs

1. #3355: the review that found this.

## Checklist

- [x] Both buses isolate a filter that throws
- [x] Interrupts and JVM errors are not swallowed by the PR lifecycle's bus
- [x] Tests for both buses
