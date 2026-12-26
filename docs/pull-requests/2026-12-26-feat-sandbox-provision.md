<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Authorize one standalone environment acquisition

## Overview

Give the trusted Sandbox service a way to issue a nondelegable provision
grant for a queued human request. Check the same intent at claim and launch.
Keep workflow identities and delegated provision outside this path.

## Motivation

An operation ID lets a reader find a request. It cannot give a new login
the authority of the login that requested it. A lost acquisition reply
also cannot establish that the provider did nothing.

## Changes in Detail

- Recover the original intent from the pinned admission ledger. Require
  the same principal, session, objects, plan, policy and relationship
  revisions. Bind environment run and task IDs to the standalone attempt.
- Reserve one grant ID against the operation before registering the root.
  Keep the target, request and correlation in the signed proposal. Verify that the signed decision
  covers this operation and the exact recorded proposal.
  Reject expired, revoked, delegable or substituted authority.
- Serialize the effect by operation. Check live permissions and grant
  under the admission lock at both claim and synchronous provider handoff.
  Check the lease against the actual target, tenant, run, task, generation
  and correlation. The provider owns the environment UID.
- Resolve an uncertain handoff only with trusted independent evidence of
  that acquisition. A missing observation never permits a second start.

## Testing Plan

Substitute sessions and task IDs, withdraw relations, expire or revoke the
grant and change the destination after claim. Lose a response, reopen
the ledger and reconcile against both foreign and matching observations.
Check that the provider saw at most one launch. Run focused tests, Polylith,
lint and the full test plan.

## Deployment Plan

Keep the private file ledger, effect store and runtime key under a single
service owner. Bind all three to the same protected installation. Share
the admission gate and drain it before maintenance. Keep the grant store
private and configure an absolute path under trusted parents. Only the
trusted service may supply the ports, clock, inspection callback, policy
decision and resolved plan. Hold the service authorization
boundary through each callback. Recheck the current plan, limits, isolation,
destination and stop state. Never publish grants or raw effect records.

A partial preparation can leave an operation pinned without a usable grant.
Stop and reconcile without replacing its pin. After a possible handoff,
fence access until the provider outcome is known. Keep cleanup separately
authorized. Roll back by stopping admission and preserving records and keys.
No live provider or delegated provisioning is enabled.

## Related Issues/PRs

- [Authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Standalone admission](https://github.com/miniforge-ai/miniforge/pull/3450)
- [Execution boundary](../../specs/normative/N16-sandbox.md#3-authority-at-the-execution-boundary)

## Checklist

- [x] Keep standalone provision scoped to the original human and session.
- [x] Refuse dispatch after authority changes or an uncertain handoff.
- [x] Leave independent approval, delegation and live qualification open.
