<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(control-plane) Resume a verified checkpoint under a fresh attempt

## Overview

Continue a paused workflow under the same signed identity with a new owner and an authenticated resume receipt.

## Motivation

A verified checkpoint can describe a superseded attempt. An ownership transfer alone cannot establish
which data was restored or whether the journal recorded the change.

## Changes in Detail

Require a qualified controller, a pinned subject, matching active ownership and a selected generation.
Check the protected history, policy and reconstructed state before consuming the authorization.
Fence the old owner and recheck the selection under dispatch exclusion. Append and retain the next
resume receipt before the host can hand off work. For phase events the signed `:checkpoint/reference`
identifies the selected generation and digest. This optional field uses N3 minor version 1.2.0.
When no phase applies, N3 section 3.21 requires 1.1.0. Include both identifiers in the signed
message for this form. Retain the structured reference with either receipt, independent of its display text.
Keep storage locks through preparation and handoff even when the caller is interrupted or times out.

## Testing Plan

Use local test custody, native authority and a durable journal. Exercise tampering, old attempts,
conflicting modes, revoked policy, lost acknowledgment and stop. Reopen the journal across attempts.
Mutate the generation and digest while preserving the phase fields. Race withdrawal against a writer.

## Deployment Plan

Only a controller holding checkpoint and history exclusion may call this interface. The host supplies
qualified storage, input and machine validation, effect reconciliation, live policy and a guarded handoff.
This slice covers ordinary continuation of a paused run by a successor. Keep rewind, terminal recovery
and unsupported deployments closed.

## Related Issues/PRs

Based on main after #3191 and #3193 under #2859. Uses the #3094 launch guard.

## Checklist

- [x] Preserve subject and event sequence across ownership transfer.
- [x] Never derive current authority from a signed historical receipt.
