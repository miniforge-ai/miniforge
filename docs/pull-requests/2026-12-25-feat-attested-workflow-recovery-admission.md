<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow-identity) Admit a distinct run from a terminal checkpoint

## Overview

A qualified controller can issue a new governed identity for an explicitly approved checkpoint recovery.

## Motivation

Recovery needs a durable link to the source and its exact checkpoint. A stopped run must remain terminal.
A caller with a historical receipt cannot supply the new identity or choose its constraints.

## Changes in Detail

Resolve the operator's approval in the protected domain. Verify the source admission, all retained inputs,
and the current authenticated generation. Pin the authorization, source ID, identity digest, checkpoint
digest and destination ID. Preserve the original principal and constraints. Reserve the destination
before the final authorization check and one-time consumption. Verify both signed envelopes against the
approved lineage before publication. A failed or uncertain consumption leaves the UUID unavailable.

## Testing Plan

Use a local file ledger, memory custody and protected test ports. Exercise wrong actors, mismatched
permissions, missing custody, superseded checkpoints and revocation after reservation. Confirm that
ordinary admission still rejects supplied lineage and that the source identity and selection are unchanged.

## Deployment Plan

Keep unqualified hosts closed. The trusted host must provide exclusion, safe state verification, terminal
fencing, containment, reconciliation and atomic permission consumption. This change grants no workload
authority. Restore only through a separately qualified clean machine and a new capsule and attempt.

## Related Issues/PRs

N1 section 2.34 and N2 checkpoint delta section 11 in #2859. Uses #3096 and #3193.

## Checklist

- [x] Derive the successor from the retained signed source.
- [x] Consume recovery approval before signing.
- [x] Preserve the source's terminal fence and history.
