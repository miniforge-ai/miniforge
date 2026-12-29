<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Confirm the provision decision and first transition

## Overview

Record the standalone controller’s confirmed allow decision before it enters provisioning.

## Motivation

A restart can lose an acknowledgment at either write. A controller must recover the original
observation without advancing a denied or unrelated request.

## Changes in Detail

The API surface class 1 operations accept original admission facts, a stable opaque attempt UUID
and service time under the controller fence. Record the allow observation only after confirming
the signed envelope whose ID is the operation ID. The decision occupies position two. It leaves
the snapshot at revision one. Check that exact decision and the original request before entering
provisioning at position three and revision two.

When confirming the latest write, reuse the stored time and reproduce the event identity.
Reject clock rollback, an alternate attempt, expired history or unexpected progress.

## Testing Plan

Exercise lost acknowledgments, storage refusal, a denial, conflicting facts, changed attempts
and later steps with the signed file journal. Run focused tests, Polylith and the stable suite.

## Deployment Plan

Serialize decisions and updates with current authorization. Preserve the original attempt.
Recheck effect ownership and live grants before dispatch. A journal receipt cannot authorize
a launch. Reconcile uncertain effects independently. Retain the ledger on rollback.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Create progress](https://github.com/miniforge-ai/miniforge/pull/3556)
- [Standalone provision](https://github.com/miniforge-ai/miniforge/pull/3487)

## Checklist

- [x] Preserve the existing event schema and operation snapshot.
- [x] Keep credentials and grant material out of observations.
