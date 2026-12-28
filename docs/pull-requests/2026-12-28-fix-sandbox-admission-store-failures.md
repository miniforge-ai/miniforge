<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(sandbox) — Preserve unavailable admission lookups

## Overview

Keep a failed ledger read or confirmation distinct from a missing operation.

## Motivation

An operation lookup needs its reverse index and immutable admission. A temporary failure at either key
could previously look like a missing entry. That prevents the caller from choosing the right recovery action.

## Changes in Detail

Propagate the first ledger anomaly before consuming the entry. The trusted class 1 provisioning reader
returns an unavailable result without exposing the private store error. A missing or mismatched record
still yields no input. The boolean visibility check continues to fail closed.

## Testing Plan

Confirm an existing operation and query a missing ID. Fail confirmation at each key independently.
Check that no input, permission or private diagnostic escapes. Run the admission suite and the local
operation handler checks from the dependent PR.

## Deployment Plan

Deploy with the admission reader. The on-disk format and authorization rules stay unchanged.
Restore store availability before retrying. On rollback, keep the original index and admission rows.

## Related Issues/PRs

- [Local operations](https://github.com/miniforge-ai/miniforge/pull/3563)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)

## Checklist

- [x] Exercise both keys and the missing-operation case.
- [x] Preserve the permission check and keep diagnostics private.
