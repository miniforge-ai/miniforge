<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(event-stream): let a resumed run continue its sequence numbers

## Overview

Adds `continue-sequence!` to the event-stream interface. It sets a
workflow's next sequence number on a stream to one past the highest number
in that run's saved events. It never lowers the stream's own counter.

## Motivation

N3 §3.21: a resumed workflow continues the sequence of its original run, and
sequence numbers must not reset. `mf resume` builds a new event stream, and
a new stream numbers each workflow from 0. So when a run resumes under its
own id, every event the resume publishes reuses a number the run already
has.

Copilot found this on #2553, which adds the `:workflow/resumed` event to
`mf resume`. The reset was there before that PR: every event of an in-place
resume starts at 0. The event stream had no way to start a run's counter
anywhere else. This PR adds that, and #2553 calls it.

## Changes in Detail

1. `event_stream/core.clj`: `continue-sequence!` takes the stream, the
   workflow id and the run's saved events. It reads the integer
   `:event/sequence-number` values, ignores events without one, and raises
   the stream's counter for that id to one past the highest. Duplicate
   numbers left by earlier resets do not matter: the highest one wins.
2. `event_stream/interface/stream.clj` and `event_stream/interface.clj`:
   expose it.
3. The counter is keyed by the id value as given, the same as the
   constructors that reserve numbers. The docstring says to pass the value
   the run's events are built with.

## Testing Plan

1. New `sequence_continuation_test.clj`:
   1. Saved numbers 0, 2, 1, 0 → next is 3, and the next built event takes
      3. Another workflow on the same stream still starts at 0.
   2. No saved events, or none with an integer number → 0.
   3. A stream that already built 5 events for the run keeps 5 when the
      saved events stop at 1.
2. `core-test` and `interface-test` run with the new namespace: 62 tests,
   319 assertions, 0 failures.

## Deployment Plan

None. Nothing calls it until #2553.

## Related Issues/PRs

1. #2553: publishes `:workflow/resumed` on resume; calls this after it
   merges.

## Checklist

- [x] Tests added
- [x] Rules review against the pinned standards
- [ ] CI green
- [ ] Copilot review addressed
