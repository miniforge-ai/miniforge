<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — List environments in the admin portal

## Overview

The first of four changes that add the Sandbox admin portal.
This one adds a server-rendered page that lists the environments a caller may see.
The next adds environment and operation detail. The last two add launch, then reset, clone, preview and release.

## Motivation

An operator needs to see which environments exist, who owns them, when they expire and which still need cleanup.
The page must never make an old, unknown or refused answer look healthy.

## Changes in Detail

- Add the opt-in `sandbox-admin` component. Its interface returns a Ring handler over the v1 API of the
  [N5 Sandbox delta](../../specs/normative/N5-delta-sandbox.md).
- Reach the service only through the session's `request!` port. Credentials stay behind it. The service decides access.
- Check each response against a schema. Report a missing or malformed field as an incompatible service.
- Refuse another Host. Send no-store, a content security policy without inline code, and same-origin referrers.

What each part of the page is for:

1. The header names the target, its mode, the tenant and the signed-in operator, so an operator knows where they are.
2. The table gives each environment's name, project, definition, owner and remaining lifetime.
3. The status column gives the state, and access or cleanup when they need attention.
4. The age under the status tells how old the reading is. An old reading is called stale and loses its color.
5. Each problem has its own page: signed out, not allowed, not found, unavailable, unreachable and incompatible.

### Response fields

N5 fixes the routes but not the response fields. `responses.clj` states the fields this page reads:

1. `GET /v1/capabilities`: `target` (`name`, `mode`), `tenant` (`id`, `name`) and `operator` (`name`).
2. `GET /v1/environments`: `environments` and an optional `nextCursor`. Each environment has `environmentId`, `name`,
   `project` (`id`, `name`), `definition`, `owner` (`name`), `state`, `access`, `cleanup`, `expiresAt` and an optional
   `observedAt`.

The service in [#3167](https://github.com/miniforge-ai/miniforge/issues/3167) may choose other names.
Change the schema with it.

## Testing Plan

Drive the handler as a browser does, over an in-memory v1 service with synthetic data.
Cover each problem and its recovery, unknown and stale readings, hidden environments, escaping, headers and page cursors.
Check the page in a browser at desktop width and at 390 pixels, in light and dark.

The real API does not exist yet, so nothing here is tested against it.

## Deployment Plan

Nothing serves this handler yet. The Sandbox service will mount it. Only the opt-in project includes the component.

## Related Issues/PRs

Part of [the admin client](https://github.com/miniforge-ai/miniforge/issues/3168), which implements
[N16 section 6](../../specs/normative/N16-sandbox.md) for the
[Sandbox rollout](https://github.com/miniforge-ai/miniforge/issues/3162).

## Checklist

- [x] Unknown, stale and refused answers never read as healthy.
- [x] The default products do not include the component.
- [ ] Run against the real API when the service lands.
