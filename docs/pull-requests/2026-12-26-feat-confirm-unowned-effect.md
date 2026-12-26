<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(effect-transaction) — Confirm an exact unowned publication

## Overview

Expose confirmation of a published effect to trusted local coordinators
that already serialize the operation. Keep hosted ownership checks intact.

## Motivation

The unowned store publishes a complete file by rename. A reader can see
the new value before the file and its parent directories are durable.
Reporting a reconciled outcome at that point risks losing it after a crash.

## Changes in Detail

- Require an absolute private path and the expected record read from the
  component. Reject invalid identifiers and hosted ownership.
- Reload the transaction, check its shape and compare the entire value.
  Reuse the store's exact confirmation to sync and compare again.
- Return the confirmed record or an anomaly. Never issue a grant,
  advance an effect, call the provider or change the hosted protocol.

## Testing Plan

Exercise a real temporary store. Fail the sync, retry confirmation,
replace the record during sync and submit stale, absent, invalid and
hosted records. Check that an invalid request never invokes sync.
Run focused effect tests, Polylith, lint and the stable-derived suite.

## Deployment Plan

The service must protect the store and hold exclusive operation ownership
through publication and confirmation. Keep an unconfirmed result uncertain.
On restart reload and validate the recorded outcome before retrying
confirmation. Do not repeat a provider call to recover an acknowledgment.
Roll back by stopping callers before removing the new interface function.

## Related Issues/PRs

- [Standalone authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Sandbox provision review](https://github.com/miniforge-ai/miniforge/pull/3487#discussion_r5061323255)

## Checklist

- [x] Use the existing file and directory durability operation.
- [x] Refuse hosted and mismatched records.
- [x] Preserve existing public signatures and behavior.
