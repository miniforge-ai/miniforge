<!--
  Title: Miniforge.ai
  Subtitle: An agentic SDLC / fleet-control platform
  Author: Christopher Lester
  Line: Founder, Miniforge.ai (project)
  Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
-->

# fix(reliability): Preserve the order of dependency evidence

## Overview

The reliability engine calculates the next state once. A separate namespace
publishes events in the original order.

## Motivation

Applying all incidents before all recoveries lets an earlier probe erase
a failure that ended the same run.

## Changes in Detail

Probe start is the conservative cutoff. Only earlier, retryable observations
of the matching provider may clear. First success creates no row. Untagged
direct recovery calls retain their former behavior. Across cycles, the engine
projects the newest observations up to the configured window size.
It keeps a bounded reserve of displaced failures a probe cannot clear.
Private cutoffs suppress late deliveries even after an initial success.
The projector owns thresholds and status precedence.

The engine ignores checks with invalid start or completion times. When
an incident has no usable observation time, the cycle clock supplies one.
An update carries the full projection when failures remain below threshold.
The recovery handler resets the count and keeps the previous observation.
When that observation changes in the same cycle, a full update carries it.

## Testing Plan

Run dependency-batch-test, engine-test, dependency-health-test, sli-test
and degradation-test. Exercise a tie, delayed probe, initial success and
a later valid recovery. Check the CLI path with the subscriber change.
Confirm malformed probe times cannot clear an incident or abort a cycle.

## Deployment Plan

Merge into main after [terminal attribution](https://github.com/miniforge-ai/miniforge/pull/3751)
and before the subscriber starts recording probes. The manager continues to
evaluate budgets alone.

## Related Issues/PRs

[PR #3633](https://github.com/miniforge-ai/miniforge/pull/3633) identified the missing feed.

## Checklist

- [x] Check the publication order and the existing explicit recovery API.
- [x] Exercise delayed, mismatched and malformed checks at the engine boundary.
