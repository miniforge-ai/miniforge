<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(ledger-store) — Preserve confirmation support when pinning a ledger

## Overview

Expose `ConfirmEntry` on a pinned ledger only if its backend can confirm a row.

## Motivation

A caller can check the protocol before seeding data. A pinned journal passed
that check, accepted the initial write and then refused every confirmation.
The caller needs to reject unsupported storage before the first write.

## Changes in Detail

Keep generation checks around each access. Wrap the guarded ledger with the
confirmation protocol only for a backend that implements it. Forward all other
operations through the same guarded ledger. Repinning with the same identity
still returns the original wrapper.

## Testing Plan

Exercise both built-in durable ledgers. Check protocol support, identity, repeat
pinning, write, read and listing. On a file ledger confirm one exact row and
reject a stale revision. Run the ledger and cancellation suites and Polylith tests.

## Deployment Plan

No data migration is needed. Callers that require confirmation must check
protocol support before selecting a store. Retain the original generation on
restart. Disable those callers before rollback to avoid seeding unsupported stores.

## Related Issues/PRs

- [Orders review](https://github.com/miniforge-ai/miniforge/pull/3463#discussion_r5059585482)
- [Sandbox data](https://github.com/miniforge-ai/miniforge/issues/3166)

## Checklist

- [x] Preserve the existing ledger protocols and storage formats.
- [x] Exercise both supported and unsupported confirmation.
