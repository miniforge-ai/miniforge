<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(job-store): look up a committed scoped idempotency claim

## Overview

Part of #2508. Read a committed submit receipt using the exact scope, key
and request digest.

## Motivation

A replacement service can recover a stored receipt even when the current
runner cannot take a new request with those resources.

## Changes in Detail

Memory and ledger-backed stores implement the optional read operation.
The lookup leaves interrupted admissions pending.

## Testing Plan

Run the job-store brick tests. Cover exact replay, a different principal,
a different digest, and an uncommitted ledger claim.

## Deployment Plan

Callers pass scopes resolved on the server. Existing adapters can continue
to implement the original store protocol.
