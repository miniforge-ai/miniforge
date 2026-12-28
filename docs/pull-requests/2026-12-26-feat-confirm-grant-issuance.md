<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant) — Confirm a retained issuance before use

## Overview

Give trusted callers a way to recover the original grant after registration lost its acknowledgment.

## Motivation

A directory sync can fail after the grant becomes readable. A later lookup cannot establish whether
that name will survive a crash. Reissuing the grant could give a single operation two allocations.

## Changes in Detail

- Read the requested grant through the existing validated store boundary. Refuse missing and revoked grants.
- Force the issuance file and its ancestry. Read again and require the same full record, including revocation state.
- Keep ordinary reads and create-only registration unchanged. Never replace an issuance or clear a revocation.

## Testing Plan

Fail the directory sync after publication, then fail confirmation independently.
Retry under the admission lock. Change the grant or revoke it during confirmation and check refusal.
Run store and caller tests, Polylith, lint and the full test plan.

## Deployment Plan

Use a trusted single installation and immutable grant files. Hold the grant admission lock from confirmation
through the final authority checks and handoff. Check the signature, scope, clock and budget independently.
If confirmation fails, withhold dispatch and retain the pin. Roll back by stopping dependent handoffs.
No file migration or default caller change is needed.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Provision recovery](https://github.com/miniforge-ai/miniforge/pull/3487)

## Checklist

- [x] Exercise both failed confirmation and successful recovery.
- [x] Keep confirmation independent of authorization and provider use.
