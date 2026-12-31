<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Recheck an admitted reset or clone

## Overview

Reopen a signed data action for an independent controller check.
The lifecycle interface has API surface class 1.

## Motivation

A stored request can survive its original lease, role or session.
Permission to read a receipt alone cannot authorize the next effect.

## Changes in Detail

Confirm the signed operation index and original request against the
pinned stores. Check the principal, controller, policy, project and
plan. Require current read and action permissions, the exact initial
event and projection, and an independent confirmation of the same
unexpired lease. Withhold the request if trusted time moves backward.

## Testing Plan

Reopen both action types. Change the lease, project, session, mapping,
plan or live permission. Withhold or expire the journal, omit the
service lock and move the clock backward during confirmation. Verify
that a repeated check returns the unchanged request.

## Deployment Plan

Run under the same service lock as admission. Supply current
authorization and inventory. Keep dispatch disabled until the controller
can establish exclusive effect ownership, recheck the target and
reconcile uncertain outcomes. A successful check leaves the journal
unchanged. To roll back, stop these checks and preserve both stores.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Action journal](https://github.com/miniforge-ai/miniforge/pull/3775)

## Checklist

- [x] Reconfirm the original request and published event.
- [x] Check current authority separately from receipt visibility.
- [x] Keep effect dispatch and recovery separate.
