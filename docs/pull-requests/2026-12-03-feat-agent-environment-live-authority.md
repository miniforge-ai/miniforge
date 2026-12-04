<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment): only the acquiring principal, under a live grant

## Overview

For issue #2507's agency-control rows. Every call on an acquired environment now has to come from
the principal that acquired it. Exec, copy and export also need the grant that authorized the
acquire to still authorize it at the moment they run. It is read from a trusted grant authority rather
than from anything the caller holds. A refusal reaches no provider.

API surface class 1: in-process EDN.

## Layer

Application: the lifecycle's leased calls and acquire. Base branch: `main`. Depends on nothing
open.

## Motivation

The leased-call path checked the tenant, the lease and the entry's state, but not who was calling
or whether their authority still held. Issue #2507 asks for three things:

1. Another principal of the same tenant holding a copied lease is denied before dispatch.
2. A grant revoked after acquisition stops exec, copy and export, including a call queued before
   the revocation, with zero forbidden provider calls.
3. The trusted layer performing each check is declared, and nothing below it can be reached around
   it.

## Changes in Detail

1. `lease/reserve` and `controller/claim!` record the id of the grant that authorized the acquire
   on the ledger entry (`:entry/grant-id`). acquire and reconcile pass it through. An entry
   adopted by reconcile keeps the id of its reservation.
2. `controller/create` takes a required `:current-grant` port: `(current-grant grant-id)` returns
   that grant as it stands now (revocation included), nil when absent, or an anomaly.
   `(partial execution-grant/current dir)` over a grant store directory fits it.
3. `admission`:
   1. `principal-refusal`: the acting principal must be the request's, as the ledger entry records
      it.
   2. `operation-effects`: the effect class each leased operation is rechecked against. Exec, copy
      and export run under the provision grant that created the environment. Readiness, cancel and
      release are absent, so work can still be stopped after a revocation.
   3. `grant-refusal` takes the effect class; acquire passes `provision-effect`.
4. `lifecycle/leased`, after the tenant check:
   1. the lease, state and principal checks (`support/call-refusal`), for every leased call,
      readiness, cancel and release included;
   2. for operations with an effect class, the live grant check through `support/authority-refusal`.
      An authority that cannot answer is `grant-unavailable` (`:unavailable`);
   3. After a grant lookup, the entry is read and checked again before dispatch.
      A cancel or release that lands while the lookup blocks refuses the call.
5. The conformance fixture `provision-grant` records each grant it issues in the world's grant
   authority, and takes optional constraints.
6. New reasons `foreign-principal` (`:unauthorized`) and `grant-unavailable` (`:unavailable`), with
   messages.
7. Interface docstrings state which checks each call runs, and that the controller is the layer that
   checks authority; providers check none.

## Design Notes

The principal is read from the ledger entry's stored request, never from the lease, which a caller
can copy. The grant is looked up by the id the ledger recorded, never taken from the caller.
A stale copy of a revoked grant cannot pass.

Rechecks consume nothing: `authorize` compares one use per call against `:constraint/max-count`, so
a single-use grant authorizes every later call. A test pins it.

The principal check sits in the path release and cancel share, so another principal of the tenant
cannot release or cancel either. That matches the tenant check's scope today. Cancel and release
need no live grant, so a principal whose grant was revoked can still stop and remove its work.

No interface signature changes: the grant is found through the ledger, so callers pass nothing new.
`agent-worker` uses only the `Lease` schema and is unaffected.

A call already dispatched when its grant is revoked runs to completion; stopping it is `cancel!`.

The grant lookup can block, so the entry is read again afterwards. The lease, state and principal checks run on that read.
The existing window remains between the last ledger read and the provider call.
A cancel that lands inside it does not stop that one call. Closing it
needs admission recorded in the ledger, where cancel can see it; this change does not widen it.

A duplicate acquire returns the existing lease and leaves its recorded grant id unchanged.
A fresh grant does not revive an environment whose grant was revoked. Release it and acquire again.
An entry written before this change records no grant id; exec, copy and export on it are refused
as `grant-absent`.

## Testing Plan

1. `authority_test`, against a fake provider that counts its calls:
   1. Another principal of the same tenant holds the lease. Exec, write, read, export, readiness, cancel and release are
     refused as `foreign-principal` without provider calls.
      The acquiring principal's exec runs.
   2. the acquire's grant revoked: exec, write, read, export, and a call queued before the
      revocation, all refused as `grant-inactive` with no provider call. Cancel and release still
      applied;
   3. a single-use grant: the entry records its id, and two execs both run;
   4. a grant authority that cannot answer: exec refused as `grant-unavailable`, `:unavailable`,
      with no provider call;
   5. an exec paused inside its grant lookup while a cancel completes: once resumed, refused as
      `environment-cancelled`, with no exec dispatched.
2. The existing suite, conformance included, runs with the fixtures' grant authority: 118 tests,
   452 assertions in the component.
3. Mutation checks each fail tests. Removing the principal check causes nine failures.
   Never refusing the live grant causes six failures.
   Reading an unreadable authority as no grant causes one, as does putting cancel under the grant check.
   Omitting the re-read after lookup causes two.
4. clj-kondo and stratum-lint are clean; pre-commit passed on every commit.

Fake-provider evidence only. Receipts stay `:profile/unqualified`.

## Deployment Plan

Nothing deploys. The component is opt-in. A controller now needs `:current-grant`.

## Related Issues/PRs

Issue #2507, agency-control rows; parent tracker issue #2439. Coordinated with the session that
owns issue #2506's ledger work; its PR #2541 touched none of these functions and has merged.

## Checklist

- [x] Principal check on every leased call, from the ledger entry
- [x] Live grant recheck for exec, copy and export, through a trusted grant authority
- [x] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
