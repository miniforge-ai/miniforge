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

Select the action from the trusted admission before replay.
Use the negotiated event limit and the expected history length for each
action. Confirm the state changes in order. Require the same attempt
and a successful observation for the installed orders check. For a
clone, distinguish the source from the assigned environment. For a
reset, require the original target throughout. Compare the source,
target, request, digest, policy and relation revisions, attempt,
evidence and verifier against a
separately authenticated receipt for this operation and service.

## Testing Plan

Resume both operations through the enrolled client. Replace the result,
check identifier, action, source, target, decision, attempt and final
cursor in turn. Substitute the same incorrect source on every clone
event. Replace the evidence and verifier with well-formed UUIDs. Check that every substitution prevents verification.
Report a create in place of a reset or clone. Interrupt receipt lookup
and change a well-formed revision. Check recovery without a lookup.
Repeat the verified create cases and the read-only inventory checks.

## Deployment Plan

Use the existing read routes and keep live access checks independent.
Supply the protected receipt lookup through `:action-receipt!`, keyed
by the service pins and operation UUID. All three actions require
independent confirmation of the original action. Reset and clone
also require the independently authenticated final observation.
Never derive this record from the replay being checked. Without it
the client reports uncertainty and preserves cursor and position.
If a complete reset or clone replay disagrees with the receipt, preserve
the matching snapshot and replay position and cursor for recovery.
An inconsistent replay cursor cannot establish that recovery point.
In that case keep only the operation ID and read status again.
The installed CLI records a validated create acceptance in a new
owner-only file under the protected installation root. It binds the
operation to the operator, tenant, target, caller and credential file.
Keep that root private and stable for the whole command. Reopening
the receipt selects the create verifier. A complete seven-event
history is still required. A missing, altered or unreadable receipt
keeps the operation uncertain. Before submitting a create, require
a writable installation directory, a successful sync through its
ancestors and a hard link between two disposable names inside it.
A failed probe prevents submission. A later filesystem failure still
leaves the outcome uncertain. Use the operation ID in the error details
to check status. Recover acceptance with the original key and request.
Force the complete temporary file before creating
the final link. Preserve the original failure if cleanup also fails.
Confirm the published file and directory entries before acknowledgment
and again when reading the receipt for verification.
An identical retry can finish removal of the staging link after a
crash. Never replace a conflicting record.
For an older create without a receipt, recover the original acceptance
with the same authorized idempotency key and unchanged request.
The CLI still needs independent observations for reset and clone.
An incomplete history requires resynchronization or reconciliation.
Never resubmit a mutation while verifying a result. To roll back,
restore the previous client and retain all operation records.

## Related Issues/PRs

- [Sandbox delivery](https://github.com/miniforge-ai/miniforge/issues/3162)
- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Verify both action histories.
- [x] Refuse altered or incomplete evidence.
