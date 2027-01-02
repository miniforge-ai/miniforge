<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(phase-opsv): verify exact recovery receipts

## Overview

Internal class 1 domain checks for N7 §5.5 and §6.3. Determine whether a
trusted recovery transaction matches its operation and admitted plan.

## Motivation

An effect ID and a matching request digest cannot establish which
operation ran. Even a consistent digest can describe the wrong request
path, method or body. A later observation can have a different resource
version without changing the identity of the owned Pod.

## Changes in Detail

Reuse the execution grant profile to check class, identity and typed
staging proposal. Require a successful transaction with explicit grant
authority. Compare its plan, target, verification and payload bindings.
Rebuild the canonical request with the recorded revision. Use the Pod UID
observed at quiescence for load receipts. Preserve fresh preconditions
and readiness checks for live dispatch.

The caller supplies the admitted plan, trusted ownership observation and
audited transaction. These checks cannot authenticate arbitrary input,
establish revision freshness, authorize another effect or prove termination.

## Testing Plan

Check all five staging operation profiles. Exercise real local stop,
cleanup and restoration transactions with simulated provider responses.
Alter the workflow, verification, comparison, name and UID independently.
Change a path, remove a body, change the method or substitute nil or blank
revisions. Recompute the digest in each case. Reject all 15 requests and
admit later versions of the same Pod for historical correlation only.

## Deployment Plan

No new permissions, live effects or change to storage qualification.
The caller that composes verified recovery is a separate change.

## Related Issues/PRs

Builds on [exact load recovery](https://github.com/miniforge-ai/miniforge/pull/2499).

## Checklist

- [ ] Validate both runtimes and failure paths.
- [ ] Verify applicable standards and scope.
- [ ] Pass hosted CI and both current-head reviews.
