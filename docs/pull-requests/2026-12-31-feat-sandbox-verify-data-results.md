<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Verify reset and clone history

## Overview

Check the complete operation history before showing a verified reset
or clone. The client uses API surface class 2.

## Motivation

An operation can reach a terminal state while a client is disconnected.
The client needs the original request, decision, attempt, evidence and
target to confirm which operation succeeded.

## Changes in Detail

Use the negotiated event limit and the expected history length for each
action. Confirm the state changes in order. Require the same attempt
and a successful observation for the installed orders check. For a
clone, distinguish the source from the assigned environment. For a
reset, require the original target throughout.

## Testing Plan

Resume both operations through the enrolled client. Replace the result,
check identifier, action, source, target, decision, attempt and final
cursor in turn. Check that every substitution prevents verification.
Repeat the verified create cases and the read-only inventory checks.

## Deployment Plan

Use the existing read routes and keep live access checks independent.
An incomplete history requires resynchronization or reconciliation.
Never resubmit a mutation while verifying a result. To roll back,
restore the previous client and retain all operation records.

## Related Issues/PRs

- [Sandbox delivery](https://github.com/miniforge-ai/miniforge/issues/3162)
- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Verify both action histories.
- [x] Refuse altered or incomplete evidence.
