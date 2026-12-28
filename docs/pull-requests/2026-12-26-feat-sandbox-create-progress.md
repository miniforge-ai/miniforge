<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Record conditional create progress

## Overview

Advance an admitted standalone create and its operation snapshot in one protected journal update.

## Motivation

The controller can lose a write acknowledgment or race another step. Blindly emitting another
transition would duplicate progress. Using an event position as the expected operation revision
would reject valid work after a decision that changed no display fields.

## Changes in Detail

API surface class 1 accepts the original admission facts and a step from the trusted controller.
Each step includes a stable event ID, attempt reference, expected revision, timestamp and state change.
Confirm the first request and require the current revision and prior state. Record one transition and projection.
A retry of the exact latest transition confirms the existing revision. The transition payload carries
the new operation revision. The event has its own consecutive position. After retention removes
payloads, compare the original request and latest transition against their retained digests.
An exact retry can confirm the existing record. It cannot restore expired data or append new steps.

Cover provisioning, seeding, verification in progress, refusal and failure. Require a target from
seeding onward. Preserve an assigned target through failure. Readiness, cancellation, lease effects
and cleanup need independent decisions and evidence. No dispatch is performed here.

## Testing Plan

Exercise the real file journal and signed snapshots. Cover stale revisions, changed admissions, wrong
targets, missing storage access, failure before allocation and an intervening decision. Run focused
and stable tests, lint, Polylith and compatibility checks.

## Deployment Plan

Supply the original admission and stable step under the current authorization and transition fence.
Before retry, reconcile uncertain provider effects independently. Never use the journal acknowledgment
as a grant or issue a new event ID to recover a lost write. Keep all existing journal records on
rollback. No migration or service activation is needed.

## Related Issues/PRs

- [Standalone service](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Initial create observation](https://github.com/miniforge-ai/miniforge/pull/3530)
- [Admission facts](https://github.com/miniforge-ai/miniforge/pull/3553)

## Checklist

- [x] Preserve the existing signed record format and stream version.
- [x] Keep dispatch authority and verified readiness separate.
