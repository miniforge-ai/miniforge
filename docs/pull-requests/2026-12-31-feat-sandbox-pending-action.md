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

A separate claim records the authorization decision once by replacing
the confirmed first journal revision. Read the signed second revision
back before returning the request. The original worker can check this
binding again. A repeated claim cannot authorize another submission.
Recovery must independently reconcile uncertain effects.

## Testing Plan

Reopen both action types. Change the lease, project, session, mapping,
plan or live permission. Withhold or expire the journal, omit the
service lock and move the clock backward during confirmation. Verify
that a repeated inspection returns the unchanged request. Claim once,
lose the reply, replay admission, and check that only the first worker
could claim the action. Verify both event bindings and deny a second
claim even after payload retention expires.

## Deployment Plan

Run under the same service lock as admission. Supply current
authorization and inventory. Keep dispatch disabled until the controller
can establish exclusive effect ownership, recheck the target and
reconcile uncertain outcomes. Inspection leaves the journal unchanged.
Reserve an attempt only under exclusive ownership. To roll back, stop these checks and preserve both stores.

## Related Issues/PRs

- [Local lifecycle](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Action journal](https://github.com/miniforge-ai/miniforge/pull/3775)

## Checklist

- [x] Reconfirm the original request and published event.
- [x] Check current authority separately from receipt visibility.
- [x] Keep effect dispatch and recovery separate.
