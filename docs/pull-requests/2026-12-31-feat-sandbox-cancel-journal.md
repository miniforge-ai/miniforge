<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm cancellation admission independently

## Overview

Record the cancellation request and its decision in their own signed
operation history. The service interface remains in API surface class 1.

## Motivation

A controller can observe a durable stop request before the operator
receives the reply. The request must still block dispatch. An authorized
retry needs the original operation ID and the original decision.

## Changes in Detail

Use the accepted intent, decision and time to reconstruct both events.
Confirm each persisted event under the service lock. Read the cancellation
only after checking current visibility on the target and the original
request. A read never completes a partial write. Leave the target's state
unchanged until the controller can establish the actual outcome.

## Testing Plan

Lose the response after each event. Reopen the register, withdraw access
and check that a denied retry leaves it unchanged. Retry with read access
and confirm the same two events without invoking control again. Simulate
an acknowledgment without the stored decision. Confirm that a read-only
actor needs no control callback.

## Deployment Plan

Use the pinned journal and service lock from the cancellation register.
Keep this interface internal while containment and terminal reconciliation
are pending. Admission alone supplies no proof of cleanup. To roll back,
stop accepting new requests and retain the register and both histories.
Keep dispatch blocked for any unresolved stop request.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Cancellation register](https://github.com/miniforge-ai/miniforge/pull/3791)

## Checklist

- [x] Preserve one durable stop request after response loss.
- [x] Require current visibility and both events on read.
- [x] Leave containment and cleanup decisions independent.
