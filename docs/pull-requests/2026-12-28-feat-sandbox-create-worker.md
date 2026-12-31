<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Acquire a lease for one admitted create

## Overview

Connect the local operation journal to standalone provision through
trusted launch and observation callbacks. Keep the worker in the opt-in service.

## Motivation

A lost response can leave an active lease. A second allocation could
spend the same approval twice. Recovery must identify the first allocation
without restoring authority to a caller who has lost access.

## Changes in Detail

The API surface class 1 worker resolves the original scope from the admission.
Keep the original admission time even if the journal first becomes available
later. Record the decision before claim. Only a claimed attempt can
enter provisioning. Confirm that transition before handing off to the
provider. A pre-claim refusal leaves the original request admitted.
Recheck current authority under the service lock at handoff. Keep the
original identifier mapping while the issuer confirms the stored intent
and current permissions. This allows dispatch with one store permit.

Under operation ownership retain the original facts, grant ID and journal
identity in protected admission storage before publishing the proposal.
Retries cannot switch between legacy and worker dispatch. Only the matching
worker can use that marker. On restart supply the operation ID. Recheck the
confirmed marker, root, proposal and grant ID under operation ownership.
A committing effect with an intact signed two-event journal prefix could
not have been submitted. Record this evidence durably. After the launch
transition require an independent match or leave the outcome pending.
This internal recovery does not require or restore the original caller's access.

Release operation ownership before taking the service lock to publish the
result. Leave uncertain outcomes open for reconciliation. Propagate
fatal callback errors and restore interruptions after releasing ownership.

## Testing Plan

Exercise stopped operations, policy changes, session replacement and expiry.
Delay the initial journal write and compare the event with the original
request time. Simulate lost journal acknowledgments and a lost provider reply. Check
recovery against the original admission, with no second launch.

## Deployment Plan

Supply the same lock used by the service, current authorization and a
trusted plan resolver. Keep this worker disconnected until a provider
adapter can submit under the fence and wait outside it. Protect the grant and lease directories. Reconcile
unknown results before retrying. The worker stops at acquisition.
Only separate verification can establish readiness. Stop dispatch and
retain pending operations and leases for recovery on rollback.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Admission](https://github.com/miniforge-ai/miniforge/pull/3563)
- [Lease confirmation](https://github.com/miniforge-ai/miniforge/pull/3616)
- [Recovery](https://github.com/miniforge-ai/miniforge/pull/3571)
- [Acquisition journal](https://github.com/miniforge-ai/miniforge/pull/3572)

## Checklist

- [x] Keep handoff under the service lock.
- [x] Check the controller with private file stores and a test provider.
