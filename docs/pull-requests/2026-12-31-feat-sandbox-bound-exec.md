<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm private input on the original workload

## Overview

Add an opt-in execution method to the class 1 agent environment API.
Require the original workload UID, a live lease, current execution
authority and an absolute expiry. Keep ordinary execution unchanged.

## Motivation

The orders adapter supplies a private proof with each request.
Kubernetes opens an execution channel by name. That name can refer to
a replacement pod after an earlier inventory read. Setup can also use
up the time available for a write.

## Changes in Detail

Compare the caller's pin with the UID recorded at acquisition. Use the
earlier of the caller's deadline and the lease expiry. Carry a single
monotonic budget through endpoint discovery, namespace and pod reads,
channel setup and execution.

Before opening the channel, verify the pod and namespace. The remote
process signals readiness and waits for an acknowledgment. Check both
identities again through the pinned endpoint while that channel is
open. Only then release the acknowledgment and application input.
Write one frame to an empty process pipe. Limit the acknowledgement
and payload together to 512 bytes so even a stalled reader needs no
second write. Larger requests fail before any input is written. The
fake provider supports an injected clock and cancels a blocked callback.
A failed check stops the exchange. Treat an unknown end conservatively.

## Testing Plan

Exercise wrong or missing UID, another principal, time spent in setup,
expiry after channel establishment and a replacement pod. Check that
the approval callback refuses a malformed greeting, a failed check and
an exception. Write 256 KiB of diagnostics before the greeting. Verify
that the exchange completes under the limit and stops on overflow.
Simulate overflow while waiting for readiness, checking identity and
preparing the input. Confirm no frame is released during stop grace.
Check both sides of the 509-byte payload limit, a stalled reader,
an expired fake call and a blocked fake driver. Run the two timed
lease checks in the agent-environments project integration suite. On timeout and caller
interruption, hold a driver active after cancellation and check that
the controller retains the admission until it can confirm the stop. Verify a valid exchange and withdrawal before retry.

## Deployment Plan

Only the private adapter opts in. Use the built-in runner or a trusted
runner implementing the same input protocol. Require a POSIX shell in
the workload. A provider without the protocol cannot receive the input.
On rollback stop private delivery and reconcile outstanding attempts
before reverting the adapter and then the provider. Never retry an
uncertain write through ordinary execution.

## Related Issues/PRs

- [Local Sandbox lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Orders application delivery](https://github.com/miniforge-ai/miniforge/pull/3793)

## Checklist

- [x] Check the UID on the established channel.
- [x] Bound setup and execution by the same deadline.
- [x] Preserve the existing execution path and provider interface.
