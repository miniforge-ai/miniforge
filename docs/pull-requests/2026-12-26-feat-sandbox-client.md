<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Sign one typed local request

## Overview

The opt-in Sandbox client constructs first-party requests for the local
service. API surface class 2 uses N5 version 1.0, the N3 Sandbox event
version and the existing caller signature format.

## Motivation

A caller retrying after a lost reply must preserve the original command,
revision, lease and key. Accepting arbitrary URLs or raw header maps from
a tool would also let it select the destination or the identity to sign.

## Changes in Detail

Give the request function a trusted owner map with a caller and principal.
Supply a protected signing key, current Instant, byte limit and command
vector. Use 1–256 ASCII letters, digits, `_` or `-` for the caller.
The principal is a UUID. A refusal returns nil.

| Command | Remaining vector elements |
| --- | --- |
| capabilities, catalog | None |
| list | Optional cursor |
| inspect, activity | Environment reference, then optional cursor for activity |
| status, events | Operation UUID, then optional cursor for events |
| plan, create | Idempotency key and JSON bytes |
| cancel | Operation UUID, key and JSON bytes |
| Environment actions | Environment reference, key and JSON bytes |

Use keywords for the commands, including the exact action names in
[N5](../../specs/normative/N5-delta-sandbox.md#v1-mutation-requests).
For example, `[:activity "sample" "cursor_1"]` signs the full events
target. Snapshot and replay requests specify version 1.0 separately.
A mutation signs the private copy validated against the selected route.

## Testing Plan

Verify signatures against the caller interface. Alter the original body,
try invalid targets, cursors and credentials, and check the distinction
between fenced and unfenced actions. Check interoperability with the local
adapter, the opt-in boundary, Polylith and project tests.

## Deployment Plan

No executable or network operation is enabled. The host must exclusively
own the returned bytes, avoid logging signed requests, prevent redirects
and send only to its trusted local service. Discover capabilities before
use. Re-sign explicit retries from the original command. The service
still checks the current caller and scope. Roll back by removing the
client dependency. No persistent state changes.

## Related Issues/PRs

- [Service and client](https://github.com/miniforge-ai/miniforge/issues/3167)
- [Mutation decoder](https://github.com/miniforge-ai/miniforge/pull/3481)
- [Local operator](https://github.com/miniforge-ai/miniforge/pull/3448)

## Checklist

- [x] Preserve default artifacts, Jobs and the existing signing profile.
- [x] Refuse caller-selected URLs and extra authorization fields.
- [x] Keep key custody and transport outside the request constructor.
