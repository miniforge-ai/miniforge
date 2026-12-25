<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(N11-delta-2): missing gateway evidence and the server-sent event bound

## Overview

Two additions to N11-delta-2 §5.8, the model gateway, which #3315 specified:

1. §5.8.10: when release cannot read the gateway's request lines whole, it still removes the sidecar and
   records `:evidence/model-gateway-unavailable` with the reason, never an empty `:evidence/model-gateway`.
2. §5.8.7 item 4: an event's size, which the 1 MiB bound limits, is its bytes without line terminators.

## Motivation

1. §5.8.10 said only that release reads the lines and records them. It did not say what release records when
   the read fails. An empty list would read as a run that made no model calls, so the evidence would fail
   open. The runner fails past its capture limit and drops the output, so the lines are either whole or
   missing. #3348 implements the marker.
2. §5.8.7 bounded "the bytes of the current event" without saying whether its line terminators count. An
   implementation that counts the terminators gives an event at the bound a different outcome with CRLF than
   with LF. One that counts the bytes it holds when a read ends can also differ by where the upstream split its
   reads. That outcome can be neither tested nor reproduced. Counting the bytes without line terminators makes
   it one outcome per event. #3329 implements the definition.

## Changes in Detail

1. §5.8.7 item 4: the definition of an event's size.
2. §5.8.10: the unavailable marker, when it applies (no sidecar holds the ownership id, or the read fails, times
   out or passes the runner's capture limit), and that its reason holds none of the runtime's stderr, which can
   carry the sidecar's own.
3. §9: the evidence key `:evidence/model-gateway-unavailable`.
4. Conformance: N11D2.EG.49 for the marker.
5. Test Obligations 47 (unreadable logs) and 48 (one outcome per event at the bound, whatever the split and the
   terminator).
6. The date.

## Testing Plan

Docs only. markdownlint passes. Each claim was checked against the code:

1. The runner past its capture limit: `exited-text-result` in `oci-cli/process` stops the process tree and
   returns the output-limit exit code with no output, as `runtime-runners-stop-a-child-past-the-capture-limit-test`
   checks.
2. `podman logs` writes the container's stderr to its own stderr, so a reason that copied the runtime's stderr
   could carry the sidecar's output.

## Deployment Plan

None. #3348 and #3329 implement it.

## Related Issues/PRs

1. #3315, the N11-delta-2 model gateway spec, merged.
2. #3348, the sidecar's start and release, which records the marker.
3. #3329, the relay, which bounds server-sent events.

## Checklist

- [x] Every claim checked against the code
- [x] markdownlint
- [ ] Every Copilot finding fixed or answered
