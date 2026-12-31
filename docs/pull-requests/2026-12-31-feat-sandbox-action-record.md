<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Retain local reset and clone requests

## Overview

Keep one signed request per tenant, caller, action and key. Return
the operation ID only after checking current visibility. This internal
API performs no provider work.

## Motivation

A successful reset changes the revision that protected the request.
A client that loses the response must still recover its operation
without resetting twice.

## Changes in Detail

Check the authorized original before checking the current revision.
Compare typed requests, including their lease fields and destination.
Bind each decision to the actor, controlling person, session and plan.
Require the original store and signature for recovery.

For a new request, verify the current revision and active lease.
Require a separate decision on the complete proposal, including the
destination. Store the request, correlation, first attempt, plan digest,
policy revisions and operation identity before reporting the ID.

## Testing Plan

Repeat a request after a revision change and without the original
row. Change the lease, revision, destination, session and signing key.
Remove read permission and confirm the handler hides conflicts.
Check that recovery never calls the provider or repeats admission.

## Deployment Plan

No route is enabled. Use a private, pinned file ledger under the
authority lock. Supply a current local human and trusted plan digest.
Check access to the operation and referenced objects on every read.
Authorize source, destination and dataset use separately. Protect the
ledger against removal and rollback. Confirm journal publication before
responding to clients. Recheck authority at dispatch and reconcile
uncertain effects independently. To roll back, stop new requests and
retain existing records and keys for recovery.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Check visibility before a conflict.
- [x] Preserve the original request.
- [x] Keep dispatch separate.
