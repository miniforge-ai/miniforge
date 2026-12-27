<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recover the first observation of an accepted create

## Overview

Allow the local audit writer to recover the inputs to the first Sandbox create event.

## Motivation

A crash can separate acceptance from audit publication. Retrying in a new session has to reproduce the
original observation even when the active relationship snapshot has changed.

## Changes in Detail

API surface class 1 accepts a trusted store, current authenticated context, original request and operation
UUID. Confirm both immutable records, check that they agree, and authorize the original caller again.
Derive one event UUID from the tenant, operation and first position. Keep the admitted task reference,
intent digest and policy revisions. Return only the inputs needed by the first observation writer.

## Testing Plan

Exercise a restarted reader with a new session and different policy revision, missing or retargeted
lookups, rewritten admissions, failed confirmation, conflicting intent and withdrawn access.
Verify the signed request and replay path with synthetic storage. Run Polylith and the full suite.

## Deployment Plan

Hold the current authority fence through publication. Confirm the first observation before acknowledging
the operation. If confirmation fails, recover using the same idempotency key and original intent.
This read confers no dispatch authority. Disable the writer before rollback. No change to stored records.

## Related Issues/PRs

- [Authority](https://github.com/miniforge-ai/miniforge/issues/3165)
- [Local service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Create lookup](https://github.com/miniforge-ai/miniforge/pull/3532)
- [First observation](https://github.com/miniforge-ai/miniforge/pull/3530)

## Checklist

- [x] Require current read authority and the same admitted caller.
- [x] Keep the session and credentials private.
