<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Reconcile a claimed reset or clone

## Overview

Advance a local data operation after an independent observer confirms
the exact result. These lifecycle functions have API surface class 1.

## Motivation

An authorization decision reserves a single attempt. It cannot report
whether the provider applied the change. A worker recovering a lost
reply needs evidence and the original request before it can report a
successful or failed verification.

## Changes in Detail

Reopen the signed operation under the service lock. Require the
published request and allow decision, check current permissions and
lease again after observation, and reject clock regression.
Require the original allocation for a reset. For a clone, check
the destination project and independent lease, task, run and resource
identity. Retain the source and destination on the operation stream.

Record verification start, evidence and outcome in separate revisions.
Reconstruct each prior event with the protected observation before
advancing. Retrying a step can confirm only the original result.

## Testing Plan

Try a different operation, attempt, tenant, digest, allocation and
result. Lose access while the observer is running and roll back the
clock. Retry each transition and replay admission after completion.
Confirm a failed reset stays failed, a verified clone names its own
target, and neither action can claim a second attempt.

## Deployment Plan

Use independent observation and protected persistent evidence.
Require live rights for both objects and a trusted verifier that
checks actual application state, isolation, credentials, storage and
the target lease. Keep access closed while outcomes remain unknown.
A journal entry alone cannot authorize execution or open a preview.
To roll back, stop the worker and preserve both ledgers and evidence
for reconciliation. Do not replay the submission.

## Related Issues/PRs

- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Single attempt](https://github.com/miniforge-ai/miniforge/pull/3779)

## Checklist

- [x] Recheck live authority and the immutable observation.
- [x] Keep verification, access and cleanup independent.
