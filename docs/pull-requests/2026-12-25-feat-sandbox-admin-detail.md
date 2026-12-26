<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Show one environment and one operation

## Overview

The second of three changes that add the Sandbox admin portal.
An operator can open an environment from the list and follow an operation until it settles.

## Motivation

An operator needs to tell a requested property from an observed one, and a finished operation from an uncertain one.

## Changes in Detail

- Add the environment page and the operation page, and link the list to the first.
- Reread a page every three seconds while its work is pending. Keep focus and announce a change of state.
- Reread a settled environment and the list every minute, and when their tab comes back into view, so that ages stay true.
- Keep these intervals, the refresh timeout and the age at which a reading is stale in `portal.edn`. A deployment
  overrides them with the handler's `:settings` option.
- Say so when the connection is lost. Reload the whole page when access ends.

What each part of the pages is for:

1. Services shows each service's health, the application check and the age of both. An old reading loses its color.
2. Details shows requested and observed isolation apart, the data, the cost, the cleanup state and the expiry.
3. A notice names resources that may still exist until their removal is confirmed.
4. Previews shows each shared address and its expiry. Only an active web address becomes a link.
5. Activity links to each operation.
6. The operation page shows its state, reason, times and elapsed time. An unknown outcome is called unknown.

### Response fields

`responses.clj` states the fields these pages read from `GET /v1/environments/{id}` and `GET /v1/operations/{id}`.
N5 does not define them. The service in [#3167](https://github.com/miniforge-ai/miniforge/issues/3167) may choose others.

## Testing Plan

Drive both pages over the in-memory v1 service with synthetic data.
Cover unobserved, stale, unknown and failed readings, withdrawn and unsafe preview addresses, hidden and missing
environments, and pending, uncertain and settled operations.
Check focus, announcements, a lost connection and its recovery in a browser at 390 and 1920 pixels.

The real API does not exist yet, so nothing here is tested against it.

## Deployment Plan

Nothing serves this handler yet. Only the opt-in project includes the component.

## Related Issues/PRs

Follows the environment list. Part of [the admin client](https://github.com/miniforge-ai/miniforge/issues/3168), which
implements [N16 section 6](../../specs/normative/N16-sandbox.md).

## Checklist

- [x] Requested and observed isolation stay apart.
- [x] A hidden environment and a missing one get the same answer.
- [ ] Run against the real API when the service lands.
