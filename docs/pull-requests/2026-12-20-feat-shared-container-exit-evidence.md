<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Verify container exits against a signed task capsule

## Overview

Move the existing agent environment container check into kubernetes-target
and use it in the N11 §4.4 signed capsule path.

## Motivation

A Pod deletion response does not prove its containers stopped. An agent
environment and a task capsule have different ownership proofs and
workload names but need the same current container evidence.

## Changes in detail

Keep lease, placement and Pod UID validation in the environment provider.
Pass the required workload name and string-keyed spec and status to the
shared predicate. Preserve the existing checks for distinct, complete
regular, init and ephemeral container exits and a terminal Pod phase.
Do not alias qualified extension keys to Kubernetes status fields.
Also reject a status ID that contradicts the current terminated state.
Missing top-level IDs remain supported; the terminated ID is mandatory.

The control plane verifies the signed reservation, current workflow attempt,
cluster, namespace, Job and Pod before reading task exit status. A successful
observation retains only the capsule ID, generation, Job and Pod UIDs and
observed Pod revision. It does not rule out sibling Pods, confirm Job
shutdown or confer authority to act.

## Testing plan

Use the existing provider tests and the new string-keyed Pod fixtures.
Check successful and failed terminal phases, stale status, ID mismatch,
missing containers, duplicate identities, replacement Pods and Jobs,
unsigned records, stale attempts and non-terminal observations.
Require CI and both current-head reviews.

## Deployment plan

No live action or configuration change. Contradictory evidence now stays
unconfirmed. Revert the component move and its caller together if needed.

## Related PRs

Stacked on the verified capsule dispatch branch for its shared test fixtures.
Uses the signed capsule identity introduced in #3157.

## Checklist

- [x] Preserve the existing environment identity boundary
- [x] Avoid a second implementation of current exit checks
- [ ] Public CI and both reviews
